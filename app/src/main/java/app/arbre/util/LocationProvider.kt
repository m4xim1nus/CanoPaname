package app.arbre.util

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.CancellationSignal
import android.os.SystemClock
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Géoloc native autour de `LocationManager` — pas de dépendance Google Play
 * Services (cible GrapheneOS sans GMS).
 *
 * API : [currentLocation], `StateFlow` continu — calculs de distance temps
 * réel (capture, FAB ★ remarquable proche) comme bootstrap caméra. Amorcé au
 * [start] par un last-known filtré sur fraîcheur ([isRecentFix]) puis un
 * one-shot `getCurrentLocation` (API ≥ R).
 *
 * Cycle de vie partagé par propriétaires nommés : hors de ce fichier, on
 * n'appelle que [acquire]/[release] — le GPS ne s'arrête que quand le dernier
 * propriétaire relâche. [start] seul reste l'amorce post-grant de permission
 * (il ne désenregistre jamais rien) ; [stop] seul est la mécanique brute,
 * réservée au receiver interne. Sans ça, le `stop()` de la carte au dispose
 * couperait le GPS du `HuntAudioService` en pleine chasse.
 */
object LocationProvider {

    private val _currentLocation = MutableStateFlow<Location?>(null)
    val currentLocation: StateFlow<Location?> = _currentLocation.asStateFlow()

    // Propriétaires actifs du pipeline GPS. Set de noms plutôt que compteur :
    // un `acquire` répété ou un `release` non apparié restent inoffensifs.
    // Main thread uniquement (comme start/stop).
    private val owners = mutableSetOf<String>()

    private var manager: LocationManager? = null
    private var listener: LocationListener? = null
    // Mémorisé pour pouvoir désenregistrer le receiver sans le contexte
    // d'origine (évite la fuite Activity et permet le rebind depuis le receiver).
    private var appContext: Context? = null
    private var providersReceiver: BroadcastReceiver? = null

    /** À demander ensemble : Android 12+ ignore une demande de FINE seule. */
    val LOCATION_PERMISSIONS = arrayOf(
        Manifest.permission.ACCESS_FINE_LOCATION,
        Manifest.permission.ACCESS_COARSE_LOCATION,
    )

    /**
     * Seule permission qui ouvre le pipeline GPS. La position approximative est
     * floutée à ~2 km : inutilisable pour capturer à 30 m, guider ou centrer la
     * carte, on la traite donc comme une absence de position, expliquée à
     * l'utilisateur ([hasOnlyApproximateLocation]).
     */
    fun hasFineLocationPermission(context: Context): Boolean =
        context.isGranted(Manifest.permission.ACCESS_FINE_LOCATION)

    /** Android 12+ : l'utilisateur a choisi « Approximative » dans le dialog système. */
    fun hasOnlyApproximateLocation(context: Context): Boolean =
        !hasFineLocationPermission(context) && context.isGranted(Manifest.permission.ACCESS_COARSE_LOCATION)

    private fun Context.isGranted(permission: String): Boolean =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

    /**
     * Prend une part du pipeline GPS au nom d'[owner] et (re)démarre les
     * updates. Re-appeler avec un owner déjà enregistré est un no-op sur le
     * set mais re-tente [start] — utile post-grant de permission.
     */
    fun acquire(context: Context, owner: String) {
        owners += owner
        start(context)
    }

    /**
     * Relâche la part d'[owner] ; coupe le GPS seulement si plus personne ne
     * le détient. Relâcher un owner absent est sans effet.
     */
    fun release(owner: String) {
        owners -= owner
        if (owners.isEmpty()) stop()
    }

