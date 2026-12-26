package app.arbre.ui.map

import android.content.ComponentCallbacks
import android.content.Context
import android.content.res.Configuration
import android.view.ViewGroup
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import app.arbre.data.huntSession
import app.arbre.hunt.HuntSession
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style

private const val HUNT_PENDING_TIMEOUT_MS = 5_000L

/**
 * Filtre rapide posé depuis la sheet d'un arbre (« Toute l'espèce » / « Tout
 * le genre ») : la source persistante ne contient plus que le subset `sks`.
 * `label` est figé au moment du tap (nv espèce ou nom du genre) — il alimente
 * le `QuickFilterBanner`. Appliqué/retiré par le runner filter-aware de
 * `launchDiscoveryObservers` (cf. MapScreen.kt).
 */
data class QuickFilter(val sks: Set<Int>, val label: String)

/**
 * Holder **Activity-scopé** de la MapView principale (mode normal de `MapScreen`).
 *
 * Avant lui, la MapView était `remember`-ée dans `MapScreen` : chaque navigation
 * (Profil, Arboretum, fiche…) la détruisait, et le retour re-payait ré-init GL +
 * `setStyle` + re-push des 217 k features + re-clustering — splash perceptible à
 * chaque retour carte. Le holder garde l'instance (style et source comprises)
 * pendant toute la vie de l'Activity : `MapScreen` ne fait plus qu'attacher /
 * détacher la view et poser ses listeners d'interaction per-mount.
 *
 * Contrats :
 * - Créé par `remember {}` dans `ArbresNavHost` (contexte Activity), passé en
 *   paramètre aux entrées `Routes.MAP`. **Pas dans `ArbresApp`** : un View
 *   construit sur un contexte Activity et tenu par l'Application leakerait
 *   l'Activity. À la recréation d'Activity (rotation), le holder meurt
 *   proprement avec elle (= comportement pré-holder).
 * - Le cycle GL (`onStart`/`onResume`/…/`onDestroy`) est relayé depuis le
 *   lifecycle de l'**Activity** via [attachLifecycle], plus depuis le mount du
 *   composable. La view est créée lazy : si elle naît après `ON_START`/
 *   `ON_RESUME` (cas nominal), le getter rattrape les événements manqués.
 * - `MAP_FILTERED` n'utilise pas le holder : sa MapView jetable locale est
 *   volontairement conservée (partager l'instance forcerait un re-push des
 *   33 Mo au retour sur la carte principale).
 * - Le pipeline d'init contenu (style + GeoJSON) reste écrit dans `MapScreen`
 *   mais tourne dans [scope] et pose ses résultats ici ([map], [style],
 *   [pinsRendered]) : il survit à une nav pendant le chargement, et les
 *   remounts s'y raccordent au lieu de relancer.
 */
class MapHost(private val context: Context) : MapSlot {

    init {
        android.util.Log.i("MapHost", "créé @${System.identityHashCode(this)}")
    }

