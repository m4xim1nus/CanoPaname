package app.arbre.ui.map

import android.content.Context
import android.view.ViewGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import app.arbre.ArbresApp
import app.arbre.R
import app.arbre.data.rememberCaptureRepository
import app.arbre.data.rememberSpeciesIndex
import app.arbre.util.LocationProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style

// Plancher réduit du FilterSplash (pré-filtre Kotlin < 1 s + setStyle 1-3 s).
private const val FILTER_SPLASH_MIN_MS = 1_000L

/** MapView jetable du mode filtré : créée et détruite avec l'écran. */
internal class FilteredMap(context: Context) : MapSlot {
    override val mapView = MapView(context).apply {
        layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
        )
    }
    override var map: MapLibreMap? by mutableStateOf(null)
    override var style: Style? by mutableStateOf(null)
    override var pinsRendered: Boolean by mutableStateOf(false)
    override var baseMapMissing: Boolean by mutableStateOf(false)
}

/**
 * Cycle de vie et contenu de la carte filtrée : cycle GL relayé depuis le
 * mount, pipeline single-pass, tout meurt au dispose.
 */
@Composable
internal fun FilteredMapEffect(
    slot: FilteredMap,
    filterSpecies: Set<Int>,
    pin: LocationPin,
    camera: MapCameraState,
    onMapClick: (MapLibreMap, LatLng) -> Boolean,
) {
    val ctx = LocalContext.current
    val app = ctx.applicationContext as ArbresApp
    val captureRepo = rememberCaptureRepository()
    val speciesIndex = rememberSpeciesIndex()
    val scope = rememberCoroutineScope()
    val mapView = slot.mapView
    DisposableEffect(Unit) {
        val tStart = android.os.SystemClock.elapsedRealtime()
        val tProcess = app.processStartElapsedMs
        android.util.Log.i(
            "MapScreen",
            "MapView init (process+${tStart - tProcess}ms, filtered)",
        )
        LocationProvider.acquire(ctx, LOCATION_OWNER_MAP_FILTERED)
        mapView.onCreate(null)
        mapView.onStart()
        mapView.onResume()
        mapView.getMapAsync { map ->
            slot.map = map
            // Mêmes réglages UI que le mode normal (cf. commentaire là-bas).
            map.uiSettings.isRotateGesturesEnabled = false
            map.uiSettings.isCompassEnabled = false
            map.cameraPosition = parisCamera(PARIS_OVERVIEW_ZOOM)

            scope.launch { loadFilteredMap(slot, map, app, filterSpecies, pin, tStart) }

            map.addOnCameraMoveStartedListener { reason ->
                if (reason == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE) {
                    camera.userMoved = true
                }
            }
            map.addOnMapClickListener { latLng -> onMapClick(map, latLng) }
        }
        onDispose {
            pin.detachBridge()
            mapView.onPause()
            mapView.onStop()
            mapView.onDestroy()
            LocationProvider.release(LOCATION_OWNER_MAP_FILTERED)
        }
    }

    // Coloration des pins, mode FILTRÉ seulement. En mode normal, cet observer
    // et l'enrichment clusters sont holder-scoped (`launchDiscoveryObservers`,
    // lancés une fois par le pipeline d'init) : ils continuent de tourner
    // pendant que `MapScreen` est démonté — au retour d'une capture, la carte
    // est le plus souvent déjà à jour.
    LaunchedEffect(slot.style) {
        val style = slot.style ?: return@LaunchedEffect
        captureRepo.captured().collect { (species, remarquables) ->
            // Capturer une espèce identifiée d'un genre déverrouille les
            // pins (G, sp.) du même genre (verts). Cohérent avec
            // l'auto-débloquage genre-based appliqué côté Arboretum.
            applyDiscoveryColor(
                style,
                speciesIndex.effectivelyCapturedSpecies(species),
                remarquables,
            )
        }
    }
}