    /**
     * Démarre une souscription continue aux updates GPS + NETWORK. Idempotent :
     * un second appel sans [stop] préalable ne crée pas de doublon. Sans effet
     * si la permission n'est pas accordée — l'appelant doit redémarrer après
     * obtention de la permission.
     */
    @SuppressLint("MissingPermission")
    fun start(context: Context) {
        if (!hasFineLocationPermission(context)) return
        if (listener != null) return
        val app = context.applicationContext
        appContext = app
        val lm = app.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
            ?: return

        val l = LocationListener(::offer)
        manager = lm
        listener = l

        if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, MIN_INTERVAL_MS, MIN_DISTANCE_M, l)
        }
        if (lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
            lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, MIN_INTERVAL_MS, MIN_DISTANCE_M, l)
        }

        // Amorce le flow avec un last-known — sinon il reste à null pendant le
        // TTFF. Filtré sur fraîcheur : un last-known de la veille recadrerait
        // la carte sur la position d'hier (`computeInitialCamera` + recadrage
        // auto consommeraient ce fix périmé). Périmé → on laisse null, le
        // one-shot `getCurrentLocation` ci-dessous fournit un frais en ~1 s.
        if (_currentLocation.value == null) {
            val seed = lm.getLastKnownLocation(LocationManager.GPS_PROVIDER)
                ?: lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)
            if (seed != null && seed.isRecentFix()) _currentLocation.value = seed
        }

        // API ≥ R : `getCurrentLocation` retourne un fix frais en < 1 s,
        // non-bloquant, plus précis que le last-known. Sans ça, le cold-start
        // post-onboarding attendait le 1er natural update (~2 s).
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            requestOneShotSeed(lm)
        }

        // Receiver système : si le user toggle GPS dans les paramètres pendant
        // que l'app est ouverte, on rebind notre listener au lieu de rester
        // muet. Idempotent via le check `listener != null` au-dessus —
        // `stop() + start()` repart proprement.
        if (providersReceiver == null) {
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(c: Context, i: Intent) {
                    if (i.action != LocationManager.PROVIDERS_CHANGED_ACTION) return
                    val mgr = c.getSystemService(LocationManager::class.java) ?: return
                    if (mgr.isProviderEnabled(LocationManager.GPS_PROVIDER) ||
                        mgr.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
                    ) {
                        val ctx = appContext ?: return
                        stop()
                        start(ctx)
                    }
                }
            }
            ContextCompat.registerReceiver(
                app,
                receiver,
                IntentFilter(LocationManager.PROVIDERS_CHANGED_ACTION),
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
            providersReceiver = receiver
        }
    }

    @SuppressLint("MissingPermission")
    @androidx.annotation.RequiresApi(Build.VERSION_CODES.R)
    private fun requestOneShotSeed(lm: LocationManager) {
        val provider = pickProvider(lm) ?: return
        lm.getCurrentLocation(provider, CancellationSignal(), directExecutor) { loc ->
            if (loc != null) offer(loc)
        }
    }

    fun stop() {
        // Désenregistre le receiver d'abord — sinon un PROVIDERS_CHANGED qui
        // arrive entre les deux unbind redéclencherait `start()` orphelin.
        val receiver = providersReceiver
        val app = appContext
        if (receiver != null && app != null) {
            try {
                app.unregisterReceiver(receiver)
            } catch (_: IllegalArgumentException) {
                // Déjà désenregistré (cycles parallèles).
            }
        }
        providersReceiver = null
        listener?.let { manager?.removeUpdates(it) }
        listener = null
        manager = null
    }

    /**
     * Pousse un fix externe — typiquement le `LocationEngine` MapLibre bridge
     * par `MapScreen`. Couvre le cas du 1er lancement post-onboarding où
     * notre `LocationListener` ne reçoit rien pendant ~10 s alors que le
     * `LocationEngine` MapLibre a déjà des fix. Filtre [isBetterFix] : un
     * fix externe vieux ou imprécis n'écrasera pas un meilleur temps réel.
     */
    fun feedExternalFix(loc: Location) = offer(loc)

    private fun offer(loc: Location) {
        // Fix « du futur » = last-known d'avant reboot (cf. [isRecentFix]) :
        // accepté, il passerait pour plus récent que tous les suivants.
        if (loc.ageMs() < -1_000L) return
        val current = _currentLocation.value
        if (current == null || isBetterFix(loc.quality(), current.quality())) {
            _currentLocation.value = loc
        }
    }

    private fun pickProvider(lm: LocationManager): String? {
        val candidates = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
        return candidates.firstOrNull { lm.isProviderEnabled(it) }
    }

    private val directExecutor = java.util.concurrent.Executor { it.run() }

    // 500 ms aligné avec la cadence MapLibre. Au-dessus (2 000 ms testé), on
    // observe un drift ~100 m entre le pin MapLibre et notre flow.
    private const val MIN_INTERVAL_MS = 500L
    private const val MIN_DISTANCE_M = 0f

    /**
     * Âge maximal d'un fix utilisé pour cadrer la carte ([isRecentFix]) :
     * relance pendant la même balade → on repart de la position récente ;
     * relance le lendemain → Paris, puis recadrage auto au 1er fix frais.
     */
    const val MAX_BOOTSTRAP_FIX_AGE_MS = 15 * 60_000L
}

/**
 * Âge mesuré sur l'horloge monotonique — insensible aux changements d'heure
 * système et au caching douteux de `loc.time` qu'on a vu reporter un fix jeune
 * sur une position spatialement figée.
 */
fun Location.ageMs(): Long =
    (SystemClock.elapsedRealtimeNanos() - elapsedRealtimeNanos) / 1_000_000L

/**
 * « Ce fix est-il assez frais pour cadrer la carte ? » — borne basse 0
 * incluse : un fix d'avant reboot porte un `elapsedRealtimeNanos` plus grand
 * que l'horloge courante (âge négatif) et doit compter comme périmé, le
 * last-known survivant au reboot sur Android récent.
 */
fun Location.isRecentFix(maxAgeMs: Long = LocationProvider.MAX_BOOTSTRAP_FIX_AGE_MS): Boolean =
    ageMs() in 0..maxAgeMs

/** Les seuls champs qui départagent deux fix — `Location` n'est pas instanciable en test JVM. */
internal data class FixQuality(val provider: String?, val elapsedNanos: Long, val accuracyM: Float)

private fun Location.quality() = FixQuality(provider, elapsedRealtimeNanos, accuracy)

// Au-delà, un fix GPS est assez vieux pour qu'un NETWORK imprécis vaille mieux.
private const val GPS_PRIORITY_NANOS = 10_000L * 1_000_000L

/**
 * Critère « ce nouveau fix est-il préférable au courant » :
 * - plus ancien → non ;
 * - plus récent → oui, **même moins précis** : la précision du GPS oscille
 *   sans arrêt sous les arbres, exiger une précision égale figeait la position
 *   jusqu'à 10 s (~30 m en courant, soit le rayon de capture) ;
 * - seule exception, un NETWORK (±20-300 m) face à un fix GPS de moins de
 *   10 s : il doit être au moins aussi précis.
 */
internal fun isBetterFix(candidate: FixQuality, current: FixQuality): Boolean {
    val dtNanos = candidate.elapsedNanos - current.elapsedNanos
    if (dtNanos <= 0) return false
    val networkOverGps = candidate.provider == LocationManager.NETWORK_PROVIDER &&
        current.provider != LocationManager.NETWORK_PROVIDER
    return !networkOverGps || dtNanos > GPS_PRIORITY_NANOS || candidate.accuracyM <= current.accuracyM
}
