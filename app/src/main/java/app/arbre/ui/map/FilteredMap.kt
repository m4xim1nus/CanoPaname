package app.arbre.ui.map

import android.content.Context
import android.os.SystemClock
import android.util.Log
import android.view.ViewGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.arbre.ArbresApp
import app.arbre.util.LocationProvider
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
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
    override val rendering = MutableStateFlow(false)
}

/**
 * Cycle de vie et contenu de la carte filtrée : cycle GL relayé depuis le
 * mount, tout meurt au dispose.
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
    val scope = rememberCoroutineScope()
    val mapView = slot.mapView
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(Unit) {
        val startedAtMs = SystemClock.elapsedRealtime()
        mapView.onCreate(null)
        fun enablePin(map: MapLibreMap?, style: Style?) {
            if (map != null && style != null) pin.enable(map, style)
        }
        fun start() {
            if (slot.rendering.value) return
            slot.rendering.value = true
            mapView.onStart()
            mapView.onResume()
            LocationProvider.acquire(ctx, LOCATION_OWNER_MAP_FILTERED)
            pin.visible = true
            enablePin(slot.map, slot.style)
        }
        fun stop() {
            if (!slot.rendering.value) return
            slot.rendering.value = false
            pin.disable(slot.map)
            LocationProvider.release(LOCATION_OWNER_MAP_FILTERED)
            mapView.onPause()
            mapView.onStop()
        }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_START) start() else if (event == Lifecycle.Event.ON_STOP) stop()
        }
        lifecycle.addObserver(observer) // rejoue ON_START si l'écran est déjà visible
        mapView.getMapAsync { map ->
            slot.map = map
            // Mêmes réglages UI que le mode normal (cf. commentaire là-bas).
            map.uiSettings.isRotateGesturesEnabled = false
            map.uiSettings.isCompassEnabled = false
            map.cameraPosition = parisCamera(PARIS_OVERVIEW_ZOOM)

            scope.launch {
                runWithStyle(app, slot, map, listOf(PinLayers.CORPUS)) { style ->
                    launch { enablePin(map, style) } // un échec ici ne doit pas retenir le splash
                    showFilteredPins(slot, map, app, style, filterSpecies, startedAtMs)
                }
            }

            map.addOnCameraMoveStartedListener { reason ->
                if (reason == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE) {
                    camera.userMoved = true
                }
            }
            map.addOnMapClickListener { latLng -> onMapClick(map, latLng) }
        }
        onDispose {
            lifecycle.removeObserver(observer)
            stop()
            mapView.onDestroy()
        }
    }
}

/**
 * Contenu de la carte filtrée : le subset seul, dans la source du corpus. Poussé
 * APRÈS la pose des layers (et pas à la construction de la source), pour que le
 * splash reste fluide pendant le regroupement.
 */
private suspend fun CoroutineScope.showFilteredPins(
    slot: FilteredMap,
    map: MapLibreMap,
    app: ArbresApp,
    style: Style,
    filterSpecies: Set<Int>,
    startedAtMs: Long,
) {
    try {
        val captured = withTimeoutOrNull(2_000) { app.captureRepository.captured().first() } ?: NOTHING_CAPTURED
        val json = buildPins(app, captured) { _, sk -> sk in filterSpecies }
        launch { observeDiscoveryColor(app, style) }
        PinLayers.CORPUS.setGeoJsonAndAwait(slot.mapView, style, json)
        Log.i(
            "FilteredMap",
            "sks=$filterSpecies poussés (${SystemClock.elapsedRealtime() - startedAtMs} ms, ${json.length / 1024} ko)",
        )
        // Petit plancher : tout ça prend souvent < 1 s, le voile flasherait sinon.
        awaitArbresRendered(slot, map, 6_000)
        awaitSplashFloor(startedAtMs, FILTER_SPLASH_MIN_MS)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        Log.e("FilteredMap", "Échec chargement arbres", e)
    }
    // Même après un échec : ne jamais rester coincé sous le splash.
    if (!slot.pinsRendered) capIdleRendering(slot.mapView, map)
    slot.pinsRendered = true
}