private suspend fun loadFilteredMap(
    slot: FilteredMap,
    map: MapLibreMap,
    app: ArbresApp,
    filterSpecies: Set<Int>,
    pin: LocationPin,
    startedAtMs: Long,
) {
    val tProcess = app.processStartElapsedMs
    val captureRepo = app.captureRepository
    val speciesIndex = app.speciesIndex
    try {
        val loaded = loadStyleOrFallback(map, app.getString(R.string.map_style_url)) { true }
        val style = loaded.style
        slot.baseMapMissing = loaded.isFallback
        android.util.Log.i(
            "MapScreen",
            "Style prêt (process+${android.os.SystemClock.elapsedRealtime() - tProcess}ms)",
        )
        // Single-pass : GeoJSON filtré < 1 Mo (~38 k
        // features pour Platanus max), le freeze
        // d'`addArbresLayers` reste imperceptible.
        // En mode genre (set de N sks), le total reste
        // largement < 1 Mo car limité aux espèces
        // capturées du genre + le sp. — soit un sous-
        // ensemble strict de la fiche-espèce dominante.
        val rawJson = app.arbresGeoJsonAsync.await()
        val tJson = android.os.SystemClock.elapsedRealtime()
        android.util.Log.i(
            "MapScreen",
            "GeoJSON disponible (process+${tJson - tProcess}ms, ${rawJson.length / 1_000_000}Mo)",
        )
        // Enrichi aussi en mode filtré pour que les
        // clusters d'espèce reflètent la progression.
        // Coût négligeable sur < 1 Mo.
        val initialCaptures = withTimeoutOrNull(2000) {
            combine(
                captureRepo.capturedSpeciesIndices(),
                captureRepo.capturedRemarquableIds(),
            ) { s, r -> s to r }.first()
        } ?: (emptySet<Int>() to emptySet<Long>())
        // Étend le set de captures aux sp. genre-débloqués
        // pour la coloration (les pins (G, sp.) de la
        // fiche genre apparaissent verts).
        val effectiveSpecies =
            speciesIndex.effectivelyCapturedSpecies(initialCaptures.first)
        val json = withContext(Dispatchers.Default) {
            enrichGeoJsonWithDiscovery(
                filterGeoJsonBySpecies(
                    rawJson,
                    filterSpecies,
                    initialCaptures.second,
                ),
                effectiveSpecies,
                initialCaptures.second,
            )
        }.also { filtered ->
            val tFilter = android.os.SystemClock.elapsedRealtime()
            android.util.Log.i(
                "MapScreen",
                "GeoJSON filtré sks=$filterSpecies (process+${tFilter - tProcess}ms, ${filtered.length / 1024}ko)",
            )
        }
        addArbresLayers(style, json, withLabels = !loaded.isFallback)
        slot.style = style
        // Pin user APRÈS addArbresLayers, jamais avant : le
        // puck est posé via layerAbove(CLUSTER_COUNT_LAYER_ID),
        // qui DOIT déjà exister — sinon MapLibre lève côté
        // natif (PendingJavaException dans
        // onDidFinishLoadingStyle → abort/SIGABRT). La carte
        // principale tient cette précondition via son
        // DisposableEffect(styleRef) post-init ; ici c'était
        // appelé synchroniquement dans le callback setStyle,
        // avant ce addArbresLayers async → crash systématique
        // sur « Voir sur la carte » avec permission accordée.
        if (LocationProvider.hasFineLocationPermission(app)) {
            pin.enable(map, style)
        }
        val tLayers = android.os.SystemClock.elapsedRealtime()
        android.util.Log.i(
            "MapScreen",
            "Layers posées (process+${tLayers - tProcess}ms, total filtered)",
        )
        // Attendre le rendu effectif (le clustering de la
        // source filtrée peut traîner un peu), puis petit
        // plancher : pré-filtre + setStyle sont souvent
        // < 1 s, le voile flasherait sinon.
        awaitArbresRendered(slot.mapView, map, 6_000)
        awaitSplashFloor(startedAtMs, FILTER_SPLASH_MIN_MS)
        slot.pinsRendered = true
    } catch (e: Throwable) {
        android.util.Log.e("MapScreen", "Échec chargement arbres", e)
    } finally {
        // Ne jamais rester coincé sous le splash si une étape
        // a échoué. Idempotent si le chemin nominal a flippé.
        slot.pinsRendered = true
    }
}
