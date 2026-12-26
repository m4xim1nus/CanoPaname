package app.arbre.hunt

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * État « chasse audio » partagé entre le [HuntAudioService] et l'UI, porté par
 * `ArbresApp` (eager). Writer unique : le service —
 * [active] bascule à `true` dans `onStartCommand` et revient à `false` dans
 * `onDestroy`, jamais depuis l'UI (pas de bascule optimiste : si le démarrage
 * du service échoue, le toggle reste éteint au lieu de mentir). Même doctrine
 * pour [voiceStatus], écrit par le service via le callback de `HuntVoice`
 * (`null` = pas de session voix ; sert au hint « installer un moteur TTS »
 * de `MapScreen`). Un kill de process emporte le singleton avec le service :
 * relance cohérente à `false` / `null`.
 *
 * [stoppedUnexpectedly] suit la même doctrine : la transition à `true` est
 * écrite par le service (arrêt subi = guidage abandonné après des erreurs
 * répétées, ou kill système passant par `onDestroy` — une révocation de
 * permission Réglages tue le process sans `onDestroy`, le singleton meurt
 * avec), l'UI ne fait qu'acquitter ([acknowledgeUnexpectedStop])
 * après avoir affiché son feedback. Sticky (`StateFlow`) : un kill pendant que
 * l'app est en arrière-plan attend le retour sur la carte. Le discriminant
 * volontaire/subi côté UI est une **requête**, pas un état : [stop] pose
 * `uiStopRequested`, que le service consomme dans son `onDestroy`
 * ([consumeUiStopRequest]) — le chemin `ACTION_STOP` de la notification, qui
 * ne passe jamais par l'UI, est couvert par le service lui-même.
 *
 * [start]/[stop] encapsulent les `Intent` pour que l'UI n'importe jamais la
 * classe du service.
 */
class HuntSession {

    private val _active = MutableStateFlow(false)
    val active: StateFlow<Boolean> = _active.asStateFlow()

    internal fun setActive(value: Boolean) {
        _active.value = value
    }

    private val _voiceStatus = MutableStateFlow<VoiceStatus?>(null)
    val voiceStatus: StateFlow<VoiceStatus?> = _voiceStatus.asStateFlow()

    internal fun setVoiceStatus(value: VoiceStatus?) {
        _voiceStatus.value = value
    }

    private val _stoppedUnexpectedly = MutableStateFlow(false)

    /** Le guidage s'est arrêté sans geste utilisateur (cf. doctrine en tête). */
    val stoppedUnexpectedly: StateFlow<Boolean> = _stoppedUnexpectedly.asStateFlow()

    internal fun setStoppedUnexpectedly(value: Boolean) {
        _stoppedUnexpectedly.value = value
    }

    /** Acquittement UI après affichage du feedback — seule écriture côté UI. */
    fun acknowledgeUnexpectedStop() {
        _stoppedUnexpectedly.value = false
    }

    // Requête de stop UI en attente de consommation par le service — distingue
    // l'arrêt volontaire (✕ du panneau, toggle) de l'arrêt subi.
    private var uiStopRequested = false

    /** Lit-et-efface la requête de stop UI. Appelé par le service uniquement. */
    internal fun consumeUiStopRequest(): Boolean {
        val requested = uiStopRequested
        uiStopRequested = false
        return requested
    }

    /**
     * Demande le démarrage de la chasse audio. Pré-requis côté appelant :
     * ACCESS_FINE_LOCATION accordée (et POST_NOTIFICATIONS sur API ≥ 33) —
     * cf. le séquencement du toggle casque dans `MapScreen`.
     */
    fun start(context: Context) {
        ContextCompat.startForegroundService(
            context,
            Intent(context, HuntAudioService::class.java),
        )
    }

    fun stop(context: Context) {
        uiStopRequested = true
        context.stopService(Intent(context, HuntAudioService::class.java))
    }
}