    /**
     * Scope des travaux liés au contenu de la carte (init one-shot ; observers
     * de découverte à l'étape B). Annulé à la destruction du holder. Le handler
     * est le dernier filet : une coloration en échec laisse une carte pas à
     * jour, elle ne doit pas fermer l'app.
     */
    val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.Main.immediate +
            CoroutineExceptionHandler { _, e -> android.util.Log.e("MapHost", "travail de carte en échec", e) },
    )

    /** Posée par le callback `getMapAsync` du pipeline d'init de `MapScreen`. */
    override var map: MapLibreMap? by mutableStateOf(null)

    /** Posé une fois `addArbresLayers` passé — déclenche les observers per-mount. */
    override var style: Style? by mutableStateOf(null)

    /**
     * Vrai une fois `awaitArbresRendered` franchi la 1re fois. Les remounts de
     * `MapScreen` initialisent leur splash dessus : carte prête = zéro voile,
     * les clusters éventuellement stale rattrapent silencieusement.
     */
    override var pinsRendered: Boolean by mutableStateOf(false)

    /** Carte sur fond uni (cf. [loadStyleOrFallback]) et utilisateur pas encore prévenu. */
    override var baseMapMissing: Boolean by mutableStateOf(false)

    /** Faux tant que la view est en pause : ses callbacks natifs sont gelés. */
    val isRendering: Boolean get() = viewResumed

    /**
     * Garde du pipeline d'init contenu : un seul run par vie du holder. Flag
     * explicite plutôt que `style != null` — entre `getMapAsync` et le callback
     * de `setStyle`, un remount relancerait tout le pipeline.
     */
    var contentInitStarted: Boolean = false

    /**
     * Intent one-shot « voir cet arbre » (fly-to + pulse), posé par les
     * callbacks de nav d'`ArbresNavHost` (fiche-remarquable, fiche-espèce,
     * fiche-genre) juste avant le `navigate(Routes.map())` en
     * `launchSingleTop`. Consommé (remis à `null`) par l'effet pulse de
     * `MapScreen` une fois le fly-to lancé — un retour ultérieur sur la
     * carte ne rejoue donc jamais le saut. Perdu en process death pendant
     * la nav : acceptable, pur confort UX.
     */
    var pendingPulseArbreId: Long? by mutableStateOf(null)

    /**
     * Voile de transition « 1re capture d'espèce » : sk de l'espèce débloquée,
     * `null` = pas de voile. Posé SYNCHRONIQUEMENT par le callback TakePicture
     * de `CaptureLauncher` (dispatché avant la 1re frame de retour de l'app
     * caméra — la carte n'est jamais rendue), rendu par `ArbresNavHost`
     * AU-DESSUS du NavHost (dans `MapScreen` il fade-rait avec lui pendant la
     * transition de nav). Consommé (remis à `null`) quand l'entrée SPECIES
     * atteint RESUMED — fin de la transition d'entrée —, par le timeout filet
     * d'`ArbresNavHost`, ou par les branches d'échec du pipeline de capture.
     * Perdu en recréation d'Activity : le pipeline retour le repose depuis
     * `PendingCapture.willCelebrate` (SavedStateHandle).
     */
    var captureTransitionSk: Int? by mutableStateOf(null)

    /**
     * Filtre rapide actif (boutons sheet « Toute l'espèce » / « Tout le
     * genre »), `null` = carte entière. Survit aux navigations — cohérent
     * avec la source qui garde de toute façon le subset poussé — et meurt
     * avec l'Activity. Observé en `snapshotFlow` par le runner de
     * `launchDiscoveryObservers`.
     */
    var quickFilter: QuickFilter? by mutableStateOf(null)

    /**
     * Filtre **réellement contenu** dans la source (`null` = corpus complet).
     * Posé par le runner après la bascule effective de la source — via
     * `pushArbresGeoJsonAndAwait`, car `setGeoJson` rend la main 1-3 s avant
     * que le contenu soit visible. Le couple désiré/appliqué pilote le spinner
     * du `QuickFilterBanner` : filtrage ou défiltrage en cours tant que
     * [quickFilter]`.sks` ≠ `appliedQuickFilter.sks` — et au défiltrage, c'est
     * lui qui garde le banner (et son label) affiché jusqu'au retour du corpus.
     */
    var appliedQuickFilter: QuickFilter? by mutableStateOf(null)

    /**
     * Le recadrage GPS auto au 1er fix ne tire qu'une fois par vie d'Activity
     * (remplace l'ancien `freshMount`) — jamais au remount : la caméra de
     * l'utilisateur est sacrée.
     */
    var autoRecenterDone: Boolean = false

    /**
     * Hint « installer un moteur vocal » déjà affiché pour la session de
     * chasse audio en cours — sans ce flag Activity-scopé, chaque remount de
     * `MapScreen` (aller-retour Arboretum/Profil pendant la chasse) rejouerait
     * la snackbar. Réarmé quand la fin de chasse (`voiceStatus` → `null`) est
     * observée depuis la carte ; une chasse arrêtée via la notification
     * pendant qu'on est sur un autre écran laisse le flag consommé pour la
     * vie de l'Activity — assumé, le hint a déjà été vu une fois. Consommé
     * AVANT l'affichage : une nav pendant les 10 s brûle le hint plutôt que
     * de le rejouer.
     */
    var voiceHintConsumed: Boolean = false

    private val huntSession = context.huntSession()

    /**
     * Fenêtre cosmétique [tap casque → service actif] : pilote le pulse du
     * toggle, jamais l'état vrai (writer unique = service, pas d'optimisme).
     * Retombe seule après 5 s si le service ne démarre pas.
     */
    var huntAudioPending: Boolean by mutableStateOf(false)
        private set
    private var huntPendingTimeout: Job? = null

    /**
     * Arrêt demandé alors que le service n'est pas encore actif : un
     * `stopService` immédiat crasherait (obligation `startForeground`
     * pendante). Consommé ici, dans [scope], à l'activation réelle — quitter la
     * carte entre-temps ne perd pas l'arrêt. Désarmé à chaque nouveau start.
     */
    private var huntStopWhenActive = false

    // Après les propriétés ci-dessus : le collect démarre pendant le constructeur.
    init {
        scope.launch {
            huntSession.active.filter { it }.collect {
                huntPendingTimeout?.cancel()
                huntAudioPending = false
                if (huntStopWhenActive) {
                    huntStopWhenActive = false
                    huntSession.stop(context)
                }
            }
        }
    }

    /** Démarre la chasse audio. Mêmes prérequis de permissions que [HuntSession.start]. */
    fun startHuntAudio() {
        huntStopWhenActive = false
        huntAudioPending = true
        huntPendingTimeout?.cancel()
        huntPendingTimeout = scope.launch {
            delay(HUNT_PENDING_TIMEOUT_MS)
            huntAudioPending = false
        }
        huntSession.start(context)
    }

    /** Arrête la chasse audio, ou l'arrêtera dès qu'elle sera active si elle démarre encore. */
    fun stopHuntAudio() {
        if (huntSession.active.value) huntSession.stop(context) else huntStopWhenActive = true
    }

    private var mapViewLazy: MapView? = null
    private var lifecycle: Lifecycle? = null
    private var viewStarted = false
    private var viewResumed = false
    private var destroyed = false
    private var activityStarted = false
    private var activityResumed = false

    /**
     * Nombre d'entrées MAP actuellement montées qui affichent la view.
     * L'entrée MAP est unique depuis le `launchSingleTop` des sauts pulse,
     * mais on garde un compteur (et pas un booléen) par défense : un dispose
     * tardif d'une entrée sortante ne doit pas écraser le mount de
     * l'entrante. Incrémenté/décrémenté par `MapScreen`.
     */
    private var attachedScreens = 0

    /**
     * Gel de la carte pendant l'absence : la view n'est `onResume` que si
     * l'Activity est resumed ET qu'un `MapScreen` l'affiche. Détachée, elle
     * reste en pause — sinon le render loop MapLibre et le `ValueAnimator`
     * infini du pulse GPS continuent d'invalider en boucle et saccadent les
     * écrans affichés au-dessus. Effet de bord assumé : le render thread en
     * pause gèle aussi le callback de `setStyle` — un pipeline d'init encore
     * en cours au moment du detach (nav pendant le cold start, onboarding)
     * reprend simplement au resume suivant, sous le splash.
     */
    fun screenAttached() {
        attachedScreens++
        syncViewState()
    }

    fun screenDetached() {
        attachedScreens--
        syncViewState()
    }

    private fun syncViewState() {
        val view = mapViewLazy ?: return
        if (destroyed) return
        if (activityStarted && !viewStarted) {
            view.onStart()
            viewStarted = true
        }
        val wantResumed = activityResumed && attachedScreens > 0
        if (wantResumed && !viewResumed) {
            view.onResume()
            viewResumed = true
        } else if (!wantResumed && viewResumed) {
            view.onPause()
            viewResumed = false
        }
        if (!activityStarted && viewStarted) {
            view.onStop()
            viewStarted = false
        }
    }

    /** Relais `onLowMemory` — le Lifecycle Jetpack ne porte pas cet événement. */
    private val memoryCallbacks = object : ComponentCallbacks {
        override fun onConfigurationChanged(newConfig: Configuration) = Unit
        override fun onLowMemory() {
            mapViewLazy?.onLowMemory()
        }
    }

    private val lifecycleObserver = LifecycleEventObserver { _, event ->
        when (event) {
            Lifecycle.Event.ON_START -> {
                activityStarted = true
                syncViewState()
            }
            Lifecycle.Event.ON_RESUME -> {
                activityResumed = true
                syncViewState()
            }
            Lifecycle.Event.ON_PAUSE -> {
                activityResumed = false
                syncViewState()
            }
            Lifecycle.Event.ON_STOP -> {
                activityStarted = false
                syncViewState()
            }
            Lifecycle.Event.ON_DESTROY -> destroy()
            else -> Unit
        }
    }

    override val mapView: MapView
        get() {
            mapViewLazy?.let { return it }
            check(!destroyed) { "MapHost déjà détruit" }
            val view = MapView(context).apply {
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
            }
            mapViewLazy = view
            view.onCreate(null)
            // Rattrapage : la view naît en général alors que l'Activity est
            // déjà STARTED/RESUMED — l'observer n'a relayé que ce qui précédait
            // sa création. Le resume effectif attend `screenAttached()`.
            val state = lifecycle?.currentState
            activityStarted = state?.isAtLeast(Lifecycle.State.STARTED) == true
            activityResumed = state?.isAtLeast(Lifecycle.State.RESUMED) == true
            syncViewState()
            context.registerComponentCallbacks(memoryCallbacks)
            return view
        }

    fun attachLifecycle(lifecycle: Lifecycle) {
        this.lifecycle = lifecycle
        lifecycle.addObserver(lifecycleObserver)
    }

    /**
     * Détache l'observer et détruit le holder. Appelé au dispose de
     * `ArbresNavHost` ; `ON_DESTROY` peut aussi arriver en premier selon
     * l'ordre de teardown — [destroy] est idempotent.
     */
    fun release(lifecycle: Lifecycle) {
        lifecycle.removeObserver(lifecycleObserver)
        this.lifecycle = null
        destroy()
    }

    private fun destroy() {
        if (destroyed) return
        android.util.Log.i("MapHost", "destroy @${System.identityHashCode(this)}")
        destroyed = true
        scope.cancel()
        mapViewLazy?.let { view ->
            context.unregisterComponentCallbacks(memoryCallbacks)
            (view.parent as? ViewGroup)?.removeView(view)
            if (viewResumed) view.onPause()
            if (viewStarted) view.onStop()
            view.onDestroy()
        }
        mapViewLazy = null
        map = null
        style = null
    }
}
