package app.arbre.ui.map

import app.arbre.data.FiltreArbres
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.text.Charsets.US_ASCII

internal const val EMPTY_GEOJSON = "{\"type\":\"FeatureCollection\",\"features\":[]}"

private val HEADER = "{\"type\":\"FeatureCollection\",\"features\":[".toByteArray(US_ASCII)
private val AFTER_GEOMETRY = ",\"properties\":{\"id\":".toByteArray(US_ASCII)
private val REMARQUABLE = ",\"remarquable\":".toByteArray(US_ASCII)
private val SK = ",\"sk\":".toByteArray(US_ASCII)
private val REMARQUABLE_TRUE = ",\"remarquable\":true".toByteArray(US_ASCII)
private val FEATURE_END = "}}".toByteArray(US_ASCII)
private val COLLECTION_END = "]".toByteArray(US_ASCII)
private val DISCOVERED = ",\"discovered\":1".toByteArray(US_ASCII)
private val V = ",\"$VARIANTE\":".toByteArray(US_ASCII)
private val DISCOVERED_REMARQUABLE = ",\"discovered_remarquable\":1".toByteArray(US_ASCII)

/**
 * Réécrit l'asset [raw] pour une source d'arbres, en un seul passage :
 *
 * - **Filtre** — avec [filtre], ne garde que ces arbres, et retire les
 *   remarquables pas encore capturés : isolés sur une carte filtrée, même gris,
 *   ils trahiraient leur position. `null` = corpus complet, où tous restent.
 * - **Découverte** — pose `discovered: 1` sur les arbres débloqués (espèce
 *   capturée, ou remarquable lui-même capturé) et `discovered_remarquable: 1`
 *   sur les remarquables capturés. Supercluster les additionne pour colorer les
 *   clusters (cf. `PinLayers`).
 * - **Variante** — `v` = `Variante.bit` à montrer sur le pion, si [filtre] en donne une. Elle
 *   remplace alors la découverte : l'arbre est forcément acquis.
 * - **Compacité** — `remarquable: false` et les 0 ne sont pas écrits : une
 *   propriété absente vaut `false` ou 0. `setGeoJson` copie la chaîne sur le main
 *   thread et MapLibre garde chaque propriété en mémoire, donc chaque octet
 *   compte 220 000 fois.
 *
 * [unlockedSks] doit inclure les `(G, sp.)` débloqués par leur genre (cf.
 * `SpeciesIndex.effectivelyCapturedSpecies`).
 *
 * Travail sur les octets et pas de parseur JSON : l'arbre d'objets de 30 Mo
 * ferait exploser la heap. **Contrat** avec `tools/build_dataset.py`
 * (`separators=(",", ":")`, ordre des clés stable), chaque arbre s'écrit
 *   `{"type":"Feature","geometry":{…},"properties":{"id":N,"remarquable":bool,"sk":N}}`
 * Un écart lève une exception ; `ArbresGeoJsonTest` lit le vrai asset.
 */
