package app.arbre.data

/**
 * Nombre d'arbres déverrouillés, cohérent avec la coloration de la carte : un
 * arbre ordinaire l'est dès que son espèce est capturée ; un remarquable,
 * uniquement par sa propre capture. Pas de double-comptage.
 *
 * Calculé depuis les effectifs pré-cuits de `species-info.json` ([countOf],
 * remarquables compris) et non en base : une requête par espèce capturée
 * prenait plusieurs secondes, rejouée pour chaque semaine de l'historique. Un
 * arbre disparu d'OpenData, gardé en base parce que capturé, n'y compte plus,
 * comme dans le total affiché à côté ; un remarquable disparu reste compté.
 */
class ArbresDecouverts(
    private val countOf: (sk: Int) -> Int,
    private val remarquablesParSk: Map<Int, Int>,
) {
    fun compter(capturedSk: Set<Int>, capturedRemarquableIds: Set<Long>): Int =
        capturedRemarquableIds.size +
            capturedSk.sumOf { sk -> countOf(sk) - (remarquablesParSk[sk] ?: 0) }

    companion object {
        suspend fun load(
            arbreRepo: ArbreRepository,
            speciesIndex: SpeciesIndex,
            speciesInfo: SpeciesInfoRepository,
            remarquableInfo: RemarquableInfoRepository,
        ) = ArbresDecouverts(
            countOf = { sk -> speciesInfo.get(sk)?.stats?.count ?: 0 },
            remarquablesParSk = arbreRepo.arbresRemarquables()
                // La base garde aussi les remarquables disparus, absents de `countOf`.
                .filter { remarquableInfo.get(it.id) != null }
                .mapNotNull(speciesIndex::indexOf)
                .groupingBy { it }
                .eachCount(),
        )
    }
}
