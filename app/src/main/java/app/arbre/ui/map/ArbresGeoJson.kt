package app.arbre.ui.map

internal const val EMPTY_GEOJSON = "{\"type\":\"FeatureCollection\",\"features\":[]}"

/**
 * Pré-filtre le GeoJSON pour ne garder que les features dont `properties.sk`
 * vaut `sk`. But : éviter le `std::bad_alloc` qu'on déclenchait côté natif
 * MapLibre quand on tentait de servir 217k features non clusterisées au z11
 * (crash reproduit 2026-04-29). Filtrer en amont ramène le corpus à ~max 38k
 * (Platanus) ou bien moins pour la plupart des espèces, et permet de garder
 * le clustering sur la source filtrée — donc une carte lisible avec
 * clusters d'espèce au dezoom et pins individuels au z14+.
 *
 * Filtre additionnel : sur cette carte filtrée, on retire aussi les arbres
 * remarquables que le joueur n'a pas encore capturés. Sans cela, leur seule
 * présence (même rendue en gris) trahit leur position et rend la chasse
 * triviale. La carte principale (mode non filtré) n'utilise pas cette
 * fonction et garde donc tous les remarquables visibles (gris ou orange).
 *
 * Implémentation : la sortie de `tools/build_dataset.py` est très régulière
 * (`json.dumps(separators=(",", ":"))`, ordre des clés stable), donc on peut
 * tokeniser sur `,{"type":"Feature"` et tester le suffixe `"sk":N}}` au lieu
 * de parser/reconstruire 32 Mo de JSON via `JSONObject` (qui exploserait la
 * heap). Coût : un seul scan linéaire de la string + StringBuilder.
 */
internal fun filterGeoJsonBySpecies(
    json: String,
    sks: Set<Int>,
    capturedRemarquables: Set<Long>,
): String {
    if (sks.isEmpty()) return EMPTY_GEOJSON
    val featureSeparator = ",{\"type\":\"Feature\""
    // Pré-calcule les suffixes `"sk":N}}` pour chaque sk du set. La fiche
    // genre passe un set polymorphe `{sk_sp.} ∪ {sks_du_genre_capturés}` ;
    // les fiches-espèces normales passent toujours un singleton.
    val skSuffixes = sks.map { "\"sk\":$it}}" }
    val featuresMarker = "\"features\":["
    val idMarker = "\"id\":"
    val remarquableMarker = "\"remarquable\":"
    val openIdx = json.indexOf(featuresMarker).let {
        if (it == -1) return EMPTY_GEOJSON else it + featuresMarker.length
    }
    val closeIdx = json.lastIndexOf("]}")
    if (openIdx >= closeIdx) return EMPTY_GEOJSON

    val sb = StringBuilder(64 * 1024)
    sb.append("{\"type\":\"FeatureCollection\",\"features\":[")
    var first = true
    var pos = openIdx
    while (pos < closeIdx) {
        val nextSep = json.indexOf(featureSeparator, pos + 1)
        val end = if (nextSep == -1 || nextSep >= closeIdx) closeIdx else nextSep
        // `endsWith` est sûr : `sk` est la DERNIÈRE clé de `properties` dans
        // le build script (Python 3.7+ préserve l'ordre d'insertion, et le
        // dump JSON l'utilise). Si on change l'ordre côté Python, casser ce
        // contrat ici se traduit par une carte filtrée vide — ne pas rater.
        val matches = skSuffixes.any { suffix ->
            json.regionMatches(end - suffix.length, suffix, 0, suffix.length)
        }
        if (matches) {
            // Skip les remarquables non encore capturés. Mêmes markers que
            // `enrichGeoJsonWithDiscovery` ci-dessous : `id` puis `remarquable`
            // dans l'ordre d'insertion stable.
            val idStart = json.indexOf(idMarker, pos) + idMarker.length
            val idEnd = json.indexOf(',', idStart)
            val id = json.substring(idStart, idEnd).toLong()
            val remStart = json.indexOf(remarquableMarker, idEnd) + remarquableMarker.length
            val remarquable = json[remStart] == 't'
            val keep = !remarquable || id in capturedRemarquables
            if (keep) {
                if (!first) sb.append(",")
                sb.append(json, pos, end)
                first = false
            }
        }
        if (nextSep == -1 || nextSep >= closeIdx) break
        pos = nextSep + 1
    }
    sb.append("]}")
    return sb.toString()
}

