package app.arbre.data

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

/** Table `capture` en mémoire. Les Flows donnent l'état du moment, une seule fois. */
class FakeCaptureDao : CaptureDao {
    val inserts = mutableListOf<CaptureEntity>()

    override suspend fun insert(capture: CaptureEntity): Long {
        val id = inserts.size + 1L
        inserts.add(capture.copy(id = id))
        return id
    }

    override suspend fun captureExists(arbreId: Long, timestamp: Long): Boolean =
        inserts.any { it.arbreId == arbreId && it.timestamp == timestamp }

    override fun capturedSpeciesIndices(): Flow<List<Int>> =
        flowOf(inserts.filter { !it.remarquable }.map { it.speciesIndex }.distinct())

    override fun capturedRemarquableIds(): Flow<List<Long>> =
        flowOf(inserts.filter { it.remarquable }.map { it.arbreId }.distinct())

    override fun capturesPourArbre(arbreId: Long): Flow<List<CaptureEntity>> =
        flowOf(inserts.filter { it.arbreId == arbreId })

    override fun toutesLesCaptures(): Flow<List<CaptureEntity>> = flowOf(inserts.toList())
    override fun capturesRemarquables(): Flow<List<CaptureEntity>> = flowOf(inserts.filter { it.remarquable })
    override fun firstCaptureTimestamp(): Flow<Long?> = flowOf(inserts.minOfOrNull { it.timestamp })
    override fun captureCount(): Flow<Int> = flowOf(inserts.size)
    override suspend fun allCapturesSnapshot(): List<CaptureEntity> = inserts.toList()

    override suspend fun deleteById(captureId: Long) {
        inserts.removeAll { it.id == captureId }
    }

    override fun variantesPhotos(): Flow<List<VariantesPhoto>> =
        flowOf(inserts.filter { it.variants != 0 }.map { VariantesPhoto(it.speciesIndex, it.variants) })

    override suspend fun ajouterVariantes(captureId: Long, bits: Int) = modifier({ it.id == captureId }) { it or bits }

    override suspend fun ajouterVariantes(captureIds: List<Long>, bits: Int) =
        modifier({ it.id in captureIds }) { it or bits }

    override suspend fun remplacerVariantes(captureId: Long, masque: Int, bits: Int) =
        modifier({ it.id == captureId }) { (it and masque.inv()) or bits }

    override suspend fun fusionnerVariantes(arbreId: Long, timestamp: Long, bits: Int) =
        modifier({ it.arbreId == arbreId && it.timestamp == timestamp }) { it or bits }

    private fun modifier(lesquelles: (CaptureEntity) -> Boolean, variants: (Int) -> Int) {
        inserts.replaceAll { if (lesquelles(it)) it.copy(variants = variants(it.variants)) else it }
    }
}
