package app.arbre.data

/**
 * Évalue l'état des badges (tous binaires). Balayage chronologique unique :
 * pour chaque critère, le ts de déblocage est figé sur la capture qui a fait
 * basculer la condition. Renvoie une map `id de badge → ts du déblocage` (les
 * badges absents de la map sont verrouillés) — l'assemblage avec les libellés
 * du catalogue (statique + familles dynamiques « Familier ») se fait dans
 * `BadgeRepository`. Coût O(n) par capture, trivial à l'échelle perso.
 *
 * Un badge acquis le reste quand le dataset change : [evaluateAll] rejoue le
 * balayage avec chaque [Classement] connu, sur les captures de son époque, et
 * garde la date la plus ancienne.
 */
object BadgeEvaluator {

    /** Badges mérités avec **au moins un** des [classements], à la date la plus ancienne. */
    fun evaluateAll(
        captures: List<Capture>,
        arbresById: Map<Long, Arbre>,
        classements: List<Classement>,
    ): Map<String, Long> {
        val unlocks = HashMap<String, Long>()
        for (classement in classements) {
            val fin = classement.fin
            val deSonEpoque = if (fin == null) captures else captures.filter { it.timestamp < fin }
            for ((id, ts) in evaluate(deSonEpoque, arbresById, classement)) {
                unlocks[id] = minOf(ts, unlocks[id] ?: ts)
            }
        }
        return unlocks
    }

    /**
     * Badges de variantes. Hors [Classement] : leurs critères ne dépendent pas du
     * dataset, et la taille d'un arbre est figée sur la photo. Rien ne se débloque
     * avant la [VARIANTES_MIN_ESPECES]e espèce ([identifiee], hors remarquables),
     * puis tout ce qui était déjà acquis compte d'un coup.
     *
     * Compté avec les espèces retenues : après une fusion, la même variante prise
     * sous les deux noms ne compte plus qu'une fois.
     */
    fun evaluateVariantes(captures: List<Capture>, identifiee: (sk: Int) -> Boolean): Map<String, Long> {
        val unlocks = HashMap<String, Long>()
        val especes = HashSet<Int>()
        val obtenues = HashMap<Int, Int>()
        for (capture in captures.filter { identifiee(it.speciesIndex) }.sortedBy { it.timestamp }) {
            val sk = capture.speciesIndex
            if (!capture.remarquable) especes += sk
            obtenues[sk] = (obtenues[sk] ?: 0) or capture.variants
            if (especes.size < VARIANTES_MIN_ESPECES) continue

            val parEspece = obtenues.filterKeys { it in especes }.values
            fun unlock(def: BadgeDef, condition: Boolean) = unlockOnce(unlocks, def.id, condition, capture.timestamp)
            fun uneEspeceA(masque: Int) = parEspece.any { it and masque == masque }
            val total = parEspece.sumOf { it.countOneBits() }
            unlock(BadgeCatalog.VARIANTE_PREMIERE, total > 0)
            unlock(BadgeCatalog.VARIANTE_QUATRE_SAISONS, uneEspeceA(Variante.MASQUE_SAISONS))
            unlock(BadgeCatalog.VARIANTE_BEBE_GEANT, uneEspeceA(Variante.BEBE.bit or Variante.GEANT.bit))
            unlock(BadgeCatalog.VARIANTE_TOUTES, uneEspeceA(Variante.MASQUE_TOUTES))
            for ((palier, def) in BadgeCatalog.VARIANTES_PALIERS) unlock(def, total >= palier)
        }
        return unlocks
    }

