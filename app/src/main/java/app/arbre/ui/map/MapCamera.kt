package app.arbre.ui.map

import android.content.Context
import android.content.res.Resources
import android.graphics.RectF
import android.location.Location
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewmodel.compose.viewModel
import app.arbre.data.ArbreRepository
import app.arbre.data.OnboardingStore
import app.arbre.ui.common.showSnackbarFor
import app.arbre.util.LocationProvider
import app.arbre.util.isRecentFix
import kotlin.math.hypot
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.geojson.Feature
import org.maplibre.geojson.Point

private val PARIS = LatLng(48.8566, 2.3522)
private const val PARIS_ZOOM = 13.0
internal const val PARIS_OVERVIEW_ZOOM = 11.5
private const val USER_ZOOM = 16.0

internal fun parisCamera(zoom: Double = PARIS_ZOOM): CameraPosition =
    CameraPosition.Builder().target(PARIS).zoom(zoom).build()

// Caméra de bootstrap, NON-BLOQUANTE : lecture pure du dernier fix connu de
// `LocationProvider.currentLocation` (déjà amorcé par `LocationProvider.start`
// avec un last-known si dispo), sinon Paris. Surtout PAS d'attente d'un
// `getCurrentLocation()` ici — son timeout système (~30 s en intérieur GPS
// froid) bloquerait l'appel de `map.setStyle(...)` qui le suit, donc tout le
// chargement de la carte. Le recadrage sur la position réelle est fait par le
// `LaunchedEffect` de recadrage auto dès qu'un fix arrive (cf. plus bas).
// Pas de demande de permission ici — c'est le rôle du FAB de localisation.
// Filtre `isRecentFix` : le seed de `start()` est déjà filtré, mais le
// singleton `LocationProvider` survit à la recréation d'Activity — une valeur
// d'une session précédente peut traîner dans le flow.
internal fun computeInitialCamera(ctx: Context): CameraPosition {
    if (!LocationProvider.hasFineLocationPermission(ctx)) return parisCamera()
    val loc = LocationProvider.currentLocation.value?.takeIf { it.isRecentFix() }
        ?: return parisCamera()
    return CameraPosition.Builder()
        .target(LatLng(loc.latitude, loc.longitude))
        .zoom(USER_ZOOM)
        .build()
}

/** État caméra d'un mount de `MapScreen`. */
@Stable
internal class MapCameraState {
    // Vrai dès que l'utilisateur a bougé/redirigé la caméra (geste de carte ou
    // tap sur un cluster) — coupe le recadrage GPS auto pour ne pas le contrarier.
    var userMoved by mutableStateOf(false)

    // Vrai pendant la fenêtre [grant permission GPS → 1er fix]. Pilote le pulse
    // du FAB GPS et la snackbar « Localisation en cours… ». Volontairement
    // non persisté : un process death pendant l'attente repart de zéro et le
    // user re-tap si besoin.
    var awaitingFirstFix by mutableStateOf(false)
}

internal fun MapLibreMap.flyToUser(loc: Location) {
    animateCamera(CameraUpdateFactory.newLatLngZoom(LatLng(loc.latitude, loc.longitude), USER_ZOOM))
}

/** Tolérance autour du doigt : la zone fait 40 dp, un pin seulement 10. */
private const val TOUCH_SLOP_DP = 20f

/** Rayons dessinés par `PinLayers`, contour compris. */
private const val CLUSTER_RADIUS_DP = 22f
private const val PIN_RADIUS_DP = 6f

/**
 * Le plus proche du doigt parmi [candidats], mesuré au bord et pas au centre : un
 * gros cluster ne vole pas le tap posé sur un pin voisin, ni l'inverse.
 */
internal fun <T> plusProcheDuDoigt(candidats: List<T>, distanceAuCentre: (T) -> Float, rayon: (T) -> Float): T? =
    candidats.minWithOrNull(
        compareBy<T> { (distanceAuCentre(it) - rayon(it)).coerceAtLeast(0f) }.thenBy { distanceAuCentre(it) },
    )

private fun Feature.position(): LatLng? = (geometry() as? Point)?.let { LatLng(it.latitude(), it.longitude()) }

