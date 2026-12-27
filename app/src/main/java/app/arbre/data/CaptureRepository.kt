package app.arbre.data

import android.database.sqlite.SQLiteException
import android.util.Log
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/**
 * Émis après chaque INSERT réussi pour déclencher l'animation climax sans
 * repasser par un signal d'horodatage Room. `isFirstOfSpecies` est calculé
 * AVANT l'insert et reste valide *toutes saisons confondues*.
 */
data class CaptureEvent(
    val captureId: Long,
    /** Celui de la photo : la date des badges qu'elle fait gagner. */
    val timestamp: Long,
    val arbreId: Long,
    val speciesIndex: Int,
    val remarquable: Boolean,
    val isFirstOfSpecies: Boolean,
    val latitudeDevice: Double,
    val longitudeDevice: Double,
    /** Bébé ou géant, si cette photo est la première de l'espèce à le montrer. */
    val nouvelleTaille: Variante? = null,
)

/**
 * Toutes les écritures captures passent par ici. Les Flows Room ré-émettent
 * à chaque INSERT, ce qui propage la bascule gris → vert jusqu'à l'expression
 * `circleColor` de la layer MapLibre. `withContext(IO)` : cf. [ArbreRepository].
 *
 * [especeRetenue] traduit les espèces fusionnées depuis la photo
 * ([SpeciesIndex.retenue]) ; rien n'est réécrit en base, tout ce qui sort d'ici est traduit.
 *
 * [tailleDe] : cette photo d'un arbre de l'espèce `sk` montre-t-elle un bébé ou un
 * géant ? Appelé hors main.
 */
