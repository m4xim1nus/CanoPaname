package app.arbre.ui.map

import android.location.Location
import android.view.ViewGroup
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.arbre.ArbresApp
import app.arbre.data.rememberArbreRepository
import app.arbre.data.rememberArrSpeciesIndex
import app.arbre.data.rememberCaptureRepository
import app.arbre.data.rememberGenreInfoRepository
import app.arbre.data.rememberHuntSession
import app.arbre.data.rememberOnboardingStore
import app.arbre.data.rememberRemarquableInfoRepository
import app.arbre.data.rememberSpeciesIndex
import app.arbre.hunt.VoiceStatus
import app.arbre.ui.common.rememberEtatVariantes
import app.arbre.ui.theme.arbresMotion
import app.arbre.util.LocationProvider
import app.arbre.util.isRecentFix
import kotlinx.coroutines.launch
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.style.expressions.Expression.get

// ARCHITECTURE DU FICHIER — deux modes, deux cycles de vie :
//
// - Mode NORMAL (`filterSpecies` vide) : la MapView est PERSISTANTE, portée par
//   le `MapHost` Activity-scopé (cf. doc de tête de MapHost.kt). Le pipeline
//   de contenu (caméra → style et layers → push des 220 000 arbres →
//   `awaitArbresRendered`, cf. `startMapContent` dans MapContent.kt) ne tourne
//   qu'UNE FOIS par vie d'Activity, dans `host.scope`, et survit aux
//   navigations ; les observers (couleur des pins, corpus, filtre rapide)
//   y tournent aussi en continu. `MapScreen` ne gère per-mount que : l'attache
//   de la view (`AndroidView` + vol de parent), l'arrêt et la reprise du rendu
//   (`screenAttached`/`screenDetached`), GPS + bridge MapLibre + pin user,
//   les listeners d'interaction, et les effets caméra (pulse, fly-to arr,
//   recadrage auto one-shot gated par `host.autoRecenterDone`).
//   Splash : `host.pinsRendered` — remount avec carte rendue = zéro voile.
//
// - Mode FILTRÉ (fiche espèce/genre → « voir sur la carte ») : MapView JETABLE
//   locale (FilteredMap.kt), qui ne contient que le subset ; cycle GL relayé
//   par le mount, tout meurt au dispose.
//
// Géoloc (LocationManager natif, bridge LocationEngine MapLibre, caméra de
// bootstrap non-bloquante) : voir `LocationPin` (MapLocation.kt) et
// `computeInitialCamera` (MapCamera.kt).

