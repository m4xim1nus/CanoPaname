package app.arbre.ui.map

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.location.Location
import android.net.Uri
import android.os.Looper
import android.provider.Settings
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import app.arbre.R
import app.arbre.util.LocationProvider
import org.maplibre.android.location.LocationComponent
import org.maplibre.android.location.LocationComponentActivationOptions
import org.maplibre.android.location.LocationComponentOptions
import org.maplibre.android.location.engine.LocationEngine
import org.maplibre.android.location.engine.LocationEngineCallback
import org.maplibre.android.location.engine.LocationEngineRequest
import org.maplibre.android.location.engine.LocationEngineResult
import org.maplibre.android.location.modes.CameraMode
import org.maplibre.android.location.modes.RenderMode
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style

// Owners du pipeline GPS partagé (cf. KDoc LocationProvider) : les deux modes
// carte prennent chacun leur part ; le HuntAudioService prend la sienne — le
// GPS survit ainsi à la navigation pendant une chasse audio.
internal const val LOCATION_OWNER_MAP = "map"
internal const val LOCATION_OWNER_MAP_FILTERED = "map-filtered"

/** Cadence de la carte tant qu'on ne la déplace pas. */
private const val IDLE_MAP_FPS = 20

/**
 * Carte à pleine cadence pendant un déplacement, à [IDLE_MAP_FPS] sinon. Le halo du
 * point GPS, le cône et chaque position reçue redessinent la carte sans fin, à la
 * fréquence de l'écran (60 à 120 images/s). Plafonner leurs animateurs ne suffit
 * pas : chaque mise à jour relance 300 ms de transitions MapLibre à pleine cadence.
 *
 * À appeler une fois les arbres rendus : le plafond endort le render thread, donc
 * chaque `queryRenderedFeatures` du splash ferait attendre le main thread.
 */
internal fun capIdleRendering(mapView: MapView, map: MapLibreMap) {
    mapView.setMaximumFps(IDLE_MAP_FPS)
    map.addOnCameraMoveStartedListener { mapView.setMaximumFps(Int.MAX_VALUE) }
    map.addOnCameraIdleListener { mapView.setMaximumFps(IDLE_MAP_FPS) }
}

/** Point GPS de la carte et bridge des fix MapLibre vers [LocationProvider], pour un mount. */
internal class LocationPin(private val context: Context) {

    // Cleanup du bridge MapLibre LocationEngine → LocationProvider (cf.
    // `attachMapLibreLocationBridge`).
    private var bridgeCleanup: (() -> Unit)? = null

    /**
     * Carte à l'écran et app au premier plan. Faux, [enable] est sans effet : un
     * recentrage au premier fix peut l'appeler téléphone en poche, et rallumerait un
     * GPS que plus rien ne couperait.
     */
    var visible = false

    @SuppressLint("MissingPermission") // vérifiée en 1re ligne
    fun enable(map: MapLibreMap, style: Style) {
        if (!visible || !LocationProvider.hasFineLocationPermission(context)) return
        val component = map.locationComponent
        if (!component.isLocationComponentActivated) {
            component.activateLocationComponent(
                LocationComponentActivationOptions.builder(context, style)
                    .locationComponentOptions(
                        LocationComponentOptions.builder(context)
                            .pulseEnabled(true)
                            // Cône de vision boussole (cf. doc du drawable).
                            .bearingDrawable(R.drawable.ic_location_cone)
                            // Z-order déterministe : la stack du puck est posée
                            // juste au-dessus de la layer arbres la plus haute,
                            // quel que soit le timing d'activation (défaut =
                            // top-of-stack à l'activation, timing-dépendant).
                            // PRÉCONDITION DURE : cette layer doit exister à
                            // l'appel, sinon MapLibre abort natif
                            // (PendingJavaException → SIGABRT, pas d'exception
                            // Kotlin catchable). Garanti par `withPins`, qui la
                            // pose avec le style lui-même.
                            .layerAbove(PinLayers.CORPUS.countId)
                            .build()
                    )
                    .useDefaultLocationEngine(true)
                    .build()
            )
        }
        // Avant l'activation : l'animateur du halo lit le plafond à sa création.
        component.setMaxAnimationFps(IDLE_MAP_FPS)
        component.isLocationComponentEnabled = true
        component.cameraMode = CameraMode.NONE
        // COMPASS : MapLibre instancie son CompassEngine interne (capteurs
        // rotation-vector) et oriente le bearingDrawable. Listener capteur
        // retiré avec `isLocationComponentEnabled = false` au dispose — pas
        // de drain boussole hors-carte.
        component.renderMode = RenderMode.COMPASS
        // Au 1er lancement post-onboarding, notre `LocationListener` propre
        // ne reçoit pas d'updates pendant ~10 s alors que le `LocationEngine`
        // de MapLibre reçoit des fix dès t≈1 s. On consomme SA source — élimine
        // le bug « Active le GPS » au 1er run et garantit zéro drift entre le
        // pin user et la distance utilisée pour `captureAvailability`.
        if (bridgeCleanup == null) {
            bridgeCleanup = attachMapLibreLocationBridge(component)
        }
    }

    @SuppressLint("MissingPermission") // activé = permission déjà accordée
    fun disable(map: MapLibreMap?) {
        visible = false
        bridgeCleanup?.invoke()
        bridgeCleanup = null
        map?.locationComponent
            ?.takeIf { it.isLocationComponentActivated }
            ?.isLocationComponentEnabled = false
    }
}

/**
 * Attache notre `LocationProvider` au `LocationEngine` qu'a déjà instancié
 * MapLibre via `useDefaultLocationEngine(true)`. Renvoie une closure de
 * cleanup à invoquer au `onDispose` du `MapView`. Cf. [LocationPin.enable]
 * pour la cause racine que ce bridge corrige.
 */
@android.annotation.SuppressLint("MissingPermission")
private fun attachMapLibreLocationBridge(component: LocationComponent): (() -> Unit)? {
    val engine: LocationEngine = component.locationEngine ?: return null
    val callback = object : LocationEngineCallback<LocationEngineResult> {
        override fun onSuccess(result: LocationEngineResult?) {
            val loc: Location = result?.lastLocation ?: return
            LocationProvider.feedExternalFix(loc)
        }
        override fun onFailure(exception: Exception) = Unit
    }
    val request = LocationEngineRequest.Builder(500L)
        .setPriority(LocationEngineRequest.PRIORITY_HIGH_ACCURACY)
        .build()
    engine.requestLocationUpdates(request, callback, Looper.getMainLooper())
    // Pousse aussi le dernier fix connu — raccourcit le délai si le pin user
    // était déjà à l'écran avant que ce bridge ne s'attache.
    engine.getLastLocation(callback)
    return { engine.removeLocationUpdates(callback) }
}

// « Réglages » est la seule issue après deux refus : le système n'affiche alors
// plus son dialog.
internal suspend fun showLocationRefused(ctx: Context, snackbar: SnackbarHostState) {
    val message = if (LocationProvider.hasOnlyApproximateLocation(ctx)) {
        "Position approximative : autorise la position précise"
    } else {
        "Permission de localisation refusée"
    }
    val result = snackbar.showSnackbar(message, actionLabel = "Réglages", duration = SnackbarDuration.Long)
    if (result == SnackbarResult.ActionPerformed) {
        ctx.startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", ctx.packageName, null)),
        )
    }
}
