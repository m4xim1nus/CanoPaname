package app.arbre.hunt

import android.annotation.SuppressLint
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import app.arbre.data.arbreRepository
import app.arbre.data.captureRepository
import app.arbre.data.huntSession
import app.arbre.util.LocationProvider
import app.arbre.util.ageMs
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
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
 * Pipeline de guidage (item 3) : [guidanceLoop] combine le flow Room
 * `capturedRemarquableIds` et `LocationProvider.currentLocation`, en tire un
 * [HuntReadout] **collant** ([computeStickyReadout] — la cible annoncée garde
 * la main tant qu'une autre n'est pas nettement plus proche ; le radar du
 * panel garde lui la lecture dynamique pure) et le fait avancer dans la
 * machine à jalons pure ([stepMilestones] — annonces
 * de lancement, paliers, changement de cible, tous-découverts ; hystérésis et
 * throttle documentés en tête de `HuntMilestones.kt`). [statusLoop] cadence
 * la notification à 5 s avec le dernier texte de cible, plus un suffixe
 * d'honnêteté quand le GPS se tait. Une capture ré-émet le flow Room → la
 * machine relance vers la cible suivante avec acquittement vocal
 * (`TargetAcquired(afterCapture = true)`, calculé dans [toMilestoneReading] —
 * la cible annoncée figure dans les ids capturés).
 *
 * Motif d'arrêt (item 5) : le service distingue l'arrêt volontaire —
 * `ACTION_STOP` de la notification ([userStopped]) ou stop UI (requête
 * consommée via `HuntSession.consumeUiStopRequest`) — de l'arrêt subi (kill
 * système passant par [onDestroy]) : ce dernier pose
 * `HuntSession.stoppedUnexpectedly`, que `MapScreen` consomme en snackbar.
 * Un kill de process sans [onDestroy] emporte le singleton : rien à signaler
 * — c'est notamment le cas d'une révocation de permission depuis les Réglages
 * (killUid), la garde `!hasPermission` de [onStartCommand] n'étant en pratique
 * atteignable que sur une re-livraison exotique (permission « uniquement
 * cette fois » expirée).
 */
class HuntAudioService : Service() {

    // Le handler avale les exceptions des boucles (guidance/status) : un
    // service de chasse doit devenir muet, pas faire tomber l'app en pleine
    // balade — sans lui, un throw dans un launch part au
    // Thread.uncaughtExceptionHandler et crashe le process.
    private val serviceScope = CoroutineScope(
        SupervisorJob() + Dispatchers.Main.immediate +
            CoroutineExceptionHandler { _, e -> Log.w("HuntAudioService", "boucle de chasse morte", e) },
    )
    private var started = false
    private var voice: HuntVoice? = null

    // État de la machine à jalons — muté uniquement dans le collect de
    // guidanceLoop (Main.immediate), meurt avec l'instance.
    private var milestoneState = MilestoneState()

    // Écrit par guidanceLoop, lu par statusLoop — tous deux sur Main.immediate,
    // pas de synchronisation nécessaire.
    private var notificationText = "En attente d'un fix GPS…"
    private var lastNotifyAtMs = 0L

    // startForeground posé et non encore retiré pour cette instance — sert à
    // savoir si une livraison startForegroundService laisse une obligation à
    // satisfaire (cf. contrat en tête).
    private var foregrounded = false

    // Instance en cours d'arrêt (stopNow appelé) : toute livraison ultérieure
    // re-satisfait l'obligation puis re-stoppe, sans jamais ré-initialiser —
    // le serviceScope est définitivement annulé, une résurrection serait un
    // zombie (statusLoop mort, active figé).
    private var stopRequested = false

    // Arrêt explicitement demandé par l'utilisateur via la notification
    // (ACTION_STOP) : onDestroy ne doit alors pas signaler d'arrêt inattendu.
    private var userStopped = false

