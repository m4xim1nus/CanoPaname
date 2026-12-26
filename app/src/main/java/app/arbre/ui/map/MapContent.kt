package app.arbre.ui.map

import android.graphics.RectF
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleStartEffect
import app.arbre.ArbresApp
import app.arbre.util.LocationProvider
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style

// Durée minimale d'affichage du ColdStartSplash sur un cold-start fresh, pour
// qu'il ne flashe pas sur un device rapide (le temps de lire un tip). Mesurée
// depuis le mount de `MapScreen`. NON appliquée au remount (carte déjà rendue)
// ni en mode filtré.
private const val COLD_SPLASH_MIN_MS = 2_500L

// La base met quelques secondes à s'ouvrir après une mise à jour du dataset. Au-delà,
// les arbres s'affichent sans les découvertes, que `observeCorpus` rattrape.
private const val CAPTURES_TIMEOUT_MS = 8_000L

private const val SWAP_TIMEOUT_MS = 600L

private const val TAG = "MapContent"

internal val NOTHING_CAPTURED = Captured(emptySet(), emptySet())

// Plancher de durée du splash : on garde le voile vert affiché au moins le
// temps de lire un tip avant de flipper `arbresPrets`. Mesuré depuis le départ
// du pipeline de contenu (= 1er mount en mode normal, mount en mode filtré).
internal suspend fun awaitSplashFloor(sinceMs: Long, minMs: Long) {
    val elapsed = android.os.SystemClock.elapsedRealtime() - sinceMs
    if (elapsed < minMs) delay(minMs - elapsed)
}

// `GeoJsonSource.setGeoJson(String)` sur une source déjà attachée — et, dans
// une moindre mesure, le parse + clustering du ctor sur un gros corpus —
// traitent les features EN BACKGROUND : la pose des layers rend la main bien
// avant que les pins/clusters soient réellement rendus (1-3 s de décalage
// observé sur device pour les 217 k features). Tant que le splash est levé,
// on attend donc que la source ait produit des features rendues à l'écran —
// sinon le voile s'efface sur une « carte vide ». Timeout de sécurité au cas
// (improbable dans Paris) où le viewport ne couvre aucun arbre. Le timeout
// ne court que quand la view est attachée et layoutée : détachée (pipeline
// qui continue pendant l'onboarding ou une nav), elle ne rend RIEN — un
// timeout qui courrait là flipperait `pinsRendered` sur une carte jamais
// rendue, et le remount lèverait le voile sur une carte vide.
internal suspend fun awaitArbresRendered(
    mapView: MapView,
    map: MapLibreMap,
    timeoutMs: Long,
    pins: PinLayers = PinLayers.CORPUS,
) {
    var visibleElapsedMs = 0L
    while (visibleElapsedMs < timeoutMs) {
        if (mapView.isAttachedToWindow && mapView.width > 0) {
            val screen = RectF(0f, 0f, mapView.width.toFloat(), mapView.height.toFloat())
            val rendered = map.queryRenderedFeatures(
                screen, pins.pointsId, pins.clustersId,
            )
            if (rendered.isNotEmpty()) return
            visibleElapsedMs += 120
        }
        delay(120)
    }
}

/**
 * Mode normal : ce que la carte persistante du [MapHost] demande à chaque mount.
 * Son cycle GL est relayé depuis l'Activity par le holder.
 */
@Composable
internal fun PersistentMapEffect(
    host: MapHost,
    pin: LocationPin,
    camera: MapCameraState,
    hasPreciseLocation: Boolean,
    onMapClick: (MapLibreMap, LatLng) -> Boolean,
) {
    val ctx = LocalContext.current
    val app = ctx.applicationContext as ArbresApp

    // Rendu de la view persistante gelé pendant l'absence (cf. MapHost.screenAttached).
    DisposableEffect(Unit) {
        android.util.Log.i(
            "MapScreen",
            "mount normal (initStarted=${host.contentInitStarted}, " +
                "pinsRendered=${host.pinsRendered})",
        )
        host.screenAttached()
        onDispose {
            android.util.Log.i("MapScreen", "dispose normal")
            host.screenDetached()
        }
    }

    // GPS actif seulement quand la carte est à l'écran ET l'app au premier plan :
    // en arrière-plan, seule la chasse audio garde sa part.
    LifecycleStartEffect(Unit) {
        LocationProvider.acquire(ctx, LOCATION_OWNER_MAP)
        onStopOrDispose { LocationProvider.release(LOCATION_OWNER_MAP) }
    }

    LaunchedEffect(Unit) { startMapContent(host, app) }

    // Listeners d'interaction per-mount — add au mount, remove au dispose
    // (leurs closures capturent le ViewModel et l'état du mount courant).
    DisposableEffect(host.map) {
        val map = host.map
        if (map == null) {
            onDispose {}
        } else {
            val clickListener = MapLibreMap.OnMapClickListener { latLng ->
                onMapClick(map, latLng)
            }
            // Geste utilisateur sur la carte → coupe le recadrage GPS auto.
            val moveListener = MapLibreMap.OnCameraMoveStartedListener { reason ->
                if (reason == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE) {
                    camera.userMoved = true
                }
            }
            map.addOnMapClickListener(clickListener)
            map.addOnCameraMoveStartedListener(moveListener)
            onDispose {
                map.removeOnMapClickListener(clickListener)
                map.removeOnCameraMoveStartedListener(moveListener)
            }
        }
    }

    // Pin user + bridge GPS MapLibre re-attachés à chaque mount ou retour
    // au premier plan, détachés sinon — pas de fix MapLibre consommé en arrière-plan sur les
    // autres écrans. Le LocationComponent est aussi désactivé :
    // son pulse (`pulseEnabled`) est un ValueAnimator infini main-thread
    // qui continuerait d'invalider la carte gelée. `LocationPin.enable` le
    // réactive au retour. Au 1er run le style n'est pas prêt au
    // mount : l'effet re-tire quand `host.style` se peuple, et quand la
    // permission arrive.
    LifecycleStartEffect(host.map, host.style, hasPreciseLocation) {
        val map = host.map
        val style = host.style
        if (map != null && style != null && LocationProvider.hasFineLocationPermission(ctx)) {
            pin.enable(map, style)
        }
        onStopOrDispose {
            pin.disable(map)
        }
    }
}

