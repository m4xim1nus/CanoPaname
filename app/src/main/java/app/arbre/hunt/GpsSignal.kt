package app.arbre.hunt

/**
 * Décisions pures de robustesse de la chasse audio, testées en JVM :
 * annoncer la perte et le retour du signal GPS, et relancer le guidage après
 * une erreur. L'enveloppe Android vit dans [HuntAudioService].
 *
 * Un GPS muet fige la dernière position : la machine à jalons se tait, et le
 * silence passerait pour « rien à signaler ». Anti-bavardage : une perte n'est
 * annoncée qu'après [GPS_LOST_AFTER_MS] sans position exploitable et au plus
 * une fois par [GPS_LOST_MIN_GAP_MS] (tunnels, canopée dense) ; le retour n'est
 * annoncé que si la perte l'a été.
 */
internal data class GpsSignalState(
    val lossAnnounced: Boolean = false,
    val lastLossSpokenAtMs: Long? = null,
)

internal enum class GpsSignalChange(val spoken: String) {
    /** Couvre aussi un signal présent mais trop imprécis pour guider. */
    LOST("Plus de signal GPS fiable, guidage en pause."),
    BACK("Signal GPS retrouvé."),
}

internal data class GpsSignalStep(val state: GpsSignalState, val change: GpsSignalChange?)

internal const val GPS_LOST_AFTER_MS = 30_000L

/** Aligné sur le rappel périodique : pas plus de paroles sans GPS qu'avec. */
internal const val GPS_LOST_MIN_GAP_MS = REMINDER_GAP_MS

/**
 * [usableFixAgeMs] : âge de la dernière position assez précise pour guider ;
 * `null` = rien à surveiller (aucune cible tenue, ou premier fix encore attendu
 * — « Chasse lancée. En attente du signal GPS. » l'a déjà dit).
 */
internal fun stepGpsSignal(state: GpsSignalState, usableFixAgeMs: Long?, nowMs: Long): GpsSignalStep {
    if (usableFixAgeMs == null) return GpsSignalStep(state, null)
    val lost = usableFixAgeMs > GPS_LOST_AFTER_MS
    val mayAnnounceLoss = state.lastLossSpokenAtMs == null ||
        nowMs - state.lastLossSpokenAtMs >= GPS_LOST_MIN_GAP_MS
    return when {
        lost && !state.lossAnnounced && mayAnnounceLoss ->
            GpsSignalStep(GpsSignalState(lossAnnounced = true, lastLossSpokenAtMs = nowMs), GpsSignalChange.LOST)
        !lost && state.lossAnnounced ->
            GpsSignalStep(state.copy(lossAnnounced = false), GpsSignalChange.BACK)
        else -> GpsSignalStep(state, null)
    }
}

/**
 * Un seul `speak` par tick ([HuntVoice] est en QUEUE_FLUSH, deux se couperaient) :
 * le retour du signal précède l'annonce de guidage, la perte la suit.
 */
internal fun spokenTick(signal: GpsSignalChange?, guidance: String?): String? {
    val parts = if (signal == GpsSignalChange.BACK) {
        listOfNotNull(signal.spoken, guidance)
    } else {
        listOfNotNull(guidance, signal?.spoken)
    }
    return parts.takeIf { it.isNotEmpty() }?.joinToString(" ")
}

// ---------------------------------------------------------------------------
// Relance du guidage après une erreur
// ---------------------------------------------------------------------------

internal data class GuidanceFailures(val count: Int = 0, val lastAtMs: Long? = null)

/** [retryDelayMs] `null` = abandon, à dire à voix haute avant d'arrêter la chasse. */
internal data class GuidanceRestart(val failures: GuidanceFailures, val retryDelayMs: Long?)

internal const val GUIDANCE_RETRY_DELAY_MS = 2_000L
internal const val GUIDANCE_MAX_FAILURES = 3

/** Guidage resté debout ce temps-là : l'erreur suivante repart de zéro. */
internal const val GUIDANCE_STABLE_MS = 60_000L

internal fun onGuidanceFailure(failures: GuidanceFailures, nowMs: Long): GuidanceRestart {
    val stableSinceLast = failures.lastAtMs == null || nowMs - failures.lastAtMs >= GUIDANCE_STABLE_MS
    val next = GuidanceFailures(count = if (stableSinceLast) 1 else failures.count + 1, lastAtMs = nowMs)
    return GuidanceRestart(next, GUIDANCE_RETRY_DELAY_MS.takeIf { next.count < GUIDANCE_MAX_FAILURES })
}

internal const val GUIDANCE_ABANDONED_SPOKEN = "Le guidage audio a rencontré un problème, il s'arrête."

/**
 * Durée de silence du GPS affichée dans la notification. En minutes au-delà d'une
 * minute : à la seconde, le texte changerait à chaque tick et la notification
 * serait repostée sans fin.
 */
internal fun formatSilence(seconds: Long): String =
    if (seconds < 60) "${seconds / 10 * 10} s" else "${seconds / 60} min"
