package app.arbre.data

import kotlinx.coroutines.flow.first

/**
 * Nombre d'arbres déverrouillés, cohérent avec la coloration de la carte : un
 * arbre ordinaire l'est dès que son espèce est capturée ; un remarquable,
 * uniquement par sa propre capture, qui reste acquise même s'il est déclassé
 * depuis. Pas de double-comptage.
 *
 * Calculé depuis les effectifs pré-cuits de `species-info.json` ([countOf],
 * remarquables compris) et non en base : une requête par espèce capturée
 * prenait plusieurs secondes, rejouée pour chaque semaine de l'historique. Un
 * arbre disparu d'OpenData, gardé en base parce que capturé, n'y compte plus,
 * comme dans le total affiché à côté ; un remarquable disparu reste compté.
 *
 * [declasses] : arbres capturés comme remarquables qu'OpenData a depuis repassés
 * ordinaires, avec leur espèce. `countOf` les compte déjà si elle est capturée.
 */
class ArbresDecouverts(
    private val countOf: (sk: Int) -> Int,
    private val remarquablesParSk: Map<Int, Int>,
    private val declasses: Map<Long, Int> = emptyMap(),
) {
    fun compter(capturedSk: Set<Int>, capturedRemarquableIds: Set<Long>): Int =
        capturedRemarquableIds.count { id -> declasses[id]?.let { it in capturedSk } != true } +
            capturedSk.sumOf { sk -> countOf(sk) - (remarquablesParSk[sk] ?: 0) }

    companion object {
        suspend fun load(
            arbreRepo: ArbreRepository,
            captureRepo: CaptureRepository,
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
            declasses = arbreRepo.arbresParIds(captureRepo.capturedRemarquableIds().first()).values
                .filter { !it.remarquable }
                .mapNotNull { arbre -> speciesIndex.indexOf(arbre)?.let { arbre.id to it } }
                .toMap(),
        )
    }
}