    override fun onCreate() {
        super.onCreate()
        HuntNotification.ensureChannel(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) userStopped = true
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
            // Ré-armement du motif d'arrêt : un flag inattendu jamais acquitté
            // devient caduc, et une requête de stop UI périmée (posée alors que
            // le service était déjà mort) ne doit pas maquiller le prochain
            // arrêt subi en volontaire.
            huntSession().setStoppedUnexpectedly(false)
            huntSession().consumeUiStopRequest()
            huntSession().setActive(true)
            voice = HuntVoice(applicationContext) { huntSession().setVoiceStatus(it) }
            serviceScope.launch { guidanceLoop() }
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
     * Boucle de guidage : chaque émission (fix GPS ~500 ms, ou re-émission
     * Room après une capture) EST le tick de la machine à jalons — pas de
     * timer dédié. Vit dans le [serviceScope] : annulée par [stopNow] avant
     * `stopForeground`, aucune annonce orpheline possible. Un GPS qui se tait
     * fige `currentLocation` sur sa dernière valeur (jamais re-null) : la
     * distance ne bouge plus, la machine se tait aussi.
     */
    private suspend fun guidanceLoop() {
        val remarquables = applicationContext.arbreRepository().arbresRemarquables()
        combine(
            applicationContext.captureRepository().capturedRemarquableIds(),
            LocationProvider.currentLocation,
        ) { captured, loc -> captured to loc }
            .collect { (captured, loc) ->
                // Lecture collante : la cible annoncée garde la main tant
                // qu'une autre n'est pas nettement plus proche (cf. tête de
                // HuntReadout.kt) — voix, paliers et notification restent
                // cohérents sur le même arbre.
                val readout = computeStickyReadout(remarquables, captured, loc, milestoneState.announcedTargetId)
                val step = stepMilestones(
                    milestoneState,
                    toMilestoneReading(readout, loc, captured),
                    SystemClock.elapsedRealtime(),
                )
                milestoneState = step.state
                step.announcement?.let { voice?.speak(formatAnnouncement(it)) }
                val text = notificationTextFor(readout)
                if (text != notificationText) {
                    // Notification opportuniste au changement de texte — la
                    // première vraie distance n'attend pas le tick de
                    // statusLoop. Min-gap : près d'une frontière d'arrondi,
                    // le bruit GPS ferait flipper le texte à la cadence des
                    // fixes ; un changement raté apparaît au plus tard au
                    // prochain tick 5 s de statusLoop.
                    notificationText = text
                    if (SystemClock.elapsedRealtime() - lastNotifyAtMs >= NOTIFY_MIN_GAP_MS) {
                        notifyCurrent()
                    }
                }
            }
    }

    private fun toMilestoneReading(readout: HuntReadout, loc: Location?, captured: Set<Long>): MilestoneReading? {
        // La cible annoncée vient d'être capturée : la machine acquitte
        // (« Bien joué… ») sur la relance comme sur la complétion. Le flag
        // s'auto-corrige — annonce throttlée = état intact = même calcul au
        // tick suivant ; après relance, la nouvelle cible n'est pas capturée.
        val prevCaptured = milestoneState.announcedTargetId?.let { it in captured } == true
        return when (readout) {
            HuntReadout.Loading, is HuntReadout.NoFix -> null
            HuntReadout.AllDiscovered -> MilestoneReading.AllDiscovered(afterCapture = prevCaptured)
            is HuntReadout.Locked -> MilestoneReading.Target(
                targetId = readout.target.id,
                distanceM = readout.distanceM,
                bearingToTargetDeg = readout.bearingDeg,
                courseDeg = loc?.takeIf { it.hasBearing() }?.bearing,
                speedMps = loc?.takeIf { it.hasSpeed() }?.speed,
                previousTargetCaptured = prevCaptured,
            )
        }
    }

    // Jamais de nom d'espèce : la notification est VISIBILITY_PUBLIC (écran
    // verrouillé), même doctrine no-spoil que la voix.
    private fun notificationTextFor(readout: HuntReadout): String = when (readout) {
        is HuntReadout.Locked -> "Arbre remarquable à ${formatDistanceSpoken(readout.distanceM)}"
        HuntReadout.AllDiscovered -> "Tous les remarquables découverts"
        HuntReadout.Loading, is HuntReadout.NoFix -> "En attente d'un fix GPS…"
    }

    /**
     * Cadence la notification à 5 s avec le dernier texte de cible produit par
     * [guidanceLoop] — filet de la mise à jour opportuniste du collect.
     */
    private suspend fun statusLoop() {
        while (serviceScope.isActive) {
            notifyCurrent()
            delay(STATUS_REFRESH_MS)
        }
    }

    /**
     * Poste [notificationText], suffixé d'un indicateur quand le GPS se tait —
     * seul moyen honnête de vérifier sur device que le pipeline vit écran
     * éteint — et estampille [lastNotifyAtMs] (min-gap partagé avec le notify
     * opportuniste de [guidanceLoop]).
     */
    private fun notifyCurrent() {
        lastNotifyAtMs = SystemClock.elapsedRealtime()
        val ageS = LocationProvider.currentLocation.value?.ageMs()?.div(1_000)
        val suffix = if (ageS != null && ageS > STALE_FIX_S) " (GPS muet depuis $ageS s)" else ""
        notifyStatus(notificationText + suffix)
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
            // Arrêt subi (ni ACTION_STOP, ni stop UI) : signale l'interruption
            // — en pratique l'arrêt système passant par onDestroy (une
            // révocation de permission Réglages tue le process sans onDestroy,
            // le singleton meurt avec, rien à signaler).
            if (!userStopped && !huntSession().consumeUiStopRequest()) {
                huntSession().setStoppedUnexpectedly(true)
            }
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
        private const val STALE_FIX_S = 30L
        private const val NOTIFY_MIN_GAP_MS = 2_000L
    }
}
