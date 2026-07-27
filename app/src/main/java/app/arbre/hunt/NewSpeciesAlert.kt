package app.arbre.hunt

/**
 * Alerte « espèce nouvelle en chemin » (item 6 du cycle Écho) — décide si un
 * arbre d'espèce jamais capturée croisé pendant la chasse mérite une annonce
 * vocale one-shot. Fichier volontairement sans import Android : noyau
 * décisionnel pur testé en JVM, même doctrine que [stepMilestones] ; l'enveloppe
 * Android (bbox Room throttlée, calcul des distances, arbitrage voix, toggle)
 * vit dans [HuntAudioService].
 *
 * Doctrine produit : l'alerte est **opportuniste et éphémère** — elle ne vit
 * que pendant la chasse audio, ne dirige jamais vers une espèce (pas de
 * distance suivie, pas de cible), et se contente de signaler ce qu'on croise.
 * C'est ce qui la rend compatible avec les refus « Espèces manquantes » /
 * « closest never-captured » du BACKLOG : ni directive, ni permanente.
 * Et comme le guidage remarquable, elle est **no-spoil** : la voix signale
 * qu'une espèce nouvelle est à portée sans jamais la nommer (parité avec
 * l'info écran) — découvrir laquelle, c'est s'approcher et regarder.
 *
 * Garde-fous, dans l'ordre d'évaluation (chaque refus rend l'état inchangé —
 * une annonce bloquée est retentée au tick suivant, jamais mise en file) :
 * - **Priorité au guidage** : silence pendant [NEW_SPECIES_GUIDANCE_GAP_MS]
 *   après toute annonce de jalon. Le guidage estampille `lastSpokenAtMs = nowMs`
 *   quand il parle : gap nul ⇒ jamais deux `speak` dans le même tick
 *   ([HuntVoice] est en QUEUE_FLUSH, la seconde couperait la première), en plus
 *   du if/else côté service. La priorité est **bidirectionnelle** : le service
 *   ré-estampille aussi `lastSpokenAtMs` après une alerte, sinon un jalon
 *   throttlé en attente (ou le rappel 3 min) partirait au tick suivant et
 *   couperait l'alerte pile sur le nom de l'espèce.
 * - **Cooldown global** [NEW_SPECIES_COOLDOWN_MS] entre deux alertes espèce :
 *   un alignement d'espèces nouvelles ne mitraille pas.
 * - **One-shot par espèce et par session** ([NewSpeciesAlertState.announcedSpecies],
 *   champ du service : meurt avec l'instance, reset automatique — le toggle
 *   OFF/ON ne le vide donc jamais, ré-activer ne rejoue pas les espèces déjà
 *   annoncées).
 *
 * Le toggle utilisateur (`NewSpeciesAlertStore`) et les gardes de qualité du
 * fix GPS vivent côté service, en amont de tout IO — pas ici. Idem pour les
 * filtres d'éligibilité (non-remarquable, `isActive`), appliqués à la
 * construction du cache bbox : ils dépendent de `SpeciesIndex` et du SQL,
 * pas d'une décision par tick.
 *
 * L'horloge (`nowMs`) est injectée par l'appelant (monotone,
 * `SystemClock.elapsedRealtime()` côté service).
 */

/** Arbre proche éligible — distance pré-calculée côté service (`Location.distanceBetween`). */
internal data class NewSpeciesCandidate(
    val speciesIndex: Int,
    val distanceM: Float,
)

internal data class NewSpeciesAlertState(
    /** Espèces déjà annoncées cette session — one-shot par espèce. */
    val announcedSpecies: Set<Int> = emptySet(),
    val lastAlertAtMs: Long? = null,
)

internal data class NewSpeciesAnnouncement(
    val speciesIndex: Int,
    val distanceM: Float,
)

internal data class NewSpeciesAlertStep(
    val state: NewSpeciesAlertState,
    val announcement: NewSpeciesAnnouncement?,
)

/** Rayon d'annonce — « on passe à côté », pas « il y en a un dans le quartier ». */
internal const val NEW_SPECIES_RADIUS_M = 40f

/** Cooldown global entre deux alertes espèce, quelle que soit l'espèce. */
internal const val NEW_SPECIES_COOLDOWN_MS = 60_000L

/**
 * Silence exigé après une annonce de guidage. Même valeur que
 * [SHORT_MIN_GAP_MS] mais constante dédiée : la dérogation du guidage peut
 * évoluer sans changer silencieusement la garde de l'alerte.
 */
internal const val NEW_SPECIES_GUIDANCE_GAP_MS = 3_000L

/** Un tick de l'alerte : nouvel état + annonce éventuelle. */
internal fun stepNewSpeciesAlert(
    state: NewSpeciesAlertState,
    candidates: List<NewSpeciesCandidate>,
    capturedSpecies: Set<Int>,
    /** `milestoneState.lastSpokenAtMs` APRÈS le [stepMilestones] du même tick. */
    lastGuidanceSpokenAtMs: Long?,
    nowMs: Long,
): NewSpeciesAlertStep {
    if (lastGuidanceSpokenAtMs != null && nowMs - lastGuidanceSpokenAtMs < NEW_SPECIES_GUIDANCE_GAP_MS) {
        return NewSpeciesAlertStep(state, null)
    }
    if (state.lastAlertAtMs != null && nowMs - state.lastAlertAtMs < NEW_SPECIES_COOLDOWN_MS) {
        return NewSpeciesAlertStep(state, null)
    }
    val pick = candidates
        .filter {
            it.distanceM <= NEW_SPECIES_RADIUS_M &&
                it.speciesIndex !in capturedSpecies &&
                it.speciesIndex !in state.announcedSpecies
        }
        .minByOrNull { it.distanceM }
        ?: return NewSpeciesAlertStep(state, null)
    return NewSpeciesAlertStep(
        state.copy(
            announcedSpecies = state.announcedSpecies + pick.speciesIndex,
            lastAlertAtMs = nowMs,
        ),
        NewSpeciesAnnouncement(pick.speciesIndex, pick.distanceM),
    )
}

// No-spoil : jamais de nom d'espèce (parité info écran, cf. doctrine en tête).
internal fun formatNewSpeciesAnnouncement(a: NewSpeciesAnnouncement): String =
    "Espèce nouvelle à ${formatDistanceSpoken(a.distanceM)}."