// Hit-test partagé entre les deux modes : cluster (tap → zoom + 2) ou pin (tap →
// fiche), le plus proche du doigt. Closure sur l'état du mount
// courant (`userMovedCamera`, `viewModel`).
internal fun handleMapClick(
    map: MapLibreMap,
    latLng: LatLng,
    camera: MapCameraState,
    viewModel: MapViewModel,
): Boolean {
    val pixel = map.projection.toScreenLocation(latLng)
    val density = Resources.getSystem().displayMetrics.density
    val slop = TOUCH_SLOP_DP * density
    val touch = RectF(pixel.x - slop, pixel.y - slop, pixel.x + slop, pixel.y + slop)

    // Une seule requête en général : chacune attend le render thread.
    val layers = PinLayers.entries.flatMap { listOf(it.clustersId, it.pointsId) }
    val candidats = map.queryRenderedFeatures(touch, *layers.toTypedArray())
    // Mode variantes : une icône couvre les pions voisins. Le doigt posé dessus la vise,
    // elle, sauf si un groupe est dessiné par-dessus.
    val icones = if (candidats.any { it.hasProperty(VARIANTE) }) {
        map.queryRenderedFeatures(pixel, PinLayers.FILTER.variantesId, PinLayers.FILTER.clustersId)
            .takeIf { dessous -> dessous.none { it.hasProperty("point_count") } }
            .orEmpty()
    } else {
        emptyList()
    }
    val touche = plusProcheDuDoigt(
        candidats = icones.ifEmpty { candidats },
        distanceAuCentre = { feature ->
            feature.position()?.let(map.projection::toScreenLocation)
                ?.let { centre -> hypot(centre.x - pixel.x, centre.y - pixel.y) }
                ?: Float.MAX_VALUE
        },
        rayon = { (if (it.hasProperty("point_count")) CLUSTER_RADIUS_DP else PIN_RADIUS_DP) * density },
    ) ?: return false
    // Un groupe ou un arbre choisi : le recadrage GPS auto n'en éloigne plus la carte.
    camera.userMoved = true
    if (touche.hasProperty("point_count")) {
        val zoom = zoomAfterClusterTap(map.cameraPosition.zoom, map.maxZoomLevel)
        map.animateCamera(CameraUpdateFactory.newLatLngZoom(touche.position() ?: latLng, zoom))
        return true
    }

    val id = touche.getNumberProperty("id")?.toLong()
    return if (id != null) {
        // Un recentrage encore en attente du GPS éloignerait la carte de l'arbre ouvert.
        camera.awaitingFirstFix = false
        viewModel.openDetail(id)
        true
    } else {
        false
    }
}

// Observer du 1er fix frais (post-grant permission, ou FAB tapé sans fix
// récent en main). Tant que `awaitingFirstFix` est vrai, on affiche une
// snackbar « Localisation en cours… » et on attend un fix frais avec
// timeout 30 s — puis on recentre dessus. Au-delà, on stoppe le pulse et
// on affiche un warning — le téléphone est probablement en intérieur,
// GPS désactivé ou capteur HS.
@Composable
internal fun AwaitFirstFixEffect(camera: MapCameraState, snackbar: SnackbarHostState, recenterOn: (Location) -> Unit) {
    LaunchedEffect(camera.awaitingFirstFix) {
        if (!camera.awaitingFirstFix) return@LaunchedEffect
        val snackJob = launch {
            showSnackbarFor(snackbar, "Localisation en cours…")
        }
        val fix = withTimeoutOrNull(30_000) {
            LocationProvider.currentLocation.filterNotNull().first { it.isRecentFix() }
        }
        camera.awaitingFirstFix = false
        // L'annulation retire la snackbar du job lui-même (finally interne de
        // showSnackbar) — pas de dismiss du currentSnackbarData, qui pourrait
        // être celle d'un autre émetteur entre-temps.
        snackJob.cancel()
        if (fix == null) {
            showSnackbarFor(snackbar, "GPS indisponible — sors à découvert")
        } else {
            recenterOn(fix)
        }
    }
}