internal fun buildArbresGeoJson(
    raw: ByteArray,
    unlockedSks: Set<Int>,
    capturedRemarquables: Set<Long>,
    filtre: FiltreArbres? = null,
): String {
    val out = AsciiBuffer(if (filtre == null) raw.size else 64 * 1024)
    out.append(HEADER)
    var first = true
    val cursor = AsciiCursor(raw)
    cursor.expect(HEADER)
    var more = !cursor.accept(']')
    while (more) {
        val start = cursor.pos
        cursor.skipPast('}') // fin de `geometry`, qui ne contient pas d'autre accolade
        cursor.expect(AFTER_GEOMETRY)
        val id = cursor.readLong()
        val idEnd = cursor.pos
        cursor.expect(REMARQUABLE)
        val remarquable = cursor.readBoolean()
        val skStart = cursor.pos
        cursor.expect(SK)
        val sk = cursor.readLong().toInt()
        val skEnd = cursor.pos
        cursor.expect(FEATURE_END)
        more = cursor.accept(',')
        if (!more) cursor.expect(COLLECTION_END)

        val remarquableCaptured = remarquable && id in capturedRemarquables
        if (filtre != null && ((remarquable && !remarquableCaptured) || !filtre.garde(id, sk))) continue

        if (!first) out.append(',')
        first = false
        out.append(raw, start, idEnd)
        if (remarquable) out.append(REMARQUABLE_TRUE)
        out.append(raw, skStart, skEnd)
        val variante = filtre?.variante(id, sk)
        if (variante != null) {
            out.append(V)
            out.append(variante.bit.toString().toByteArray(US_ASCII))
        } else {
            if (remarquableCaptured || (!remarquable && sk in unlockedSks)) out.append(DISCOVERED)
            if (remarquableCaptured) out.append(DISCOVERED_REMARQUABLE)
        }
        out.append('}')
        out.append('}')
    }
    out.append(']')
    out.append('}')
    return out.toString()
}

private const val COORDINATES = "\"coordinates\":["

/** Position `(latitude, longitude)` de l'arbre de [geoJson] le plus proche du point donné ; `null` s'il est vide. */
internal fun arbreLePlusProche(geoJson: String, latitude: Double, longitude: Double): Pair<Double, Double>? {
    // Un degré de longitude est plus court qu'un degré de latitude.
    val echelleLon = cos(Math.toRadians(latitude))
    var meilleur: Pair<Double, Double>? = null
    var meilleureDistance = Double.MAX_VALUE
    var at = geoJson.indexOf(COORDINATES)
    while (at >= 0) {
        val debut = at + COORDINATES.length
        val virgule = geoJson.indexOf(',', debut)
        val fin = geoJson.indexOf(']', virgule)
        val lon = geoJson.substring(debut, virgule).toDouble()
        val lat = geoJson.substring(virgule + 1, fin).toDouble()
        val distance = hypot(lat - latitude, (lon - longitude) * echelleLon)
        if (distance < meilleureDistance) {
            meilleureDistance = distance
            meilleur = lat to lon
        }
        at = geoJson.indexOf(COORDINATES, fin)
    }
    return meilleur
}

private class AsciiCursor(private val bytes: ByteArray) {
    var pos = 0
        private set

    fun accept(c: Char): Boolean {
        val found = bytes[pos] == c.code.toByte()
        if (found) pos++
        return found
    }

    fun skipPast(c: Char) {
        while (bytes[pos] != c.code.toByte()) pos++
        pos++
    }

    fun expect(token: ByteArray) {
        for (b in token) require(bytes[pos++] == b) { "GeoJSON inattendu à l'octet $pos" }
    }

    fun readLong(): Long {
        val start = pos
        var n = 0L
        while (bytes[pos] in ZERO..NINE) n = n * 10 + (bytes[pos++] - ZERO)
        require(pos > start) { "nombre attendu à l'octet $pos" }
        return n
    }

    fun readBoolean(): Boolean {
        val value = bytes[pos] == 't'.code.toByte()
        pos += if (value) 4 else 5
        return value
    }

    private companion object {
        const val ZERO = '0'.code.toByte()
        const val NINE = '9'.code.toByte()
    }
}

private class AsciiBuffer(capacity: Int) {
    private var bytes = ByteArray(capacity.coerceAtLeast(64))
    private var size = 0

    fun append(c: Char) {
        ensure(1)
        bytes[size++] = c.code.toByte()
    }

    fun append(src: ByteArray, from: Int = 0, to: Int = src.size) {
        ensure(to - from)
        src.copyInto(bytes, size, from, to)
        size += to - from
    }

    private fun ensure(extra: Int) {
        if (size + extra > bytes.size) bytes = bytes.copyOf(maxOf(bytes.size * 2, size + extra))
    }

    override fun toString() = String(bytes, 0, size, US_ASCII)
}
