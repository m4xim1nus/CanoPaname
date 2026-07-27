package app.arbre.hunt

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

/**
 * Moteur voix de la chasse audio — membre du [HuntAudioService], borné à sa
 * vie (créé dans le bloc `if (!started)` de `onStartCommand`, [shutdown] dans
 * `onDestroy`). Contrats à tenir :
 *
 * - **Tout sur main** : [speak] et [shutdown] s'appellent depuis le main
 *   thread ; les callbacks TTS (`onInit`, `UtteranceProgressListener`)
 *   arrivent sur des threads arbitraires et sont repostés via [handler] —
 *   aucune dépendance au `serviceScope` du service (annulé par `stopNow()`
 *   AVANT `onDestroy` : la voix doit survivre à cette annulation pour être
 *   arrêtée proprement au teardown).
 * - **Audio focus par annonce** : `AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK` +
 *   `USAGE_ASSISTANCE_NAVIGATION_GUIDANCE` demandé avant chaque annonce ET
 *   chaque bip, abandonné à la fin (`onDone`/`onError`/`onStop`, ou le
 *   postDelayed du bip). Spotify baisse le temps de l'annonce puis remonte —
 *   jamais de flux continu. Focus refusé (appel en cours) → drop silencieux :
 *   parler par-dessus un appel est pire, l'annonce suivante passera.
 * - **Piège du focus croisé** : `QUEUE_FLUSH` interrompt l'utterance
 *   précédente, dont le `onStop(interrupted=true)` arrive APRÈS le
 *   `requestAudioFocus` de la suivante — il abandonnerait le focus fraîchement
 *   pris. Parade : [currentUtteranceId], seul le callback portant l'id courant
 *   abandonne. [shutdown] abandonne inconditionnellement (abandonner un focus
 *   non tenu est un no-op sans danger).
 * - **File `QUEUE_FLUSH`, slot d'attente unique** : une annonce de chasse est
 *   de l'info positionnelle périssable — une annonce périmée qui attend son
 *   tour est pire qu'une annonce sautée. Pendant l'init TTS (< 1 s en
 *   général), [pendingText] retient le dernier texte : joué à [VoiceStatus.Ready],
 *   remplacé par un bip si le moteur manque.
 * - **Dégradation bip** : GrapheneOS n'embarque aucun moteur TTS
 *   (`onInit(ERROR)` → [VoiceStatus.NoEngine]) ; un moteur sans voix FR donne
 *   [VoiceStatus.NoFrench]. Dans les deux cas chaque [speak] devient un
 *   double bip [ToneGenerator.TONE_PROP_BEEP2] — sémantique dégradée mais le
 *   ducking reste (le duck vient du focus, pas des attributs du son joué).
 *   L'UI propose l'installation de SherpaTTS (voix Piper FR ; eSpeak-NG
 *   marche aussi, RHVoice n'a pas de français) via le hint `voiceStatus` de
 *   `MapScreen`. ToneGenerator est créé par bip et release
 *   600 ms plus tard — pas d'instance native tenue pendant des heures.
 *
 * Risque assumé (pas de watchdog) : un moteur cassé qui n'appelle jamais
 * `onInit` laisse l'état à [VoiceStatus.Initializing] — le pending ne joue
 * jamais, la chasse reste silencieuse mais saine.
 *
 * [onStatus] est invoqué sur main : [VoiceStatus.Initializing] synchrone dans
 * `init`, puis l'état final une fois `onInit` traité.
 */
class HuntVoice(context: Context, private val onStatus: (VoiceStatus) -> Unit) {