// Saut vers un arbre exact : depuis une fiche (remarquable, espèce, genre)
// on pose `MapHost.pendingPulseArbreId` puis on revient à l'entrée MAP en
// launchSingleTop (cf. ArbresNavHost). Intent ONE-SHOT : consommé ici dès
// le fly-to lancé, un retour ultérieur sur la carte ne rejoue rien. Au
// mount, on attend que la map ET les layers soient prêtes, puis fly-to
// ~600 ms à zoom élevé (z20) pour qu'aucun doute ne subsiste sur le pin
// ciblé, et au callback `onFinish` on déclenche le pulse — pas d'ouverture
// du sheet, l'utilisateur tape l'arbre lui-même s'il veut la fiche.
// La consommation (write `pendingPulseArbreId = null`) relance l'effet,
// qui early-return : elle doit donc rester APRÈS le lookup suspend et
// l'`animateCamera` (fire-and-forget, son callback vit sur la map).
@Composable
internal fun PulseJumpEffect(host: MapHost, repo: ArbreRepository) {
    LaunchedEffect(host.pendingPulseArbreId, host.map, host.style, host.pinsRendered) {
        val id = host.pendingPulseArbreId ?: return@LaunchedEffect
        val map = host.map ?: return@LaunchedEffect
        val style = host.style ?: return@LaunchedEffect
        if (!host.pinsRendered) return@LaunchedEffect
        // L'arbre ciblé peut être hors subset d'un filtre rapide actif :
        // l'intent « voir cet arbre » prime — on défiltre, le runner
        // re-pousse le corpus complet pendant le fly-to.
        host.quickFilter = null
        // Un saut volontaire vaut placement caméra : neutralise le recadrage
        // GPS auto qui le contrarierait au 1er fix.
        host.autoRecenterDone = true
        val arbre = repo.arbreParId(id)
        if (arbre == null) {
            host.pendingPulseArbreId = null
            return@LaunchedEffect
        }
        val target = LatLng(arbre.latitude, arbre.longitude)
        map.animateCamera(
            CameraUpdateFactory.newLatLngZoom(target, 20.0),
            600,
            object : MapLibreMap.CancelableCallback {
                override fun onCancel() = Unit
                override fun onFinish() {
                    if (!style.isFullyLoaded) return // remplacé pendant le vol
                    addOrUpdatePulseSource(style, target.latitude, target.longitude)
                    animatePulse(style)
                }
            },
        )
        host.pendingPulseArbreId = null
    }
}

// Fly-to centroïde d'arrondissement depuis la Recherche universelle.
// Animé à z13 (l'arr entier rentre dans le viewport) sans halo : un pulse
// à 1 km de diamètre visuel n'aurait pas de cible ponctuelle à marquer.
@Composable
internal fun ArrFlyToEffect(viewModel: MapViewModel, map: MapLibreMap?) {
    LaunchedEffect(viewModel.pendingArrFlyTo, map) {
        val target = viewModel.pendingArrFlyTo ?: return@LaunchedEffect
        if (map == null) return@LaunchedEffect
        val (lon, lat) = target
        map.animateCamera(
            CameraUpdateFactory.newLatLngZoom(LatLng(lat, lon), 13.0),
            700,
            null,
        )
        viewModel.consumeArrFlyTo()
    }
}

// Recadrage GPS auto au 1er fix FRAIS. `computeInitialCamera` étant
// non-bloquant, sur un install frais (ou GPS froid en intérieur) la carte
// démarre sur Paris ; dès qu'un fix frais arrive on recentre dessus à
// zoom 16 — sauf si : mode filtré, saut vers un arbre en attente
// (`pendingPulseArbreId`), ou l'utilisateur a déjà bougé la caméra.
// `isRecentFix` est essentiel : sans lui, un last-known de la veille
// encore dans le flow serait consommé par le `first()` et grillerait le
// recadrage — la carte resterait sur la position d'hier. Ne tire qu'une
// fois par vie d'Activity (`host.autoRecenterDone`), jamais au remount —
// la caméra de l'utilisateur est sacrée. La tentative est consommée dès
// son départ : annulée par une nav avant le 1er fix, elle n'est pas
// rejouée au retour (même contrat que l'ancien `freshMount`).
@Composable
internal fun AutoRecenterEffect(
    host: MapHost,
    camera: MapCameraState,
    pin: LocationPin,
    onboardingStore: OnboardingStore,
) {
    LaunchedEffect(host.map) {
        val map = host.map ?: return@LaunchedEffect
        if (host.autoRecenterDone || host.pendingPulseArbreId != null) {
            return@LaunchedEffect
        }
        // Gate onboarding AVANT de consommer la tentative : au tout premier
        // lancement, `startDestination` étant la constante MAP, une instance
        // transiente monte sous le splash puis est purgée par la redirection
        // WELCOME — si elle consommait `autoRecenterDone` (getMapAsync répond
        // avant la redirection), le remount post-onboarding ne recadrait plus
        // jamais : carte sur Paris jusqu'au FAB. Suspend tant que l'onboarding
        // n'est pas fait — la transiente est démontée avec l'effet sans rien
        // griller ; l'instance stable passe dès le commit de `markDone()` (~ms).
        onboardingStore.onboardingDone.first { it }
        if (host.autoRecenterDone) return@LaunchedEffect
        host.autoRecenterDone = true
        val fix = LocationProvider.currentLocation.filterNotNull().first { it.isRecentFix() }
        if (camera.userMoved || host.cadreeAilleurs) return@LaunchedEffect
        map.flyToUser(fix)
        map.style?.let { pin.enable(map, it) }
    }
}