/**
 * Réécrit le GeoJSON brut en injectant deux propriétés par feature, calculées
 * d'après les sets de captures du joueur :
 *   - `discovered: 0|1` :
 *       feature `remarquable: true` → 1 ssi `id ∈ capturedRemarquables`
 *       feature `remarquable: false` → 1 ssi `sk ∈ capturedSpecies`
 *   - `discovered_remarquable: 0|1` : 1 ssi `remarquable && id ∈ capturedRemarquables`.
 *
 * Les deux flags sont ensuite accumulés par Supercluster via les
 * `clusterProperty` `discovered_count` et `discovered_remarquable_count`
 * (cf. `addArbresLayers`), pour colorer le cluster en 3 buckets selon la
 * progression locale + un ring orange si ≥1 remarquable y a été capturé.
 *
 * Pourquoi un scan linéaire string et pas un parse JSON : la sortie de
 * `tools/build_dataset.py` est très régulière (`json.dumps(separators=(",", ":"))`,
 * ordre des clés stable `id`/`remarquable`/`sk`), donc on peut tokeniser sur
 * `,{"type":"Feature"` et extraire les 3 valeurs par `indexOf` ciblé. Coût ~150–
 * 300 ms en background sur 32 Mo / 217k features ; un parse JSON complet
 * exploserait la heap. Mêmes contrats que `filterGeoJsonBySpecies`.
 *
 * **Contrat** : la feature en entrée a la forme
 *   `{"type":"Feature","geometry":{...},"properties":{"id":X,"remarquable":bool,"sk":N}}`
 * — `sk` est la dernière clé. Si tu changes l'ordre côté Python, casser ce
 * contrat ici se traduit par des clusters tous gris (le flag `discovered`
 * mal injecté serait silencieusement ignoré par MapLibre) — ne pas rater.
 */
internal fun enrichGeoJsonWithDiscovery(
    json: String,
    capturedSpecies: Set<Int>,
    capturedRemarquables: Set<Long>,
): String {
    val featureSeparator = ",{\"type\":\"Feature\""
    val featuresMarker = "\"features\":["
    val openIdx = json.indexOf(featuresMarker).let {
        if (it == -1) return EMPTY_GEOJSON else it + featuresMarker.length
    }
    val closeIdx = json.lastIndexOf("]}")
    if (openIdx >= closeIdx) return EMPTY_GEOJSON

    // Sortie ≈ entrée + ~17 octets par feature découverte. Pré-allocation
    // conservatrice à json.length + 1 Mo.
    val sb = StringBuilder(json.length + 1_000_000)
    sb.append("{\"type\":\"FeatureCollection\",\"features\":[")
    var first = true
    var pos = openIdx
    val idMarker = "\"id\":"
    val remarquableMarker = "\"remarquable\":"
    val skMarker = "\"sk\":"
    while (pos < closeIdx) {
        val nextSep = json.indexOf(featureSeparator, pos + 1)
        val end = if (nextSep == -1 || nextSep >= closeIdx) closeIdx else nextSep

        val idStart = json.indexOf(idMarker, pos) + idMarker.length
        val idEnd = json.indexOf(',', idStart)
        val id = json.substring(idStart, idEnd).toLong()

        val remStart = json.indexOf(remarquableMarker, idEnd) + remarquableMarker.length
        val remarquable = json[remStart] == 't' // "true" vs "false"

        // `sk` se termine juste avant le `}}` final de la feature. `end`
        // pointe sur la virgule du séparateur (ou sur le `]` du `]}` final
        // pour la dernière feature) ; dans les deux cas les 2 derniers
        // chars de la feature sont `}}`.
        val skStart = json.indexOf(skMarker, remStart) + skMarker.length
        val sk = json.substring(skStart, end - 2).toInt()

        val remarquableCaptured = remarquable && id in capturedRemarquables
        val discovered = if (remarquable) {
            if (remarquableCaptured) 1 else 0
        } else {
            if (sk in capturedSpecies) 1 else 0
        }
        val discoveredRemarquable = if (remarquableCaptured) 1 else 0

        if (!first) sb.append(",")
        sb.append(json, pos, end - 2)
        sb.append(",\"discovered\":")
        sb.append(discovered)
        sb.append(",\"discovered_remarquable\":")
        sb.append(discoveredRemarquable)
        sb.append("}}")
        first = false

        if (nextSep == -1 || nextSep >= closeIdx) break
        pos = nextSep + 1
    }
    sb.append("]}")
    return sb.toString()
}
