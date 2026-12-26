package app.arbre.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/**
 * Source de vérité des arbres. Backed par Room sur l'asset
 * `databases/arbres-paris.db` (généré hors-app par `tools/build_dataset.py`).
 *
 * `withContext(IO)` sur chaque lecture ponctuelle, même si Room a son propre
 * dispatcher : avant d'y passer, il interroge la base sur le thread appelant,
 * qui gèle si elle est en train de s'ouvrir (synchro du dataset).
 */
class ArbreRepository(private val dao: ArbreDao) {

    fun arbresDansBbox(
        minLat: Double,
        maxLat: Double,
        minLon: Double,
        maxLon: Double,
        limit: Int = DEFAULT_BBOX_LIMIT,
    ): Flow<List<Arbre>> = dao
        .arbresDansBbox(minLat, maxLat, minLon, maxLon, limit)
        .map { rows -> rows.map(ArbreEntity::toArbre) }

    /**
     * Lecture ponctuelle (pas de Flow : la table arbre est statique) des
     * arbres ordinaires d'une bbox — cache de proximité de l'alerte espèce
     * nouvelle (`HuntAudioService`), sur l'index `(latitude, longitude)`.
     */
    suspend fun arbresOrdinairesDansBbox(
        minLat: Double,
        maxLat: Double,
        minLon: Double,
        maxLon: Double,
        limit: Int = NEW_SPECIES_BBOX_LIMIT,
    ): List<Arbre> = withContext(Dispatchers.IO) {
        dao.arbresOrdinairesDansBbox(minLat, maxLat, minLon, maxLon, limit).map(ArbreEntity::toArbre)
    }

    suspend fun arbreParId(id: Long): Arbre? =
        withContext(Dispatchers.IO) { dao.arbreParId(id)?.toArbre() }

    /** Batch lookup pour les badges qui dépendent des caractéristiques des
     *  arbres capturés (hauteur, circ, arrondissement).
     */
    suspend fun arbresParIds(ids: Collection<Long>): Map<Long, Arbre> {
        if (ids.isEmpty()) return emptyMap()
        return withContext(Dispatchers.IO) {
            dao.arbresParIds(ids.toList()).associate { it.id to it.toArbre() }
        }
    }

    suspend fun arbresRemarquables(): List<Arbre> =
        withContext(Dispatchers.IO) { dao.arbresRemarquables().map(ArbreEntity::toArbre) }

    suspend fun compterParEspece(genre: String, espece: String): Int =
        withContext(Dispatchers.IO) { dao.compterParEspece(genre, espece) }

    /**
     * Cohérent avec la coloration carte : un arbre non-remarquable « se déverrouille »
     * dès que son espèce est capturée ; un remarquable se déverrouille uniquement
     * via sa propre capture. Pas de double-comptage.
     */
    suspend fun nombreArbresDecouverts(
        capturedSk: Set<Int>,
        capturedRemarquableIds: Set<Long>,
        speciesIndex: SpeciesIndex,
    ): Int = withContext(Dispatchers.IO) {
        var count = capturedRemarquableIds.size
        for (sk in capturedSk) {
            val entry = speciesIndex.get(sk) ?: continue
            count += dao.compterArbresOrdinairesParEspece(entry.genre, entry.espece)
        }
        count
    }

    suspend fun unArbreParEspece(genre: String, espece: String): Arbre? =
        withContext(Dispatchers.IO) { dao.unArbreParEspece(genre, espece)?.toArbre() }

    companion object {
        // Plafond bbox — z14+ sur Paris contient typiquement < 2000 arbres.
        const val DEFAULT_BBOX_LIMIT = 5000

        // Plafond bbox de l'alerte espèce nouvelle (240 m de côté ≈ 100-500
        // arbres en pratique, même sur les mails plantés denses).
        const val NEW_SPECIES_BBOX_LIMIT = 2000
    }
}