    fun evaluate(
        captures: List<Capture>,
        arbresById: Map<Long, Arbre>,
        classement: Classement,
    ): Map<String, Long> {
        val sorted = captures.sortedBy { it.timestamp }
        val unlocks = HashMap<String, Long>()

        // Accumulateurs des familles « Familier ».
        val capturedSks = HashSet<Int>()
        val capturedRemarquables = HashSet<Long>()
        // Accumulateur Pokédex : exclut les captures remarquables (sémantique
        // Catalogue/Arboretum, alignée sur les chapitres par fréquence).
        val capturedSksNonRemarquable = HashSet<Int>()

        // Palier N → les N espèces les plus communes. Si le classement en compte
        // moins, le palier porte sur toutes.
        val pokedexTargets: Map<Int, Set<Int>> = BadgeCatalog.POKEDEX_THRESHOLDS
            .associateWith { classement.rangs.take(it).toSet() }

        for (capture in sorted) {
            val ts = capture.timestamp
            val arbre = arbresById[capture.arbreId]

            unlockOnce(unlocks, BadgeCatalog.PREMIERE_CAPTURE.id, true, ts)

            // Espèces ultra-rares : compte exact d'individus dans Paris (1..5).
            // Les captures de remarquables n'alimentent pas la dimension espèce.
            val sk = classement.espece(capture)
            if (!capture.remarquable) {
                val rarityBadge = classement.effectifsRares[sk]
                    ?.let(BadgeCatalog.ESPECE_RARETE::get)
                if (rarityBadge != null) unlockOnce(unlocks, rarityBadge.id, true, ts)
            }

            val hauteur = arbre?.hauteurM
            if (hauteur != null && hauteur > 30) unlockOnce(unlocks, BadgeCatalog.GEANT.id, true, ts)
            if (hauteur != null && hauteur < 2) unlockOnce(unlocks, BadgeCatalog.BONSAI.id, true, ts)
            val circ = arbre?.circonferenceCm
            if (circ != null && circ > 400) unlockOnce(unlocks, BadgeCatalog.VIEUX_SAGE.id, true, ts)
            if (circ != null && circ < 10) unlockOnce(unlocks, BadgeCatalog.JEUNE_POUSSE.id, true, ts)

            // Familles « Familier » : l'espèce est celle de la CAPTURE, comme
            // sur la carte et dans l'Arboretum. Celle de l'arbre peut changer
            // quand un refresh OpenData le réétiquette (cf. `DatasetSync`) —
            // la dériver d'ici reverrouillerait des badges acquis.
            capturedSks.add(sk)
            evaluateFamilierGenre(unlocks, classement, sk, capturedSks, ts)
            if (capture.remarquable) {
                capturedRemarquables.add(capture.arbreId)
                evaluateFamilierArr(unlocks, classement, capture.arbreId, capturedRemarquables, ts)
            } else {
                capturedSksNonRemarquable.add(sk)
                evaluatePokedex(unlocks, pokedexTargets, capturedSksNonRemarquable, ts)
            }
        }
        return unlocks
    }

    /** Familier d'un genre : toutes les espèces *identifiées* du genre capturées
     *  (le `(G, sp.)` n'a pas de rang). N'agit que sur les genres éligibles. */
    private fun evaluateFamilierGenre(
        unlocks: MutableMap<String, Long>,
        classement: Classement,
        sk: Int,
        capturedSks: Set<Int>,
        ts: Long,
    ) {
        for (genre in classement.genresFamiliers) {
            val target = classement.especesParGenre.getValue(genre)
            if (sk in target && capturedSks.containsAll(target)) {
                unlockOnce(unlocks, BadgeCatalog.genreBadgeId(genre), true, ts)
            }
        }
    }

    /** Familier d'un arrondissement : capture de **chaque** arbre remarquable
     *  individuel de l'arr. Comparaison directe d'ids — pas de propagation
     *  espèce/genre. L'arr est celui du classement, pas l'adresse de l'arbre,
     *  que la Ville peut corriger après coup. */
    private fun evaluateFamilierArr(
        unlocks: MutableMap<String, Long>,
        classement: Classement,
        arbreId: Long,
        capturedRemarquables: Set<Long>,
        ts: Long,
    ) {
        for ((arr, target) in classement.remarquablesParArr) {
            if (arbreId in target && capturedRemarquables.containsAll(target)) {
                unlockOnce(unlocks, BadgeCatalog.arrBadgeId(arr), true, ts)
            }
        }
    }

    /** Pokédex : palier N débloqué dès que toutes les espèces actives avec
     *  pokedexNumber ∈ [1..N] ont été capturées (hors remarquables — sémantique
     *  Catalogue par fréquence). 6 paliers indépendants, déclenchés en cascade. */
    private fun evaluatePokedex(
        unlocks: MutableMap<String, Long>,
        pokedexTargets: Map<Int, Set<Int>>,
        capturedNonRemarquable: Set<Int>,
        ts: Long,
    ) {
        for ((threshold, target) in pokedexTargets) {
            val id = BadgeCatalog.pokedexBadgeId(threshold)
            val pending = target.isNotEmpty() && id !in unlocks
            if (pending && capturedNonRemarquable.containsAll(target)) {
                unlocks[id] = ts
            }
        }
    }

    /** 1..20 ou `null` pour les bois et exclaves. */
    fun parseArrondissement(adresse: String): Int? =
        (parseArrKey(adresse) as? ArrKey.Paris)?.num

    private fun unlockOnce(
        target: MutableMap<String, Long>,
        id: String,
        condition: Boolean,
        timestamp: Long,
    ) {
        if (condition && id !in target) target[id] = timestamp
    }
}