@Composable
fun MapScreen(
    actions: MapActions,
    onBack: (() -> Unit)? = null,
    /**
     * Set de sks à filtrer. `emptySet()` = mode normal (toute la carte).
     * Singleton = filtre fiche-espèce classique. Plusieurs sks = filtre genre
     * depuis la fiche genre : `{sk_sp.} ∪ {sks_du_genre_capturés}`.
     */
    filterSpecies: Set<Int> = emptySet(),
    /**
     * Holder Activity-scopé de la MapView persistante — requis en mode normal
     * (fourni par `ArbresNavHost`), ignoré/absent en mode filtré qui garde sa
     * MapView jetable locale. Cf. doc de tête de [MapHost].
     */
    mapHost: MapHost? = null,
) {
    val ctx = LocalContext.current
    val repo = rememberArbreRepository()
    val captureRepo = rememberCaptureRepository()
    val speciesIndex = rememberSpeciesIndex()
    val genreInfoRepo = rememberGenreInfoRepository()
    val arrSpeciesIndex = rememberArrSpeciesIndex()
    val remarquableInfoRepo = rememberRemarquableInfoRepository()
    val onboardingStore = rememberOnboardingStore()
    val viewModel: MapViewModel = viewModel(
        factory = viewModelFactory {
            initializer { MapViewModel(repo, createSavedStateHandle()) }
        }
    )

    val isFiltered = filterSpecies.isNotEmpty()
    val filteredEntry = representativeEntry(filterSpecies, speciesIndex)

    val capturedSpecies by captureRepo.capturedSpeciesIndices()
        .collectAsState(initial = emptySet())
    val capturedRemarquables by captureRepo.capturedRemarquableIds()
        .collectAsState(initial = emptySet())

    // Lu ici et pas dans la sheet : il est prêt quand elle s'ouvre.
    val variantes = rememberEtatVariantes()

    // Mode chasse. `huntRequested` est `remember`-é ici (pas dans le VM) pour
    // que le mode se ferme tout seul quand on quitte l'écran — sauf chasse
    // audio en cours : `huntActive` est dérivé de l'état du HuntAudioService,
    // le panneau revient donc tout seul tant que le service vit (et le tap
    // sur la notification ramène sur une carte panneau ouvert).
    // La liste des remarquables est chargée paresseusement au 1er passage en
    // mode chasse et mémorisée dans le VM (évite un re-query aux remounts).
    val huntSession = rememberHuntSession()
    var huntRequested by remember { mutableStateOf(false) }
    val huntAudioActive by huntSession.active.collectAsState()
    val huntActive = huntRequested || huntAudioActive
    val huntVoiceStatus by huntSession.voiceStatus.collectAsState()
    val huntVoiceDegraded = huntVoiceStatus == VoiceStatus.NoEngine || huntVoiceStatus == VoiceStatus.NoFrench
    var remarquablesList by remember { mutableStateOf(viewModel.remarquablesCache) }
    LaunchedEffect(huntActive) {
        if (huntActive && remarquablesList == null) {
            val loaded = repo.arbresRemarquables()
            viewModel.remarquablesCache = loaded
            remarquablesList = loaded
        }
    }
    val density = LocalDensity.current
    var huntPanelHeightPx by remember { mutableIntStateOf(0) }
    val bottomShiftForHunt by animateDpAsState(
        targetValue = if (huntActive && huntPanelHeightPx > 0)
            with(density) { huntPanelHeightPx.toDp() } + 8.dp
        else 0.dp,
        label = "huntBottomShift",
    )

    // Mode normal : MapView persistante portée par le MapHost Activity-scopé.
    // Mode filtré : MapView jetable locale, détruite au dispose.
    val host = if (isFiltered) null else requireNotNull(mapHost) {
        "MapScreen en mode normal requiert un MapHost (cf. ArbresNavHost)"
    }
    val filteredMap = if (host == null) remember { FilteredMap(ctx) } else null
    val slot: MapSlot = host ?: filteredMap!!
    val mapView = slot.mapView
    val camera = remember { MapCameraState() }
    val pin = remember { LocationPin(ctx) }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    // Mode normal seulement : en mode filtré `host` est null, et pendant un
    // crossfade MAP ↔ MAP_FILTERED deux instances coexistent — une seule
    // doit porter le hint.
    host?.let { HuntVoiceHint(it, huntSession, snackbar) }

    // Une fois le splash levé (il couvrirait la snackbar), et une seule fois.
    val announceBaseMapMissing = slot.pinsRendered && slot.baseMapMissing
    LaunchedEffect(announceBaseMapMissing) {
        if (announceBaseMapMissing) {
            snackbar.showSnackbar(
                "Fond de carte indisponible. Il reviendra avec le réseau.",
                duration = SnackbarDuration.Long,
            )
            slot.baseMapMissing = false
        }
    }

    // Mode normal seulement, même argument que le hint voix ci-dessus.
    if (host != null) UnexpectedHuntStopEffect(huntSession, snackbar) { huntRequested = true }

    fun recenterOn(loc: Location) {
        val map = slot.map ?: return
        map.flyToUser(loc)
        map.style?.let { pin.enable(map, it) }
    }

    // FAB « Me localiser » : fix frais en main → recentrage direct ; sinon
    // bascule en attente du 1er fix frais (pulse FAB + snackbar + recentrage,
    // cf. LaunchedEffect `awaitingFirstFix`). Pas de fallback last-known :
    // recentrer sur la position d'hier est pire qu'attendre ~1 s un fix réel.
    fun centerOnUser() {
        val loc = LocationProvider.currentLocation.value?.takeIf { it.isRecentFix() }
        if (loc != null) recenterOn(loc) else camera.awaitingFirstFix = true
    }

    // Owner GPS du mount courant : les launchers de permission sont partagés
    // par les deux modes carte — acquérir l'owner de l'autre mode fuiterait
    // une part jamais relâchée (le GPS ne couperait plus jamais).
    val locationOwner = if (isFiltered) LOCATION_OWNER_MAP_FILTERED else LOCATION_OWNER_MAP

    // Permission lue à chaque retour au premier plan : dialog système fermé, ou
    // position précise accordée depuis les Réglages (qui ne relance pas l'app).
    var hasPreciseLocation by remember { mutableStateOf(LocationProvider.hasFineLocationPermission(ctx)) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        val granted = LocationProvider.hasFineLocationPermission(ctx)
        if (granted && !hasPreciseLocation) {
            LocationProvider.acquire(ctx, locationOwner)
            // Carte principale : son DisposableEffect s'en charge. La carte
            // filtrée n'a que cet appel (style posé = layers posées).
            filteredMap?.style?.let { style -> filteredMap.map?.let { pin.enable(it, style) } }
        }
        hasPreciseLocation = granted
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        if (LocationProvider.hasFineLocationPermission(ctx)) {
            // No-op sur le set d'owners (déjà pris au mount), mais re-tente le
            // start() qui avait échoué faute de permission.
            LocationProvider.acquire(ctx, locationOwner)
            // Bascule le FAB en mode pulse jusqu'au 1er fix frais, qui
            // recentrera la carte (cf. LaunchedEffect ci-dessous). Pas depuis
            // la sheet d'un arbre : la carte quitterait l'arbre consulté.
            if (viewModel.openedArbre == null) camera.awaitingFirstFix = true
        } else {
            // Demande partie de la sheet d'un arbre : elle masquerait le message.
            viewModel.closeDetail()
            scope.launch { showLocationRefused(ctx, snackbar) }
        }
    }

    val toggleHuntAudio = rememberHuntAudioToggle(host, snackbar, locationOwner)

    AwaitFirstFixEffect(camera, snackbar, ::recenterOn)
    if (host != null) {
        PulseJumpEffect(host, repo)
        AutoRecenterEffect(host, camera, pin, onboardingStore)
    }
    ArrFlyToEffect(viewModel, slot.map)

    val onMapClick: (MapLibreMap, LatLng) -> Boolean = { map, latLng ->
        handleMapClick(map, latLng, camera, viewModel).also { touche -> if (touche) host?.oublierRecadrage() }
    }
    if (host != null) {
        PersistentMapEffect(host, pin, camera, hasPreciseLocation, onMapClick)
    } else if (filteredMap != null) {
        FilteredMapEffect(filteredMap, filterSpecies, pin, camera, onMapClick)
    }

    var tailleCarte by remember { mutableStateOf(IntSize.Zero) }
    var basDesBoutons by remember { mutableIntStateOf(0) }
    Box(modifier = Modifier.fillMaxSize()) {
        // Garde défensive : un View ne peut avoir qu'un parent — si la view
        // persistante est encore accrochée ailleurs (l'entrée MAP est unique
        // depuis le launchSingleTop des sauts pulse, mais un teardown tardif
        // reste possible), l'entrante la vole.
        AndroidView(
            factory = { mapView.also { v -> (v.parent as? ViewGroup)?.removeView(v) } },
            modifier = Modifier.onSizeChanged { tailleCarte = it },
        )
        CaptureCelebrationOverlay(
            captureRepo = captureRepo,
            mapRef = slot.map,
            speciesIndex = speciesIndex,
        )
        if (filteredEntry != null && onBack != null) {
            FilteredMapBanner(filteredEntry, filterSpecies, onBack, onBas = { basDesBoutons = it })
        } else {
            if (host != null) {
                SearchOrQuickFilter(
                    host = host,
                    variantes = variantes,
                    onSearch = {
                        viewModel.openSearch(
                            speciesIndex = speciesIndex,
                            genreInfo = genreInfoRepo,
                            arrIndex = arrSpeciesIndex,
                            captureRepo = captureRepo,
                        )
                    },
                    onBas = { basDesBoutons = it },
                )
            }
            NavigationFabs(actions, bottomShift = bottomShiftForHunt)
            if (!huntActive) {
                HuntFab(onClick = { huntRequested = true })
                if (host != null) VariantesFab(host, variantes)
            }
        }
        LocateFab(
            awaitingFix = camera.awaitingFirstFix,
            onClick = {
                if (LocationProvider.hasFineLocationPermission(ctx)) {
                    centerOnUser()
                } else {
                    permissionLauncher.launch(LocationProvider.LOCATION_PERMISSIONS)
                }
            },
        )

        if (huntActive && !isFiltered) {
            HuntPanel(
                remarquables = remarquablesList,
                capturedIds = capturedRemarquables,
                resolveName = { arbre ->
                    speciesIndex.indexOf(arbre)?.let { speciesIndex.get(it)?.displayNomCommun }
                        ?: arbre.nomAffichage
                },
                resolveQualification = { remarquableInfoRepo.get(it.id)?.qualification },
                audio = HuntAudioState(
                    active = huntAudioActive,
                    pending = host?.huntAudioPending == true,
                    voiceDegraded = huntVoiceDegraded,
                ),
                onToggleAudio = toggleHuntAudio,
                // ✕ = « je sors du mode » : panneau fermé ET service audio
                // arrêté (un FGS GPS sans chasse visible serait illisible).
                // La navigation, elle, n'arrête jamais le service.
                onClose = {
                    huntRequested = false
                    host?.stopHuntAudio()
                },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .onSizeChanged { huntPanelHeightPx = it.height },
            )
        }

        SnackbarHost(
            hostState = snackbar,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                // La hauteur du HuntPanel comprend déjà la barre de navigation.
                .then(
                    if (huntActive) Modifier
                    else Modifier.windowInsetsPadding(WindowInsets.navigationBars),
                )
                .padding(bottom = bottomShiftForHunt),
        )

        // Splash : reste au-dessus de la carte tant que les layers d'arbres
        // ne sont pas posées. Couleurs/icône alignées avec le splash natif
        // (themes.xml) pour transition sans flicker.
        AnimatedVisibility(
            visible = !slot.pinsRendered,
            enter = androidx.compose.animation.EnterTransition.None,
            exit = fadeOut(animationSpec = tween(durationMillis = MaterialTheme.arbresMotion.short)),
            modifier = Modifier.fillMaxSize(),
        ) {
            if (filteredEntry != null) {
                FilterSplash(speciesLabel = splashLabel(filteredEntry, genreInfoRepo))
            } else {
                ColdStartSplash()
            }
        }

        if (host != null) {
            VariantesPresentation(
                app = ctx.applicationContext as ArbresApp,
                libre = host.pinsRendered && host.captureTransitionSk == null && !huntActive &&
                    viewModel.openedArbre == null && viewModel.searchData == null,
            )
        }

        val capturer = rememberCaptureController(
            viewModel = viewModel,
            captureRepo = captureRepo,
            speciesIndex = speciesIndex,
            snackbar = snackbar,
            callbacks = CaptureCallbacks(
                onFirstSpeciesCapture = { sk ->
                    viewModel.closeDetail()
                    actions.onFirstSpeciesCapture(sk)
                },
                onCelebrationTransitionStart = { sk ->
                    // Jamais de voile en mode filtré (host == null) : pas de nav
                    // vers la fiche espèce depuis MAP_FILTERED, on resterait
                    // coincé sous le voile jusqu'au timeout.
                    if (host != null) {
                        // `closeDetail()` (sortie de composition) détruit la
                        // fenêtre de la ModalBottomSheet instantanément, dans la
                        // même frame que la levée du voile. Surtout pas
                        // `sheetState.hide()` : la fenêtre dialog de la sheet vit
                        // au-dessus de TOUT le contenu de l'Activity, voile compris.
                        viewModel.closeDetail()
                        host.captureTransitionSk = sk
                    }
                },
                onCelebrationTransitionAbort = { host?.captureTransitionSk = null },
            ),
        )

        var tailleFiche by remember(viewModel.openedArbre?.id) { mutableStateOf(IntSize.Zero) }
        ArbreOuvertEffect(
            slot = slot,
            arbre = viewModel.openedArbre,
            tailleFiche = tailleFiche,
            tailleCarte = tailleCarte,
            basDesBoutons = basDesBoutons,
            autourDIcone = host?.appliedQuickFilter is FiltreVariantes,
        )
        viewModel.openedArbre?.let { arbre ->
            ArbreSheet(
                arbre = arbre,
                captured = Captured(capturedSpecies, capturedRemarquables),
                hasPreciseLocation = hasPreciseLocation,
                variantes = variantes,
                hauteurMax = with(density) { hauteurMaxFiche(tailleCarte.height.toDp(), basDesBoutons.toDp()) },
                actions = ArbreSheetActions(
                    onCapturer = capturer,
                    onRequestLocation = { permissionLauncher.launch(LocationProvider.LOCATION_PERMISSIONS) },
                    onSpeciesClick = actions.onSpeciesClick,
                    onRemarquableDetail = actions.onRemarquableDetail,
                    onDeleteCapture = { capture, file ->
                        scope.launch { captureRepo.deleteCapture(capture, file) }
                    },
                    onQuickFilter = host?.let { h -> { filter -> h.quickFilter = filter } },
                    onTaille = { tailleFiche = it },
                ),
                onDismiss = { viewModel.closeDetail() },
            )
        }

        viewModel.searchData?.let { data ->
            UniversalSearchSheet(
                data = data,
                onSpeciesTap = { sk ->
                    viewModel.closeSearch()
                    actions.onSpeciesClick(sk)
                },
                onGenreTap = { g ->
                    viewModel.closeSearch()
                    actions.onGenreClick(g)
                },
                onArrTap = { item -> viewModel.flyToArr(item.lon, item.lat) },
                onDismiss = { viewModel.closeSearch() },
            )
        }
    }
}