class CaptureRepository(
    private val dao: CaptureDao,
    private val especeRetenue: (sk: Int) -> Int,
    private val tailleDe: suspend (arbreId: Long, sk: Int) -> Variante? = { _, _ -> null },
) {

    private val _captureConfirmed = MutableSharedFlow<CaptureEvent>(extraBufferCapacity = 4)
    val captureConfirmed: SharedFlow<CaptureEvent> = _captureConfirmed

    fun capturedSpeciesIndices(): Flow<Set<Int>> =
        dao.capturedSpeciesIndices().map { sks -> sks.mapTo(HashSet(), especeRetenue) }

    /** Capture ordinaire (hors remarquables) de l'espèce, toutes saisons confondues. */
    suspend fun speciesAlreadyCaptured(speciesIndex: Int): Boolean =
        withContext(Dispatchers.IO) { speciesIndex in capturedSpeciesIndices().first() }

    fun capturedRemarquableIds(): Flow<Set<Long>> =
        dao.capturedRemarquableIds().map { it.toSet() }

    fun capturesPourArbre(arbreId: Long): Flow<List<Capture>> =
        dao.capturesPourArbre(arbreId).map(::traduire)

    fun toutesLesCaptures(): Flow<List<Capture>> =
        dao.toutesLesCaptures().map(::traduire)

    fun capturesRemarquables(): Flow<List<Capture>> =
        dao.capturesRemarquables().map(::traduire)

    private fun traduire(rows: List<CaptureEntity>): List<Capture> = rows.map { it.toCapture(especeRetenue) }

    fun firstCaptureTimestamp(): Flow<Long?> = dao.firstCaptureTimestamp()

    fun captureCount(): Flow<Int> = dao.captureCount()

    suspend fun insertCapture(
        arbreId: Long,
        speciesIndex: Int,
        remarquable: Boolean,
        latitudeDevice: Double,
        longitudeDevice: Double,
        photoPath: String,
        timestamp: Long = System.currentTimeMillis(),
    ): Long = withContext(Dispatchers.IO) {
        val isFirstOfSpecies = !remarquable && !speciesAlreadyCaptured(speciesIndex)
        // Reconnue à la capture et enregistrée : l'arbre aura grandi au prochain refresh.
        val taille = tailleDe(arbreId, speciesIndex)
        val nouvelleTaille = taille?.takeIf { it !in variantesParEspece().first()[speciesIndex].orZero().versVariantes() }
        val rowId = dao.insert(
            CaptureEntity(
                arbreId = arbreId,
                speciesIndex = speciesIndex,
                remarquable = remarquable,
                timestamp = timestamp,
                latitudeDevice = latitudeDevice,
                longitudeDevice = longitudeDevice,
                photoPath = photoPath,
                season = Season.fromTimestamp(timestamp).storedValue,
                variants = taille?.bit ?: 0,
            )
        )
        _captureConfirmed.tryEmit(
            CaptureEvent(
                captureId = rowId,
                timestamp = timestamp,
                arbreId = arbreId,
                speciesIndex = speciesIndex,
                remarquable = remarquable,
                isFirstOfSpecies = isFirstOfSpecies,
                latitudeDevice = latitudeDevice,
                longitudeDevice = longitudeDevice,
                nouvelleTaille = nouvelleTaille,
            )
        )
        rowId
    }

    /** Espèce → masque des variantes montrées par ses photos, remarquables compris. */
    fun variantesParEspece(): Flow<Map<Int, Int>> = dao.variantesPhotos().map { photos ->
        photos.groupingBy { especeRetenue(it.speciesIndex) }.fold(0) { bits, photo -> bits or photo.variants }
    }

    /** Réponse à la question posée après la photo. */
    suspend fun ajouterSaisons(captureId: Long, saisons: Set<Variante>) = withContext(Dispatchers.IO) {
        dao.ajouterVariantes(captureId, saisons.masque() and Variante.MASQUE_SAISONS)
    }

    /** Correction depuis la photo : [saisons] remplace ce qui était étiqueté, la taille reste. */
    suspend fun corrigerSaisons(captureId: Long, saisons: Set<Variante>) = withContext(Dispatchers.IO) {
        dao.remplacerVariantes(
            captureId,
            masque = Variante.MASQUE_SAISONS,
            bits = saisons.masque() and Variante.MASQUE_SAISONS,
        )
    }

    /**
     * Inscrit bébé et géant sur les photos qui ne les portent pas encore : celles
     * d'avant les variantes, et celles d'une sauvegarde ancienne. Une taille déjà
     * inscrite ne change plus. Idempotent, lancé au démarrage et après un import. Un
     * échec (disque plein) n'est que noté : on réessaiera au prochain démarrage.
     */
    suspend fun reconnaitreTailles() = withContext(Dispatchers.IO) {
        try {
            inscrireTailles()
        } catch (e: SQLiteException) {
            Log.e("CaptureRepository", "Tailles non inscrites", e)
        }
    }

    private suspend fun inscrireTailles() {
        val parTaille = dao.allCapturesSnapshot()
            .filter { it.variants and Variante.MASQUE_TAILLES == 0 }
            .groupBy({ tailleDe(it.arbreId, especeRetenue(it.speciesIndex)) }, { it.id })
        // Écrites en lots : chaque écriture réveille tous les écrans.
        for ((taille, ids) in parTaille) {
            if (taille != null) ids.chunked(LOT_SQL).forEach { dao.ajouterVariantes(it, taille.bit) }
        }
    }

    /**
     * Suppression d'une capture : DELETE row d'abord (cascade Flow immédiate),
     * puis fichier disque en best-effort. Une photo orpheline ne casse rien
     * (aucun écran ne liste le filesystem) ; à l'inverse, un fichier supprimé
     * sous une row vivante laisserait un thumbnail cassé.
     */
    suspend fun deleteCapture(capture: Capture, photoFile: File): Boolean = withContext(Dispatchers.IO) {
        dao.deleteById(capture.id)
        runCatching { !photoFile.exists() || photoFile.delete() }
            .getOrDefault(false)
    }
}

/** SQLite plafonne à 999 paramètres par requête jusqu'à Android 10. */
private const val LOT_SQL = 900

private fun Int?.orZero(): Int = this ?: 0
