package app.arbre.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/** Une photo étiquetée : son espèce et le masque de ses variantes. */
data class VariantesPhoto(val speciesIndex: Int, val variants: Int)

@Dao
interface CaptureDao {

    @Insert
    suspend fun insert(capture: CaptureEntity): Long

    @Query("SELECT DISTINCT speciesIndex FROM capture WHERE remarquable = 0")
    fun capturedSpeciesIndices(): Flow<List<Int>>

    @Query("SELECT DISTINCT arbreId FROM capture WHERE remarquable = 1")
    fun capturedRemarquableIds(): Flow<List<Long>>

    @Query("SELECT * FROM capture WHERE arbreId = :arbreId ORDER BY timestamp DESC")
    fun capturesPourArbre(arbreId: Long): Flow<List<CaptureEntity>>

    @Query("SELECT * FROM capture ORDER BY timestamp DESC")
    fun toutesLesCaptures(): Flow<List<CaptureEntity>>

    @Query("SELECT * FROM capture WHERE remarquable = 1 ORDER BY timestamp DESC")
    fun capturesRemarquables(): Flow<List<CaptureEntity>>

    @Query("SELECT MIN(timestamp) FROM capture")
    fun firstCaptureTimestamp(): Flow<Long?>

    @Query("SELECT COUNT(*) FROM capture")
    fun captureCount(): Flow<Int>

    /** Snapshot one-shot pour l'export — pas un Flow, on fige une vue cohérente. */
    @Query("SELECT * FROM capture ORDER BY timestamp ASC")
    suspend fun allCapturesSnapshot(): List<CaptureEntity>

    @Query("SELECT EXISTS(SELECT 1 FROM capture WHERE arbreId = :arbreId AND timestamp = :timestamp)")
    suspend fun captureExists(arbreId: Long, timestamp: Long): Boolean

    @Query("SELECT EXISTS(SELECT 1 FROM capture WHERE speciesIndex = :speciesIndex AND remarquable = 0)")
    suspend fun speciesAlreadyCaptured(speciesIndex: Int): Boolean

    @Query("SELECT speciesIndex, variants FROM capture WHERE variants != 0")
    fun variantesPhotos(): Flow<List<VariantesPhoto>>

    @Query("UPDATE capture SET variants = variants | :bits WHERE id = :captureId")
    suspend fun ajouterVariantes(captureId: Long, bits: Int)

    @Query("UPDATE capture SET variants = variants | :bits WHERE id IN (:captureIds)")
    suspend fun ajouterVariantes(captureIds: List<Long>, bits: Int)

    /** Remplace les seules variantes de [masque] par [bits]. */
    @Query("UPDATE capture SET variants = (variants & ~:masque) | :bits WHERE id = :captureId")
    suspend fun remplacerVariantes(captureId: Long, masque: Int, bits: Int)

    /** Import : la capture est déjà là, on ne fait qu'y ajouter des étiquettes. */
    @Query("UPDATE capture SET variants = variants | :bits WHERE arbreId = :arbreId AND timestamp = :timestamp")
    suspend fun fusionnerVariantes(arbreId: Long, timestamp: Long, bits: Int)

    @Query("DELETE FROM capture WHERE id = :captureId")
    suspend fun deleteById(captureId: Long)
}
