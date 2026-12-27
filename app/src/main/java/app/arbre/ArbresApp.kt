package app.arbre

import android.app.Application
import android.os.SystemClock
import android.util.Log
import android.widget.Toast
import app.arbre.backup.BackupExporter
import app.arbre.backup.BackupImporter
import app.arbre.backup.BackupSession
import app.arbre.data.ArbreDatabase
import app.arbre.data.ArbreRepository
import app.arbre.data.ArrSpeciesIndex
import app.arbre.data.BadgeRepository
import app.arbre.data.CaptureRepository
import app.arbre.data.Classement
import app.arbre.data.DatasetStats
import app.arbre.data.GenreInfoRepository
import app.arbre.data.NewSpeciesAlertStore
import app.arbre.data.OnboardingStore
import app.arbre.data.RadarObscureStore
import app.arbre.data.RemarquableInfoRepository
import app.arbre.data.SpeciesIndex
import app.arbre.data.SpeciesInfoRepository
import app.arbre.data.SpeciesPhotoRepository
import app.arbre.data.SplashTipsRepository
import app.arbre.data.Variante
import app.arbre.data.VariantesCatalogue
import app.arbre.data.VariantesRepository
import app.arbre.hunt.HuntSession
import app.arbre.ui.map.Corpus
import app.arbre.ui.map.buildCorpus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.maplibre.android.MapLibre
import java.io.DataInputStream
import java.util.concurrent.atomic.AtomicReference

private const val TAG = "ArbresApp"
private const val ARBRES_GEOJSON_ASSET = "arbres-paris.geojson"

class ArbresApp : Application() {

    private val database by lazy { ArbreDatabase.get(this) }

    val arbreRepository: ArbreRepository by lazy {
        ArbreRepository(database.arbreDao())
    }

    val captureRepository: CaptureRepository by lazy {
        CaptureRepository(database.captureDao(), { speciesIndex.retenue(it) }, ::tailleReconnue)
    }

    private suspend fun tailleReconnue(arbreId: Long, sk: Int): Variante? {
        if (variantesCatalogue.taille(arbreId) == null) return null
        val arbre = arbreRepository.arbreParId(arbreId) ?: return null
        return variantesCatalogue.tailleReconnue(arbre, speciesIndex.indexOf(arbre), sk)
    }

    private val variantesCatalogue: VariantesCatalogue by lazy {
        VariantesCatalogue.load(this, speciesInfoRepository)
    }

    val variantesRepository: VariantesRepository by lazy {
        VariantesRepository({ variantesCatalogue }, captureRepository, speciesIndex)
    }

    val speciesIndex: SpeciesIndex by lazy { SpeciesIndex.load(this) }
    val datasetStats: DatasetStats by lazy { DatasetStats.load(this) }
    val speciesInfoRepository: SpeciesInfoRepository by lazy { SpeciesInfoRepository.load(this) }
    val speciesPhotoRepository: SpeciesPhotoRepository by lazy { SpeciesPhotoRepository.load(this) }
    val remarquableInfoRepository: RemarquableInfoRepository by lazy {
        RemarquableInfoRepository.load(this)
    }
    val genreInfoRepository: GenreInfoRepository by lazy { GenreInfoRepository.load(this) }
    val arrSpeciesIndex: ArrSpeciesIndex by lazy { ArrSpeciesIndex.load(this) }
    val splashTipsRepository: SplashTipsRepository by lazy {
        SplashTipsRepository.load(this)
    }

    val badgeRepository: BadgeRepository by lazy {
        BadgeRepository(
            captureRepository, arbreRepository, speciesInfoRepository,
            speciesIndex, genreInfoRepository, arrSpeciesIndex,
            Classement.chargerPasses(this, speciesIndex),
        )
    }

    // Eager : pas d'IO, et le service comme l'UI peuvent le
    // toucher tôt sans question d'init croisée.
    val huntSession: HuntSession = HuntSession()

    val onboardingStore: OnboardingStore by lazy { OnboardingStore(this) }

    val radarObscureStore: RadarObscureStore by lazy { RadarObscureStore(this) }

    val newSpeciesAlertStore: NewSpeciesAlertStore by lazy { NewSpeciesAlertStore(this) }

    val backupExporter: BackupExporter by lazy {
        BackupExporter(this, database.captureDao())
    }

    val backupImporter: BackupImporter by lazy {
        BackupImporter(this, database.captureDao(), onImported = captureRepository::reconnaitreTailles)
    }

    val backupSession: BackupSession by lazy { BackupSession(appScope) }

    /** t0 pour les logs de timing du cold start. */
    val processStartElapsedMs: Long = SystemClock.elapsedRealtime()

    /**
     * Travaux qui doivent aboutir même si l'écran qui les a lancés disparaît
     * (préchargement du GeoJSON, enregistrement d'une capture, sauvegarde).
     */
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * Petite écriture demandée par le joueur, qui doit aboutir même si l'écran se
     * ferme. Disque plein : un message, au lieu d'une exception qui fermerait l'app.
     */
    fun enregistrer(bloc: suspend () -> Unit) {
        appScope.launch {
            try {
                bloc()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Enregistrement échoué", e)
                withContext(Dispatchers.Main) {
                    Toast.makeText(
                        this@ArbresApp,
                        "Rien n'a été enregistré. Reste-t-il de la place sur le téléphone ?",
                        Toast.LENGTH_LONG,
                    ).show()
                }
            }
        }
    }

    /**
     * Arbres de la carte préparés dès `onCreate`, en parallèle de l'init MapLibre
     * et Compose. Consommé par la première carte principale (cf. `startMapContent`).
     */
    internal val preloadedCorpus = AtomicReference<Deferred<Corpus>?>()

    /**
     * L'asset brut des arbres (30 Mo). Relu à chaque appel au lieu d'être gardé en
     * mémoire : il ne sert qu'au démarrage, à une nouvelle espèce et aux filtres.
     */
    suspend fun arbresGeoJson(): ByteArray = withContext(Dispatchers.IO) { readArbresGeoJson() }

    private fun readArbresGeoJson(): ByteArray = assets.open(ARBRES_GEOJSON_ASSET).use { asset ->
        // `available()` d'un asset = sa taille restante : pas de tampon à agrandir.
        ByteArray(asset.available()).also { DataInputStream(asset).readFully(it) }
    }

    override fun onCreate() {
        super.onCreate()
        MapLibre.getInstance(this)
        preloadedCorpus.set(appScope.async { buildCorpus(this@ArbresApp) })
        // Ouvre la base au plus tôt et hors main : après une mise à jour du
        // dataset, l'ouverture dure quelques secondes (cf. `DatasetSync`).
        appScope.launch {
            database.openHelper.writableDatabase
            captureRepository.reconnaitreTailles()
        }
        // Lu dès la première composition de la carte : autant parser hors main.
        appScope.launch { speciesInfoRepository }
    }
}
