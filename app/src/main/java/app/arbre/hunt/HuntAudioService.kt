package app.arbre.hunt

import android.annotation.SuppressLint
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import app.arbre.data.huntSession
import app.arbre.util.LocationProvider
import app.arbre.util.ageMs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Foreground service de la chasse audio (type `location`) — le seul composant
 * qui survit écran éteint / téléphone en poche. Contrats à tenir :
 *
 * - **Il possède l'état chasse audio** : writer unique de
 *   [HuntSession.setActive] — `true` dans [onStartCommand], `false` dans
 *   [onDestroy]. L'UI ne bascule jamais le flag elle-même (pas d'optimisme :
 *   un démarrage raté laisse le toggle éteint).
 * - **GPS par ownership** : `LocationProvider.acquire("hunt-audio")` au
 *   démarrage, `release` au teardown — le dispose de `MapScreen` peut ainsi
 *   relâcher sa part sans couper le pipeline en pleine chasse.
 * - **`startForeground` obligatoire sur TOUS les chemins** : chaque livraison
 *   via `startForegroundService` (démarrage normal, mais aussi `ACTION_STOP`
 *   re-délivré par la notification, et la garde permission) crée l'obligation
 *   d'appeler `startForeground` avant la destruction — `stopSelf()` ne
 *   l'annule pas, il déclenche le crash système « did not then call
 *   Service.startForeground() ». Si le service est déjà foreground, la
 *   livraison lève l'obligation d'elle-même ; sinon [ensureForeground] la
 *   satisfait, y compris sur un chemin d'arrêt immédiat (type `shortService`
 *   quand le type `location` est interdit — permission absente ou app en
 *   arrière-plan, API ≥ 34).
 * - **Teardown de l'état uniquement dans [onDestroy]** : `ACTION_STOP`, ✕ du
 *   panneau (`stopService`), kill système — tous convergent là. Seule
 *   l'annulation du [serviceScope] est dupliquée dans [stopNow] : un tick de
 *   `statusLoop` entre `stopForeground` et `onDestroy` re-posterait une
 *   notification orpheline, non retirable.
 * - **`START_NOT_STICKY`** : la chasse est un acte explicite ; un STICKY
 *   relancerait GPS et voix des heures après un kill système.
 * - **Voix** : [voice] ([HuntVoice]) est créée dans le bloc `if (!started)` —
 *   jamais dans [onCreate], qui s'exécute aussi sur les chemins d'arrêt
 *   immédiat (contrat `shortService` : rien d'asynchrone avant [stopNow]).
 *   Le service est aussi writer unique de `HuntSession.voiceStatus` (via le
 *   callback de la voix). Teardown dans [onDestroy] uniquement, conditionné à
 *   l'existence de l'instance — [stopNow] annule le [serviceScope] mais ne
 *   touche pas à la voix, dont le cycle en est indépendant (Handler main).
 *
 * L'item 3 (jalons) branchera ses annonces sur le collect de
 * `LocationProvider.currentLocation` ; la boucle de statut ci-dessous est du
 * texte de chantier remplacé à ce moment-là par cible + distance, et
 * l'annonce de lancement en dur deviendra « cible au lancement ».
 */
class HuntAudioService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var started = false
    private var voice: HuntVoice? = null

    // startForeground posé et non encore retiré pour cette instance — sert à
    // savoir si une livraison startForegroundService laisse une obligation à
    // satisfaire (cf. contrat en tête).
    private var foregrounded = false

    // Instance en cours d'arrêt (stopNow appelé) : toute livraison ultérieure
    // re-satisfait l'obligation puis re-stoppe, sans jamais ré-initialiser —
    // le serviceScope est définitivement annulé, une résurrection serait un
    // zombie (statusLoop mort, active figé).
    private var stopRequested = false

    override fun onCreate() {
        super.onCreate()
        HuntNotification.ensureChannel(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val hasPermission = LocationProvider.hasFineLocationPermission(this)
        val stopping = intent?.action == ACTION_STOP || !hasPermission || stopRequested
        if (!foregrounded) {
            ensureForeground(locationType = hasPermission && !stopping)
        }
        if (stopping) {
            // Garde permission (l'UI vérifie déjà — ceinture + bretelles) ou
            // stop demandé : terminaison foreground-safe.
            stopNow()
            return START_NOT_STICKY
        }
        if (!started) {
            started = true
            LocationProvider.acquire(applicationContext, LOCATION_OWNER)
            huntSession().setActive(true)
            voice = HuntVoice(applicationContext) { huntSession().setVoiceStatus(it) }
            // Placeholder de l'annonce « cible au lancement » de l'item 3 —
            // valide le pipeline voix/bip de bout en bout dès le démarrage.
            voice?.speak("Chasse lancée")
            serviceScope.launch { statusLoop() }
        }
        return START_NOT_STICKY
    }

    /**
     * Satisfait l'obligation `startForeground`. Type `location` sur le chemin
     * de démarrage normal (permission vérifiée, app au premier plan) ; sur les
     * chemins d'arrêt immédiat API ≥ 34, `shortService` — seul type utilisable
     * sans permission de localisation ni app au premier plan (le type
     * `location` y lève une SecurityException). Avant 34, aucun de ces checks
     * n'existe : `location` passe partout.
     *
     * Deux invariants : le manifest doit déclarer `location|shortService` (le
     * type passé doit être un sous-ensemble du manifest, sinon
     * IllegalArgumentException) ; et `shortService` n'est utilisé QUE sur un
     * chemin qui enchaîne immédiatement sur [stopNow] — y intercaler du
     * travail asynchrone exposerait au timeout ~3 min
     * (ForegroundServiceDidNotStopInTimeException).
     */
    private fun ensureForeground(locationType: Boolean) {
        val type = if (locationType || Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        } else {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE
        }
        ServiceCompat.startForeground(
            this,
            HuntNotification.NOTIFICATION_ID,
            HuntNotification.build(this, "Démarrage…"),
            type,
        )
        foregrounded = true
    }

    private fun stopNow() {
        stopRequested = true
        // Scope annulé AVANT stopForeground : un tick de statusLoop entre les
        // deux re-posterait la notification, orpheline du service.
        serviceScope.cancel()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        foregrounded = false
        stopSelf()
    }

    /**
     * Rafraîchit le texte de la notification avec l'âge du dernier fix — seul
     * moyen honnête de vérifier sur device que le pipeline GPS vit toujours
     * écran éteint. Texte de chantier (item 1), remplacé par cible + distance
     * à l'item 3.
     */
    private suspend fun statusLoop() {
        while (serviceScope.isActive) {
            notifyStatus(
                when (val ageS = LocationProvider.currentLocation.value?.ageMs()?.div(1_000)) {
                    null -> "En attente d'un fix GPS…"
                    in 0..9 -> "Position à jour"
                    else -> "Dernier point il y a $ageS s"
                },
            )
            delay(STATUS_REFRESH_MS)
        }
    }

    // Mise à jour via notify(), jamais re-startForeground. Sans
    // POST_NOTIFICATIONS (révoquée en cours de route), notify est un no-op
    // silencieux — le check évite juste le warning lint en connaissance de cause.
    @SuppressLint("MissingPermission")
    private fun notifyStatus(text: String) {
        val granted = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(this, android.Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        if (!granted) return
        NotificationManagerCompat.from(this)
            .notify(HuntNotification.NOTIFICATION_ID, HuntNotification.build(this, text))
    }

    override fun onDestroy() {
        serviceScope.cancel()
        // Conditionné à l'existence de l'instance (pas à `started`) : un seul
        // point de teardown TTS, quel que soit le chemin d'arrêt.
        voice?.shutdown()
        voice = null
        // Conditionné sur `started` : une instance venue mourir sans avoir
        // rien acquis (garde permission, ACTION_STOP à froid) ne doit pas
        // déclencher le `stop()` du set-vide et couper un GPS amorcé par
        // d'autres (start() nu de WelcomeScreen).
        if (started) {
            LocationProvider.release(LOCATION_OWNER)
            huntSession().setActive(false)
            huntSession().setVoiceStatus(null)
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_STOP = "app.arbre.hunt.STOP"
        private const val LOCATION_OWNER = "hunt-audio"
        private const val STATUS_REFRESH_MS = 5_000L
    }
}
