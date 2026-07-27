package app.arbre.hunt

/**
 * État du moteur voix de la chasse audio, remonté du service vers l'UI via
 * `HuntSession.voiceStatus`. [NoEngine] et [NoFrench] dégradent tous deux vers
 * le bip mais restent distincts : le hint UI diffère (installer un moteur vs
 * installer une voix française).
 *
 * Fichier volontairement sans import Android : c'est le noyau décisionnel pur
 * du moteur voix, testé en JVM (`VoiceStatusTest`).
 */
enum class VoiceStatus {
    /** Init TTS en vol — les annonces s'accumulent dans le slot d'attente. */
    Initializing,

    /** Moteur présent, voix française disponible. */
    Ready,

    /** Aucun moteur TTS sur le device (GrapheneOS nu) — fallback bip. */
    NoEngine,

    /** Moteur présent mais sans voix française — fallback bip. */
    NoFrench,
}

/** Ce que [HuntVoice.speak] doit faire d'un texte selon l'état courant. */
internal enum class AnnounceAction { Speak, Beep, Queue }

/**
 * Interprète le retour brut de `TextToSpeech.setLanguage(...)`. Les constantes
 * sont figées depuis API 1 : `LANG_MISSING_DATA` = -1, `LANG_NOT_SUPPORTED`
 * = -2, disponibilités ≥ 0 (`LANG_AVAILABLE`, `LANG_COUNTRY_AVAILABLE`,
 * `LANG_COUNTRY_VAR_AVAILABLE`).
 */
internal fun statusFromLanguageResult(langResult: Int): VoiceStatus =
    if (langResult >= 0) VoiceStatus.Ready else VoiceStatus.NoFrench

internal fun announceAction(status: VoiceStatus): AnnounceAction = when (status) {
    VoiceStatus.Initializing -> AnnounceAction.Queue
    VoiceStatus.Ready -> AnnounceAction.Speak
    VoiceStatus.NoEngine, VoiceStatus.NoFrench -> AnnounceAction.Beep
}