    private val handler = Handler(Looper.getMainLooper())
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    private val focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build(),
        )
        .build()

    private var status = VoiceStatus.Initializing
    private var pendingText: String? = null
    private var currentUtteranceId: String? = null
    private var utteranceSeq = 0
    private var activeTone: ToneGenerator? = null
    private var isShutdown = false

    // Le post est load-bearing : sur le chemin d'échec (aucun moteur), le
    // constructeur TextToSpeech dispatch onInit(ERROR) de façon SYNCHRONE —
    // sans repost, NoEngine serait émis avant le Initializing du bloc init
    // (l'initialiseur de propriété s'exécute d'abord) puis écrasé par lui.
    private val tts: TextToSpeech = TextToSpeech(context) { initStatus ->
        handler.post { onTtsInit(initStatus) }
    }

    init {
        onStatus(VoiceStatus.Initializing)
    }

    /** Main thread only. Selon l'état : parle, bipe, ou retient pour l'init. */
    fun speak(text: String) {
        if (isShutdown) return
        when (announceAction(status)) {
            AnnounceAction.Queue -> pendingText = text
            AnnounceAction.Speak -> speakNow(text)
            AnnounceAction.Beep -> beep()
        }
    }

    /**
     * Idempotent, main thread only. Coupe l'annonce en vol, libère le moteur
     * natif et rend le focus — les callbacks tardifs sont neutralisés par
     * [isShutdown].
     */
    fun shutdown() {
        if (isShutdown) return
        isShutdown = true
        pendingText = null
        currentUtteranceId = null
        handler.removeCallbacksAndMessages(null)
        // Le removeCallbacks ci-dessus annule le postDelayed d'un bip en vol :
        // release explicite pour ne pas fuiter l'instance native.
        activeTone?.release()
        activeTone = null
        runCatching {
            tts.stop()
            tts.shutdown()
        }
        audioManager.abandonAudioFocusRequest(focusRequest)
    }

    private fun onTtsInit(initStatus: Int) {
        if (isShutdown) return
        status = if (initStatus == TextToSpeech.SUCCESS) {
            statusFromLanguageResult(tts.setLanguage(Locale.FRENCH))
        } else {
            VoiceStatus.NoEngine
        }
        if (status == VoiceStatus.Ready) {
            tts.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) = Unit
                override fun onDone(utteranceId: String?) = releaseFocusFor(utteranceId)

                @Deprecated("Callback pré-API 21, jamais appelé sur minSdk 26")
                override fun onError(utteranceId: String?) = releaseFocusFor(utteranceId)
                override fun onError(utteranceId: String?, errorCode: Int) = releaseFocusFor(utteranceId)
                override fun onStop(utteranceId: String?, interrupted: Boolean) = releaseFocusFor(utteranceId)
            })
        }
        onStatus(status)
        pendingText?.let { text ->
            pendingText = null
            speak(text)
        }
    }

    private fun speakNow(text: String) {
        if (audioManager.requestAudioFocus(focusRequest) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return
        val id = "hunt-${utteranceSeq++}"
        currentUtteranceId = id
        val queued = tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, id)
        if (queued != TextToSpeech.SUCCESS) {
            currentUtteranceId = null
            audioManager.abandonAudioFocusRequest(focusRequest)
        }
    }

    // Callbacks TTS sur thread arbitraire → repost main. Seul l'id courant
    // rend le focus : le onStop tardif de l'utterance flushée ne doit pas
    // abandonner le focus repris par la suivante (cf. tête de fichier).
    private fun releaseFocusFor(utteranceId: String?) {
        handler.post {
            if (isShutdown || utteranceId != currentUtteranceId) return@post
            currentUtteranceId = null
            audioManager.abandonAudioFocusRequest(focusRequest)
        }
    }

    private fun beep() {
        if (audioManager.requestAudioFocus(focusRequest) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return
        // STREAM_MUSIC assumé : le cas nominal de la chasse audio est musique
        // dans les écouteurs — le bip sort garanti au volume de ce qu'on
        // écoute. (Un STREAM_NOTIFICATION serait plus robuste volume média à
        // zéro, mais peut être coupé pendant que la musique joue — symétrique.)
        val gen = runCatching { ToneGenerator(AudioManager.STREAM_MUSIC, BEEP_VOLUME) }.getOrNull()
        if (gen == null) {
            audioManager.abandonAudioFocusRequest(focusRequest)
            return
        }
        activeTone?.release() // deux bips rapprochés : l'ancien est déjà fini (~375 ms)
        activeTone = gen
        gen.startTone(ToneGenerator.TONE_PROP_BEEP2)
        handler.postDelayed({
            gen.release()
            // Même parade que currentUtteranceId : si un second bip a repris
            // le focus entre-temps, seul le plus récent le rend.
            if (activeTone === gen) {
                activeTone = null
                audioManager.abandonAudioFocusRequest(focusRequest)
            }
        }, BEEP_RELEASE_MS)
    }

    private companion object {
        const val BEEP_VOLUME = 80 // sur 100
        const val BEEP_RELEASE_MS = 600L // TONE_PROP_BEEP2 dure ~375 ms
    }
}
