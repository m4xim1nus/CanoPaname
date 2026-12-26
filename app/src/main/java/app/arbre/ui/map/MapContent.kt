package app.arbre.ui.map

import android.graphics.RectF
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import app.arbre.ArbresApp
import app.arbre.R
import app.arbre.data.CaptureRepository
import app.arbre.data.SpeciesIndex
import app.arbre.data.rememberCaptureRepository
import app.arbre.data.rememberSpeciesIndex
import app.arbre.util.LocationProvider
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style

// Durée minimale d'affichage du ColdStartSplash sur un cold-start fresh, pour
// qu'il ne flashe pas sur un device rapide (le temps de lire un tip). Mesurée
// depuis le mount de `MapScreen`. NON appliquée quand on pose un GeoJSON enrichi
// déjà en cache (remount retour Profil → Map) ni en mode filtré.
private const val COLD_SPLASH_MIN_MS = 2_500L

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
internal suspend fun awaitArbresRendered(mapView: MapView, map: MapLibreMap, timeoutMs: Long) {
    var visibleElapsedMs = 0L
    while (visibleElapsedMs < timeoutMs) {
        if (mapView.isAttachedToWindow && mapView.width > 0) {
            val screen = RectF(0f, 0f, mapView.width.toFloat(), mapView.height.toFloat())
            val rendered = map.queryRenderedFeatures(
                screen, POINTS_LAYER_ID, CLUSTERS_LAYER_ID,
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
    val styleUrl = stringResource(R.string.map_style_url)
    val captureRepo = rememberCaptureRepository()
    val speciesIndex = rememberSpeciesIndex()

    // GPS actif uniquement quand la carte est à l'écran ; le rendu de la
    // view persistante est gelé pendant l'absence (cf. MapHost.screenAttached).
    DisposableEffect(Unit) {
        android.util.Log.i(
            "MapScreen",
            "mount normal (initStarted=${host.contentInitStarted}, " +
                "pinsRendered=${host.pinsRendered})",
        )
        host.screenAttached()
        LocationProvider.acquire(ctx, LOCATION_OWNER_MAP)
        onDispose {
            android.util.Log.i("MapScreen", "dispose normal")
            LocationProvider.release(LOCATION_OWNER_MAP)
            host.screenDetached()
        }
    }

    LaunchedEffect(Unit) { startMapContent(host, app, styleUrl, captureRepo, speciesIndex) }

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

    // Pin user + bridge GPS MapLibre re-attachés à chaque mount, détachés
    // au dispose — pas de fix MapLibre consommé en arrière-plan sur les
    // autres écrans. Le LocationComponent est aussi désactivé au dispose :
    // son pulse (`pulseEnabled`) est un ValueAnimator infini main-thread
    // qui continuerait d'invalider la carte gelée. `LocationPin.enable` le
    // réactive au mount suivant. Au 1er run le style n'est pas prêt au
    // mount : l'effet re-tire quand `host.style` se peuple, et quand la
    // permission arrive.
    DisposableEffect(host.map, host.style, hasPreciseLocation) {
        val map = host.map
        val style = host.style
        if (map != null && style != null && LocationProvider.hasFineLocationPermission(ctx)) {
            pin.enable(map, style)
        }
        onDispose {
            pin.detachBridge()
            map?.locationComponent
                ?.takeIf { it.isLocationComponentActivated }
                ?.isLocationComponentEnabled = false
        }
    }
}

/**
 * Init contenu one-shot (caméra initiale, style, layers, push GeoJSON), dans le
 * scope du holder : survit à une nav pendant le chargement — le pipeline
 * continue d'avancer pendant l'absence et les remounts se raccordent à
 * `host.map` / `host.style` / `host.pinsRendered` au lieu de relancer. Aucune
 * référence au ViewModel ni à l'état per-mount ici (le mount qui a lancé l'init
 * peut être mort quand le style aboutit).
 */
internal fun startMapContent(
    host: MapHost,
    app: ArbresApp,
    styleUrl: String,
    captureRepo: CaptureRepository,
    speciesIndex: SpeciesIndex,
) {
    if (host.contentInitStarted) return
        host.contentInitStarted = true
        val tStart = android.os.SystemClock.elapsedRealtime()
        val tProcess = app.processStartElapsedMs
        android.util.Log.i(
            "MapScreen",
            "MapView init (process+${tStart - tProcess}ms)",
        )
        host.mapView.getMapAsync { map ->
            host.map = map
            // Rotation bloquée : la boussole en edge-to-edge se retrouve sous
            // l'inset status bar et devient intappable. Sans rotation libre,
            // la boussole n'a plus de raison d'être — d'où `isCompassEnabled`.
            map.uiSettings.isRotateGesturesEnabled = false
            map.uiSettings.isCompassEnabled = false
            // One-shot par vie du holder : entre deux mounts, la caméra
            // persiste dans la view elle-même — rien à restaurer ici.
            map.cameraPosition = computeInitialCamera(app)

            host.scope.launch {
                try {
                    val loaded = loadStyleOrFallback(map, styleUrl) { host.isRendering }
                    val style = loaded.style
                    host.baseMapMissing = loaded.isFallback
                    android.util.Log.i(
                        "MapScreen",
                        "Style prêt (process+${android.os.SystemClock.elapsedRealtime() - tProcess}ms)",
                    )
                    // Cold-start global, 2-passes : on pose les layers
                    // sur une source VIDE (instantané), puis on injecte
                    // les 217 k features via `setArbresGeoJson` — qui
                    // parse + cluster en background et ne bloque pas le
                    // UI thread. Le voile reste PLEINEMENT OPAQUE jusqu'à
                    // ce que les pins/clusters soient réellement rendus
                    // (`awaitArbresRendered` plus bas). Si on flippait
                    // `pinsRendered` avant que `setGeoJson` n'ait fini
                    // de parser, le voile s'effacerait sur une carte
                    // vide pendant 1-3 s, le temps du parse async.
                    addArbresLayers(style, EMPTY_GEOJSON, withLabels = !loaded.isFallback)
                    host.style = style
                    launchDiscoveryObservers(host, app, captureRepo, speciesIndex, style)
                    val tEmpty = android.os.SystemClock.elapsedRealtime()
                    android.util.Log.i(
                        "MapScreen",
                        "Layers vides posées (process+${tEmpty - tProcess}ms)",
                    )
                    // Si on a déjà un GeoJSON enrichi cached (process
                    // survivant à la mort du holder, ex. rotation), on
                    // le pose direct — pins ET clusters bons d'un coup,
                    // 1 seul freeze UI. Sinon (cold-start fresh), on
                    // pose le rawJson nu pour que les pins apparaissent
                    // ASAP (~700 ms) ; le LaunchedEffect mid-session
                    // déboucera l'enrichment ~1 s plus tard et
                    // re-poussera l'enrichi en 2e wave. Enrich des
                    // 217 k features = ~5-15 s sur device, trop
                    // coûteux pour bloquer le 1er paint.
                    val cached = app.enrichedGeoJson.value
                    val initialJson = cached ?: app.arbresGeoJsonAsync.await()
                    val tJson = android.os.SystemClock.elapsedRealtime()
                    android.util.Log.i(
                        "MapScreen",
                        "GeoJSON ${if (cached != null) "(cache enrichi)" else "(raw)"} disponible " +
                            "(process+${tJson - tProcess}ms, ${initialJson.length / 1_000_000}Mo)",
                    )
                    setArbresGeoJson(style, initialJson)
                    val tLayers = android.os.SystemClock.elapsedRealtime()
                    android.util.Log.i(
                        "MapScreen",
                        "GeoJSON poussé dans la source (process+${tLayers - tProcess}ms, parse async en cours)",
                    )
                    // Le setGeoJson ci-dessus parse + cluster en
                    // background : on attend que les pins/clusters
                    // soient effectivement rendus avant de baisser
                    // le voile (sinon « carte vide » 1-3 s).
                    awaitArbresRendered(host.mapView, map, 10_000)
                    val tRendered = android.os.SystemClock.elapsedRealtime()
                    android.util.Log.i(
                        "MapScreen",
                        "Arbres rendus à l'écran (process+${tRendered - tProcess}ms, total cold start)",
                    )
                    // Plancher : pleine durée uniquement en cold-start
                    // fresh ; init sur cache enrichi → flip direct.
                    if (cached == null) awaitSplashFloor(tStart, COLD_SPLASH_MIN_MS)
                    host.pinsRendered = true
                } catch (e: Throwable) {
                    android.util.Log.e("MapScreen", "Échec chargement arbres", e)
                } finally {
                    // Ne jamais rester coincé sous le splash si une étape a
                    // échoué (OOM possible au parse du GeoJSON). Idempotent
                    // si le chemin nominal a déjà flippé.
                    host.pinsRendered = true
                }
            }
        }
}

/**
 * Observers de découverte du mode normal, lancés UNE FOIS par le pipeline
 * d'init dans `host.scope` : ils survivent au démontage de `MapScreen` et
 * tiennent la carte à jour pendant l'absence. Aucune référence à du state
 * per-mount ici — le mount qui a lancé l'init peut être mort quand ils tirent.
 *
 * 1) **Coloration pins** : swap d'expression paint à chaque changement des
 *    captures (coût ∝ nb d'espèces capturées, pas au nb d'arbres) — sub-frame.
 * 2) **Pousseur de source** : décide ce que la source persistante doit
 *    contenir — subset du filtre rapide (`host.quickFilter`, boutons de la
 *    sheet) ou corpus complet enrichi — et le re-pousse quand les captures
 *    (debounce 1 s) ou le filtre (snapshotFlow, immédiat) changent.
 *    - Filtre actif : `filterGeoJsonBySpecies` sur le **rawJson** (contrat
 *      « sk dernière clé » — l'enrichi ne matche plus, il se termine par
 *      `discovered_remarquable`) puis enrich du subset (< 1 Mo, négligeable).
 *      Ne touche pas au cache full `app.enrichedGeoJson`.
 *    - Filtre null : pattern 2-vagues — au défiltrage, re-push immédiat du
 *      meilleur corpus dispo (enrichi même stale, sinon raw : les pins
 *      reviennent sans attendre, les clusters rattrapent), puis enrich full
 *      si la key a changé. C'est aussi lui qui fait le 1er enrichment du
 *      cold-start fresh (217 k features = trop lourd pour bloquer le 1er
 *      paint des pins). `app.enrichedGeoJson` / `app.lastEnrichmentKey`
 *      mémoïsent cross-holder (survivent à une recréation d'Activity).
 *    `lastPushed` (sks du filtre + sets captures) absorbe les ré-émissions
 *    Room à valeur identique ; `collectLatest` permet à un tap filtre
 *    d'annuler un enrich full en cours (5-15 s) — le défiltrage suivant
 *    ré-émettra et relancera l'enrich.
 *
 * Le mode filtré (MAP_FILTERED) garde ses effets inline côté composable (sa
 * MapView et son style meurent avec l'écran).
 */
@OptIn(kotlinx.coroutines.FlowPreview::class)
private fun launchDiscoveryObservers(
    host: MapHost,
    app: ArbresApp,
    captureRepo: CaptureRepository,
    speciesIndex: SpeciesIndex,
    style: Style,
) {
    observeDiscoveryColor(host, captureRepo, speciesIndex, style)
    host.scope.launch {
        // Dernier contenu effectivement poussé : (sks du filtre ou null,
        // captures espèces, captures remarquables). Absorbe les ré-émissions
        // Room à valeur identique.
        var lastPushed: Triple<Set<Int>?, Set<Int>, Set<Long>>? = null
        combine(
            combine(
                captureRepo.capturedSpeciesIndices(),
                captureRepo.capturedRemarquableIds(),
            ) { species, remarquables -> species to remarquables }
                .debounce(1000),
            snapshotFlow { host.quickFilter },
        ) { (species, remarquables), filter -> Triple(species, remarquables, filter) }
            .collectLatest { (species, remarquables, filter) ->
                try {
                    val pushKey = Triple(filter?.sks, species, remarquables)
                    if (pushKey == lastPushed) return@collectLatest
                    val tStart = android.os.SystemClock.elapsedRealtime()
                    val rawJson = app.arbresGeoJsonAsync.await()
                    // Ajoute les sp. genre-débloqués au set passé à l'enrichment,
                    // pour que les clusters propagent l'état de découverte sur
                    // les (G, sp.) — symétrique de `applyDiscoveryColor`.
                    val effectiveSpecies = speciesIndex.effectivelyCapturedSpecies(species)
                    if (filter != null) {
                        val subset = withContext(Dispatchers.Default) {
                            enrichGeoJsonWithDiscovery(
                                filterGeoJsonBySpecies(rawJson, filter.sks, remarquables),
                                effectiveSpecies,
                                remarquables,
                            )
                        }
                        pushArbresGeoJsonAndAwait(host.mapView, style, subset)
                        lastPushed = pushKey
                        host.appliedQuickFilter = filter
                        android.util.Log.i(
                            "MapScreen",
                            "Filtre rapide poussé sks=${filter.sks} " +
                                "(${android.os.SystemClock.elapsedRealtime() - tStart}ms, ${subset.length / 1024}ko)",
                        )
                        return@collectLatest
                    }
                    val key = species to remarquables
                    val cached = app.enrichedGeoJson.value
                        ?.takeIf { key == app.lastEnrichmentKey }
                    when {
                        // 1er passage avec cache à jour (recréation d'Activity) :
                        // le pipeline d'init a déjà poussé ce cache — ne pas
                        // re-payer le parse 33 Mo.
                        cached != null && lastPushed == null -> lastPushed = pushKey
                        // Défiltrage sans nouvelle capture depuis le dernier
                        // enrich : retour direct au corpus complet.
                        cached != null -> {
                            pushArbresGeoJsonAndAwait(host.mapView, style, cached)
                            lastPushed = pushKey
                            host.appliedQuickFilter = null
                            android.util.Log.i("MapScreen", "Défiltrage : corpus enrichi (cache) re-poussé")
                        }
                        else -> {
                            // Vague 1, défiltrage seulement : re-push immédiat du
                            // meilleur corpus dispo (enrichi stale sinon raw) pour
                            // que les pins reviennent sans attendre l'enrich full.
                            if (lastPushed?.first != null) {
                                pushArbresGeoJsonAndAwait(
                                    host.mapView, style, app.enrichedGeoJson.value ?: rawJson,
                                )
                                host.appliedQuickFilter = null
                                android.util.Log.i("MapScreen", "Défiltrage : corpus provisoire re-poussé (vague 1)")
                            }
                            val enriched = withContext(Dispatchers.Default) {
                                enrichGeoJsonWithDiscovery(rawJson, effectiveSpecies, remarquables)
                            }
                            val tEnrich = android.os.SystemClock.elapsedRealtime()
                            android.util.Log.i(
                                "MapScreen",
                                "GeoJSON enrichi mid-session (${tEnrich - tStart}ms bg, ${enriched.length / 1_000_000}Mo)",
                            )
                            app.enrichedGeoJson.value = enriched
                            app.lastEnrichmentKey = key
                            setArbresGeoJson(style, enriched)
                            lastPushed = pushKey
                            host.appliedQuickFilter = null
                            android.util.Log.i(
                                "MapScreen",
                                "Enrichi poussé mid-session (+${android.os.SystemClock.elapsedRealtime() - tEnrich}ms UI)",
                            )
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    // OOM possible à l'enrichissement des 33 Mo. L'observer doit
                    // survivre (il porte aussi le filtre rapide) : la prochaine
                    // capture ou le prochain filtre retentera. On réaligne le
                    // filtre désiré sur ce que la source contient vraiment,
                    // sinon le banner resterait bloqué sur son spinner.
                    android.util.Log.e("MapScreen", "Mise à jour des arbres en échec", e)
                    val applied = host.appliedQuickFilter
                    lastPushed = lastPushed?.copy(first = applied?.sks)
                    if (host.quickFilter == filter) host.quickFilter = applied
                }
            }
    }
}

/** Recolore les pins à chaque capture ou suppression (1er des deux observers). */
private fun observeDiscoveryColor(
    host: MapHost,
    captureRepo: CaptureRepository,
    speciesIndex: SpeciesIndex,
    style: Style,
) {
    host.scope.launch {
        combine(
            captureRepo.capturedSpeciesIndices(),
            captureRepo.capturedRemarquableIds(),
        ) { species, remarquables -> species to remarquables }
            .collect { (species, remarquables) ->
                // Capturer une espèce identifiée d'un genre déverrouille les
                // pins (G, sp.) du même genre (verts). Cohérent avec
                // l'auto-débloquage genre-based appliqué côté Arboretum.
                try {
                    applyDiscoveryColor(
                        style,
                        speciesIndex.effectivelyCapturedSpecies(species),
                        remarquables,
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    // L'observer doit survivre : la prochaine capture recolore.
                    android.util.Log.e("MapScreen", "Coloration des pins en échec", e)
                }
            }
    }
}
