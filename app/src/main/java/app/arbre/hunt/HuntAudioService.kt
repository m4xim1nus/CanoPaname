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
import app.arbre.data.newSpeciesAlertStore
import app.arbre.data.speciesIndex
import app.arbre.util.LocationProvider
import app.arbre.util.ageMs
import app.arbre.util.isRecentFix
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.cos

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
 * d'honnêteté quand le GPS se tait — et c'est elle qui fait dire la perte du
 * signal, puisque sans fix le collect ne tourne plus (décisions pures dans
 * `GpsSignal.kt`). Une exception ne tue plus le guidage en silence :
 * [superviseGuidance] le relance, ou l'annonce et arrête la chasse. Une
 * capture ré-émet le flow Room → la machine relance vers la cible suivante
 * avec acquittement vocal (`TargetAcquired(afterCapture = true)`, calculé dans
 * [toMilestoneReading] — la cible annoncée figure dans les ids capturés).
 *
 * Alerte espèce nouvelle (item 6) : sur les ticks où le guidage se tait, le
 * service tente une annonce opportuniste « Espèce nouvelle à 40 mètres. »
 * (no-spoil : jamais de nom, parité info écran) via le noyau pur
 * [stepNewSpeciesAlert] (garde-fous — priorité guidage, cooldown global,
 * one-shot par espèce — en tête de `NewSpeciesAlert.kt`).
 * Jamais deux `speak` dans le même tick ([HuntVoice] est en QUEUE_FLUSH), et
 * priorité **bidirectionnelle** : l'alerte se tait 3 s après un jalon, et
 * ré-estampille `milestoneState.lastSpokenAtMs` quand elle parle — un jalon
 * throttlé en attente ne la coupe pas au tick suivant (seuls « tu y es » et la
 * relance post-capture, dérogations 3 s, peuvent encore l'interrompre : sens
 * voulu). Gardes d'entrée dans [announceNewSpeciesIfDue] : toggle utilisateur,
 * voix [VoiceStatus.Ready] et qualité du fix — une annonce droppée ou fausse
 * brûlerait l'espèce (one-shot) pour la session. La proximité vient d'un cache
 * bbox Room (240 m de côté, arbres ordinaires seuls) re-requêté uniquement
 * après 60 m de déplacement ([refreshSpeciesCacheIfNeeded] — jamais de scan
 * des 217 k par fix, couverture du rayon d'annonce garantie par construction
 * 60 + 40 < 120) ; le toggle (`NewSpeciesAlertStore`) et les espèces capturées
 * sont observés HORS du combine ([stateIn] Eagerly, initial `null` = « pas
 * encore su », lus par `.value` au moment d'arbitrer) pour ne pas re-ticker la
 * machine à jalons.
 *
 * Motif d'arrêt (item 5) : le service distingue l'arrêt volontaire —
 * `ACTION_STOP` de la notification ([userStopped]) ou stop UI (requête
 * consommée via `HuntSession.consumeUiStopRequest`) — de l'arrêt subi (kill
 * système passant par [onDestroy], ou guidage abandonné par
 * [superviseGuidance]) : ce dernier pose
 * `HuntSession.stoppedUnexpectedly`, que `MapScreen` consomme en snackbar.
 * Un kill de process sans [onDestroy] emporte le singleton : rien à signaler
 * — c'est notamment le cas d'une révocation de permission depuis les Réglages
 * (killUid), la garde `!hasPermission` de [onStartCommand] n'étant en pratique
 * atteignable que sur une re-livraison exotique (permission « uniquement
 * cette fois » expirée).
 */
class HuntAudioService : Service() {

    // Dernier filet (superviseGuidance traite déjà les erreurs du guidage) : un
    // throw dans un launch part sinon au Thread.uncaughtExceptionHandler et
    // crashe le process en pleine balade.
    private val serviceScope = CoroutineScope(
        SupervisorJob() + Dispatchers.Main.immediate +
            CoroutineExceptionHandler { _, e -> Log.w("HuntAudioService", "boucle de chasse morte", e) },
    )
    private var started = false
    private var voice: HuntVoice? = null