/**
 * Init contenu one-shot (caméra initiale, style, arbres, observers), dans le
 * scope du holder : survit à une nav pendant le chargement — le pipeline
 * continue d'avancer pendant l'absence et les remounts se raccordent à
 * `host.map` / `host.style` / `host.pinsRendered` au lieu de relancer. Aucune
 * référence au ViewModel ni à l'état per-mount ici (le mount qui a lancé l'init
 * peut être mort quand le style aboutit).
 *
 * Une seule vague : le corpus est préparé, découvertes comprises, pendant que
 * le style charge, puis poussé une fois. Le voile reste opaque jusqu'à ce que
 * les pins soient réellement rendus — `setGeoJson` rend la main 1-3 s avant.
 */
internal fun startMapContent(host: MapHost, app: ArbresApp) {
    if (host.contentInitStarted) return
    host.contentInitStarted = true
    val startedAtMs = SystemClock.elapsedRealtime()
    logStep(app, "MapView init")
    host.mapView.getMapAsync { map ->
        host.map = map
        // Rotation bloquée : la boussole en edge-to-edge se retrouve sous
        // l'inset status bar et devient intappable. Sans rotation libre,
        // la boussole n'a plus de raison d'être — d'où `isCompassEnabled`.
        map.uiSettings.isRotateGesturesEnabled = false
        map.uiSettings.isCompassEnabled = false
        capIdleRendering(host.mapView, map)
        // One-shot par vie du holder : entre deux mounts, la caméra
        // persiste dans la view elle-même — rien à restaurer ici.
        map.cameraPosition = computeInitialCamera(app)

        host.scope.launch {
            runWithStyle(app, host, map, PinLayers.entries) { style ->
                logStep(app, "Style prêt")
                host.appliedQuickFilter = null // sources neuves : corpus visible, pas de subset
                launch { observeDiscoveryColor(app, style) }
                var pushed: Captured? = null
                try {
                    val corpus = app.preloadedCorpus.getAndSet(null)?.await() ?: buildCorpus(app)
                    PinLayers.CORPUS.setGeoJson(style, corpus.json)
                    pushed = corpus.captured
                    logStep(app, "GeoJSON poussé (${corpus.json.length / 1_000_000} Mo)")
                    if (!host.pinsRendered) {
                        awaitArbresRendered(host.mapView, map, 10_000)
                        logStep(app, "Arbres rendus à l'écran")
                        awaitSplashFloor(startedAtMs, COLD_SPLASH_MIN_MS)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    // OOM possible au parse. L'observer du corpus retentera.
                    Log.e(TAG, "Échec chargement arbres", e)
                }
                // Même après un échec : ne jamais rester coincé sous le splash.
                host.pinsRendered = true
                launch { observeCorpus(app, style, pushed) }
                launch { observeQuickFilter(host, app, map, style) }
            }
        }
    }
}

private fun logStep(app: ArbresApp, step: String) {
    Log.i(TAG, "$step (process+${SystemClock.elapsedRealtime() - app.processStartElapsedMs} ms)")
}

/** Corpus prêt à pousser. [captured] est `null` si les captures n'ont pas pu être lues à temps. */
internal class Corpus(val json: String, val captured: Captured?)

internal suspend fun buildCorpus(app: ArbresApp): Corpus {
    val captured = withTimeoutOrNull(CAPTURES_TIMEOUT_MS) { app.captureRepository.captured().first() }
    return Corpus(buildPins(app, captured ?: NOTHING_CAPTURED), captured)
}

/** GeoJSON des arbres (tous, ou seulement [onlySks]) avec l'état de découverte de [captured]. */
internal suspend fun buildPins(app: ArbresApp, captured: Captured, onlySks: Set<Int>? = null): String {
    val raw = app.arbresGeoJson()
    return withContext(Dispatchers.Default) {
        buildArbresGeoJson(
            raw = raw,
            // Capturer une espèce identifiée d'un genre déverrouille les pins
            // (G, sp.) du même genre — cohérent avec l'Arboretum.
            unlockedSks = app.speciesIndex.effectivelyCapturedSpecies(captured.species),
            capturedRemarquables = captured.remarquables,
            onlySks = onlySks,
        )
    }
}

// ——— Observers, lancés par le pipeline ci-dessus pour la durée d'un style. Ils
// survivent au démontage de `MapScreen` et tiennent la carte à jour pendant
// l'absence : aucune référence à l'état per-mount ici.

/**
 * Recolore les pins à chaque capture ou suppression : swap d'expression paint
 * (coût ∝ nb d'espèces capturées, pas au nb d'arbres) — sub-frame.
 */
internal suspend fun observeDiscoveryColor(app: ArbresApp, style: Style) {
    app.captureRepository.captured().collect { (species, remarquables) ->
        surviving("Coloration des pins") {
            applyDiscoveryColor(style, app.speciesIndex.effectivelyCapturedSpecies(species), remarquables)
        }
    }
}

/**
 * Re-pousse le corpus quand les captures changent : c'est le regroupement qui
 * additionne les découvertes, donc la couleur des clusters. [initial] = captures
 * déjà dans la source. Indépendant du filtre rapide, qui a sa propre source.
 */
@OptIn(FlowPreview::class)
private suspend fun observeCorpus(app: ArbresApp, style: Style, initial: Captured?) {
    var pushed = initial
    app.captureRepository.captured().debounce(1_000).collectLatest { captured ->
        if (captured == pushed) return@collectLatest
        surviving("Mise à jour des arbres") {
            PinLayers.CORPUS.setGeoJson(style, buildPins(app, captured))
            pushed = captured
            Log.i(TAG, "Corpus re-poussé après capture")
        }
    }
}

/**
 * Applique `host.quickFilter` : remplit la source [PinLayers.FILTER], attend
 * qu'elle soit dessinée, puis cache le corpus. Retirer le filtre ré-affiche le
 * corpus, resté en mémoire. Une capture pendant le filtre met le subset à jour.
 */
@OptIn(FlowPreview::class)
private suspend fun observeQuickFilter(host: MapHost, app: ArbresApp, map: MapLibreMap, style: Style) {
    var subsetShown = false
    combine(
        app.captureRepository.captured().debounce(1_000),
        snapshotFlow { host.quickFilter },
        ::Pair,
    ).collectLatest { (captured, filter) ->
        val startedAtMs = SystemClock.elapsedRealtime()
        val ok = surviving("Filtre rapide") {
            if (filter != null) {
                val json = buildPins(app, captured, filter.sks)
                subsetShown = true
                PinLayers.FILTER.setVisible(style, true)
                PinLayers.FILTER.setGeoJsonAndAwait(host.mapView, style, json)
                // Borne courte : le subset peut n'avoir aucun arbre à l'écran.
                awaitArbresRendered(host.mapView, map, SWAP_TIMEOUT_MS, PinLayers.FILTER)
                PinLayers.CORPUS.setVisible(style, false)
                host.appliedQuickFilter = filter
                Log.i(TAG, "Filtre rapide ${filter.sks} (${SystemClock.elapsedRealtime() - startedAtMs} ms)")
            } else if (subsetShown) {
                PinLayers.CORPUS.setVisible(style, true)
                host.appliedQuickFilter = null
                awaitArbresRendered(host.mapView, map, SWAP_TIMEOUT_MS, PinLayers.CORPUS)
                Log.i(TAG, "Filtre rapide retiré (${SystemClock.elapsedRealtime() - startedAtMs} ms)")
                PinLayers.FILTER.setVisible(style, false)
                PinLayers.FILTER.setGeoJson(style, EMPTY_GEOJSON)
                subsetShown = false
            }
        }
        // On réaligne le filtre désiré sur ce que la carte montre vraiment,
        // sinon le bandeau resterait bloqué sur son spinner.
        if (!ok && host.quickFilter == filter) host.quickFilter = host.appliedQuickFilter
    }
}

/** Un observer doit survivre à un échec (OOM possible) : la prochaine capture retentera. */
private inline fun surviving(what: String, block: () -> Unit): Boolean = try {
    block()
    true
} catch (e: CancellationException) {
    throw e
} catch (e: Throwable) {
    Log.e(TAG, "$what en échec", e)
    false
}