    // État de la machine à jalons — muté uniquement dans le collect de
    // guidanceLoop (Main.immediate), meurt avec l'instance.
    private var milestoneState = MilestoneState()

    // Signal GPS (perte / retour) — muté par watchGpsSignal, depuis les deux boucles.
    private var gpsState = GpsSignalState()
    private var lastUsableFix: Location? = null

    // État de l'alerte espèce nouvelle — mêmes règles que milestoneState ;
    // mourir avec l'instance EST le reset « par session » du one-shot.
    private var newSpeciesState = NewSpeciesAlertState()

    // Cache de proximité de l'alerte : arbres ordinaires éligibles (sk actif,
    // nom prononçable) autour du dernier centre de query. Invalidé par
    // déplacement uniquement (refreshSpeciesCacheIfNeeded).
    private var speciesCache: List<NearbySpeciesTree> = emptyList()
    private var speciesCacheCenter: Location? = null

    private data class NearbySpeciesTree(
        val speciesIndex: Int,
        val latitude: Double,
        val longitude: Double,
    )

    // Écrit par guidanceLoop, lu par statusLoop — tous deux sur Main.immediate,
    // pas de synchronisation nécessaire.
    private var notificationText = "En attente d'un fix GPS…"
    private var lastNotifyAtMs = 0L
    private var postedText: String? = null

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
            serviceScope.launch { superviseGuidance() }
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
        // Même texte que le premier `notifyCurrent` : le système poste celle-ci de son
        // côté, parfois après la nôtre, et un texte différent resterait affiché.
        val type = if (locationType || Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        } else {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE
        }
        ServiceCompat.startForeground(
            this,
            HuntNotification.NOTIFICATION_ID,
            HuntNotification.build(this, statusText()),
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
     * Relance [guidanceLoop] après une erreur ([onGuidanceFailure]) ;
     * [milestoneState] survit, rien n'est ré-annoncé. Au bout de trop d'échecs
     * rapprochés, le dit et arrête le service — arrêt subi, que `MapScreen`
     * signale aussi.
     */
    private suspend fun superviseGuidance() {
        var failures = GuidanceFailures()
        while (true) {
            try {
                guidanceLoop()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.w("HuntAudioService", "guidage en échec", e)
            }
            val restart = onGuidanceFailure(failures, SystemClock.elapsedRealtime())
            failures = restart.failures
            delay(restart.retryDelayMs ?: break)
        }
        lastUsableFix = null // plus de surveillance du GPS, elle couperait la phrase
        voice?.speak(GUIDANCE_ABANDONED_SPOKEN)
        // Laisse finir la phrase : onDestroy coupe la voix.
        delay(FAREWELL_MS)
        stopNow()
    }

    /**
     * Signal GPS perdu ou retrouvé à annoncer maintenant, sinon `null`. Appelée
     * par [guidanceLoop] (retour) et [statusLoop] (perte). Muette en mode bip,
     * comme l'alerte espèce : le bip passerait pour un palier d'approche. La
     * notification, elle, signale toujours un GPS muet.
     */
    private fun watchGpsSignal(): GpsSignalChange? {
        if (huntSession().voiceStatus.value != VoiceStatus.Ready) return null
        val age = lastUsableFix?.takeIf { milestoneState.announcedTargetId != null }?.ageMs()
        val step = stepGpsSignal(gpsState, age, SystemClock.elapsedRealtime())
        gpsState = step.state
        return step.change
    }

    /**
     * Boucle de guidage : chaque émission (fix GPS ~500 ms, ou re-émission
     * Room après une capture) EST le tick de la machine à jalons — pas de
     * timer dédié. Vit dans le [serviceScope] : annulée par [stopNow] avant
     * `stopForeground`, aucune annonce orpheline possible. Un GPS qui se tait
     * fige `currentLocation` sur sa dernière valeur (jamais re-null) : la
     * distance ne bouge plus, la machine se tait aussi (perte annoncée par
     * [statusLoop]). `coroutineScope` : une relance ne laisse pas traîner les
     * `stateIn` de la tentative précédente, et leur échec compte comme le sien.
     */
    private suspend fun guidanceLoop(): Unit = coroutineScope {
        val remarquables = applicationContext.arbreRepository().arbresRemarquables()
        // Observés HORS du combine : un flip du toggle ou une capture d'espèce
        // ne doivent pas re-ticker la machine à jalons — lus par `.value` au
        // moment d'arbitrer l'alerte. Initial `null` = « pas encore su » : la
        // fenêtre avant la première émission Room/DataStore ne doit pas faire
        // annoncer comme nouvelle une espèce déjà capturée.
        val alertEnabled: StateFlow<Boolean?> = applicationContext.newSpeciesAlertStore().enabled
            .stateIn(this, SharingStarted.Eagerly, null)
        val capturedSpecies: StateFlow<Set<Int>?> = applicationContext.captureRepository()
            .capturedSpeciesIndices()
            .stateIn(this, SharingStarted.Eagerly, null)
        combine(
            applicationContext.captureRepository().capturedRemarquableIds(),
            // Un fix très imprécis (sous-bois, sortie de métro) ferait annoncer
            // une arrivée ou une nouvelle cible à tort : on garde le précédent.
            // Idem pour une position d'avant la chasse, restée dans le flow.
            LocationProvider.currentLocation
                .filter { it == null || (it.isPreciseEnough() && it.ageMs() <= GPS_LOST_AFTER_MS) }
                .onStart { emit(null) },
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
                if (loc != null) lastUsableFix = loc
                val spoken = spokenTick(watchGpsSignal(), step.announcement?.let(::formatAnnouncement))
                if (spoken != null) {
                    voice?.speak(spoken)
                    milestoneState = milestoneState.copy(lastSpokenAtMs = SystemClock.elapsedRealtime())
                } else {
                    // Jamais deux speak dans le même tick (QUEUE_FLUSH) : le
                    // guidage garde priorité absolue, l'alerte espèce ne tente
                    // sa chance que sur un tick où il s'est tu.
                    announceNewSpeciesIfDue(loc, alertEnabled.value, capturedSpecies.value)
                }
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

    /**
     * Tente l'annonce « espèce nouvelle » — appelée uniquement sur un tick où
     * le guidage s'est tu. Silencieuse tant qu'un des deux flows hors-combine
     * n'a pas émis (`enabled`/`capturedSks` null), en zone d'arrivée (le
     * rituel photo est en cours, même doctrine que le rappel périodique), et :
     * - **voix pas pleinement prête** ([VoiceStatus.Ready]) : une annonce
     *   droppée (init en vol — le slot d'attente unique de [HuntVoice]
     *   écraserait le pending du guidage — ou mode bip, indiscernable d'un
     *   jalon) brûlerait l'espèce pour la session sans rien transmettre.
     *   Résidu assumé : un refus d'audio focus (appel téléphonique) droppe
     *   encore l'annonce d'une espèce marquée annoncée — rare, non détectable
     *   sans changer le contrat de `speak`.
     * - **fix douteux** (vieux ou imprécis) : un saut NETWORK à 300 m ferait
     *   annoncer une espèce lointaine — et le one-shot rendrait cette erreur
     *   transitoire permanente pour la session.
     */
    private suspend fun announceNewSpeciesIfDue(loc: Location?, enabled: Boolean?, capturedSks: Set<Int>?) {
        if (enabled != true || capturedSks == null || loc == null) return
        if (milestoneState.zone == MilestoneZone.ARRIVED) return
        if (huntSession().voiceStatus.value != VoiceStatus.Ready) return
        if (!loc.isRecentFix(STALE_FIX_S * 1_000) ||
            !loc.hasAccuracy() || loc.accuracy > NEW_SPECIES_MAX_ACCURACY_M
        ) {
            return
        }
        refreshSpeciesCacheIfNeeded(loc)
        if (speciesCache.isEmpty()) return
        val results = FloatArray(1)
        val candidates = speciesCache.map { t ->
            Location.distanceBetween(loc.latitude, loc.longitude, t.latitude, t.longitude, results)
            NewSpeciesCandidate(t.speciesIndex, results[0])
        }
        val nowMs = SystemClock.elapsedRealtime()
        val step = stepNewSpeciesAlert(
            state = newSpeciesState,
            candidates = candidates,
            capturedSpecies = capturedSks,
            lastGuidanceSpokenAtMs = milestoneState.lastSpokenAtMs,
            nowMs = nowMs,
        )
        newSpeciesState = step.state
        step.announcement?.let {
            voice?.speak(formatNewSpeciesAnnouncement(it))
            // Priorité bidirectionnelle : sans ré-estampillage, un jalon
            // throttlé en attente (ou le rappel 3 min) partirait au tick
            // suivant et couperait l'alerte (QUEUE_FLUSH) pile sur le nom de
            // l'espèce. Coût : le prochain jalon attend son gap complet ;
            // « tu y es » et la relance post-capture dérogent à 3 s et
            // peuvent toujours couper — sens voulu de la priorité.
            milestoneState = milestoneState.copy(lastSpokenAtMs = nowMs)
        }
    }

    /**
     * Re-remplit [speciesCache] quand la position s'éloigne de plus de
     * [NEW_SPECIES_REQUERY_DISTANCE_M] du dernier centre de query — seul point
     * d'IO du chemin de l'alerte. Couverture garantie par construction :
     * à ≤ 60 m du centre, tout arbre à ≤ 40 m de soi est à ≤ 100 m du centre,
     * dans la bbox de demi-côté 120 m (20 m de marge pour le jitter GPS).
     * Immobile = zéro query ; les captures en cours de session sont absorbées
     * par le filtrage par sets au tick, pas par re-query (table statique).
     */
    private suspend fun refreshSpeciesCacheIfNeeded(loc: Location) {
        val center = speciesCacheCenter
        if (center != null && loc.distanceTo(center) <= NEW_SPECIES_REQUERY_DISTANCE_M) return
        // Centre posé même si la query échoue : dégradation douce, retry au
        // prochain déplacement de 60 m — pas de storm de requêtes en échec.
        speciesCacheCenter = loc
        val latDelta = NEW_SPECIES_BBOX_RADIUS_M / METERS_PER_DEGREE_LAT
        val lonDelta = NEW_SPECIES_BBOX_RADIUS_M /
            (METERS_PER_DEGREE_LAT * cos(Math.toRadians(loc.latitude)))
        // runCatching : un hiccup Room/asset de l'alerte ne doit jamais tuer
        // le collect — guidanceLoop mort = guidage remarquable muet. Une
        // CancellationException, elle, doit remonter : l'avaler ferait
        // continuer le code après l'annulation du serviceScope (stopNow).
        speciesCache = runCatching {
            val index = applicationContext.speciesIndex()
            applicationContext.arbreRepository().arbresOrdinairesDansBbox(
                minLat = loc.latitude - latDelta,
                maxLat = loc.latitude + latDelta,
                minLon = loc.longitude - lonDelta,
                maxLon = loc.longitude + lonDelta,
            ).mapNotNull { arbre ->
                // Éligibilité fixe (indépendante des captures, filtrées au
                // tick) : sk connu et actif — exclut les (G, sp.) non
                // identifiées et l'asset legacy.
                val sk = index.indexOf(arbre) ?: return@mapNotNull null
                if (index.get(sk)?.isActive != true) return@mapNotNull null
                NearbySpeciesTree(sk, arbre.latitude, arbre.longitude)
            }
        }.getOrElse { e ->
            if (e is CancellationException) throw e
            Log.w("HuntAudioService", "bbox espèce nouvelle en échec", e)
            emptyList()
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
     * Rafraîchit la notification toutes les 5 s, si son texte a changé, avec le dernier texte de cible produit par
     * [guidanceLoop] — filet de la mise à jour opportuniste du collect — et
     * annonce la perte du GPS, que le collect ne peut pas voir.
     */
    private suspend fun statusLoop() {
        while (serviceScope.isActive) {
            notifyCurrent()
            // Une annonce est peut-être en cours et `speak` la couperait : la
            // perte attend le tick suivant.
            val sinceSpokenMs = milestoneState.lastSpokenAtMs?.let { SystemClock.elapsedRealtime() - it }
            if (sinceSpokenMs == null || sinceSpokenMs >= SPEECH_CLEARANCE_MS) {
                watchGpsSignal()?.let {
                    voice?.speak(it.spoken)
                    milestoneState = milestoneState.copy(lastSpokenAtMs = SystemClock.elapsedRealtime())
                }
            }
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
        notifyStatus(statusText())
    }

    private fun statusText(): String {
        val loc = LocationProvider.currentLocation.value
        val ageS = loc?.ageMs()?.div(1_000)
        val suffix = when {
            ageS != null && ageS > STALE_FIX_S -> " (GPS muet depuis ${formatSilence(ageS)})"
            // Fix frais mais écarté par `guidanceLoop` : la distance est figée.
            loc != null && !loc.isPreciseEnough() -> " (GPS imprécis)"
            else -> ""
        }
        return notificationText + suffix
    }

    private fun Location.isPreciseEnough(): Boolean =
        !hasAccuracy() || accuracy <= MAX_GUIDANCE_ACCURACY_M

    // Rien à faire si ce texte est déjà affiché : chaque `notify` réveille SystemUI,
    // toutes les 5 s, écran éteint compris. Balayée (Android 14+), elle est
    // reposée : c'est le seul bouton d'arrêt hors de l'app.
    // Mise à jour via notify(), jamais re-startForeground. Sans
    // POST_NOTIFICATIONS (révoquée en cours de route), notify est un no-op
    // silencieux — le check évite juste le warning lint en connaissance de cause.
    @SuppressLint("MissingPermission")
    private fun notifyStatus(text: String) {
        val granted = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(this, android.Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        if (!granted) return
        val manager = NotificationManagerCompat.from(this)
        val shown = manager.activeNotifications.any { it.id == HuntNotification.NOTIFICATION_ID }
        if (shown && text == postedText) return
        manager.notify(HuntNotification.NOTIFICATION_ID, HuntNotification.build(this, text))
        postedText = text
    }

    override fun onDestroy() {
        serviceScope.cancel()
        // Un tick passé entre l'arrêt du service et ici l'aurait reposée, orpheline.
        NotificationManagerCompat.from(this).cancel(HuntNotification.NOTIFICATION_ID)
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

        /** Durée large de la plus longue annonce. */
        private const val SPEECH_CLEARANCE_MS = 7_000L
        private const val STALE_FIX_S = GPS_LOST_AFTER_MS / 1_000
        private const val FAREWELL_MS = 5_000L

        // Au même ordre de grandeur que l'anneau d'arrivée (50 m) : au-delà, la
        // position ne permet plus de dire dans quelle zone on est.
        private const val MAX_GUIDANCE_ACCURACY_M = 50f
        private const val NOTIFY_MIN_GAP_MS = 2_000L

        /** Demi-côté de la bbox du cache de l'alerte espèce nouvelle. */
        private const val NEW_SPECIES_BBOX_RADIUS_M = 120.0

        /** Déplacement depuis le dernier centre de query qui invalide le cache. */
        private const val NEW_SPECIES_REQUERY_DISTANCE_M = 60f

        /** Précision de fix exigée pour une alerte — un rayon d'annonce de 40 m ne tolère pas un fix NETWORK à 300 m. */
        private const val NEW_SPECIES_MAX_ACCURACY_M = 25f

        private const val METERS_PER_DEGREE_LAT = 111_320.0
    }
}
