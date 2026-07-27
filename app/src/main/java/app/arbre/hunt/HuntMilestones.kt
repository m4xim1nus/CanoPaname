package app.arbre.hunt

import kotlin.math.roundToInt

/**
 * Machine à jalons de la chasse audio — décide quoi annoncer à partir de
 * lectures successives (cible, distance, cap). Fichier volontairement sans
 * import Android : c'est le noyau décisionnel pur du guidage vocal, testé en
 * JVM (`Location.distanceBetween` est un no-op sous `isReturnDefaultValues`) ;
 * l'enveloppe Android vit dans [HuntAudioService].
 *
 * Doctrine anti-spam (une annonce de chasse est de l'info positionnelle
 * périssable, cf. tête de [HuntVoice]) :
 * - **Zones à hystérésis entrée/sortie** ([MilestoneZone]) : franchir un seuil
 *   d'entrée en approche annonce le palier ; le ré-armement exige de ressortir
 *   au-delà du seuil de sortie (~+20-30 %) — un fix GPS qui oscille autour
 *   d'un seuil n'annonce qu'une fois. La descente est immédiate et saute les
 *   zones intermédiaires (on annonce la zone où on EST) ; la remontée est
 *   silencieuse, elle ne fait que ré-armer.
 * - **Hystérésis d'identité de cible** ([clearlyCloser]) : le critère est
 *   pur et testé ici, mais appliqué en amont par `computeStickyReadout`
 *   (`HuntReadout.kt`) — la cible annoncée garde la main tant qu'une autre
 *   n'est pas nettement plus proche (marge `max(40 m, 15 %)`), la machine ne
 *   voit donc jamais le flip-flop du `minBy` nu entre remarquables quasi
 *   équidistants, et distance/bearing restent ceux de la cible tenue.
 * - **Throttle global** [GLOBAL_MIN_GAP_MS] entre deux annonces quelconques ;
 *   dérogent ([SHORT_MIN_GAP_MS]) : « tu y es », la première acquisition de
 *   cible, et la relance après capture de la cible — trois événements discrets
 *   d'origine utilisateur, pas du bruit positionnel. Une annonce throttlée ne
 *   mute pas l'état : le tick suivant (~500 ms) retente avec des données
 *   fraîches — jamais de file.
 * - **Rappel périodique** [REMINDER_GAP_MS] : borne haute du silence quand
 *   une cible est tenue — au-delà de 3 min sans annonce, la distance et la
 *   direction courantes sont ré-annoncées (sauf en zone d'arrivée).
 * - **Direction hybride** ([directionFor]) : relative au cap de course quand
 *   le fix en porte un et que la vitesse est crédible, cardinale sinon,
 *   aucune sous [DIRECTION_MIN_DISTANCE_M] (le bearing GPS y est du bruit pur,
 *   même argument que l'hystérésis du blip radar).
 * - **La voix ne spoile jamais** : aucune annonce ne nomme l'espèce —
 *   « Arbre remarquable à… », que le mode radar obscurci soit actif ou non.
 *
 * L'horloge ([stepMilestones] `nowMs`) est injectée par l'appelant
 * (monotone, `SystemClock.elapsedRealtime()` côté service).
 */

/** Entrée d'un tick — primitives pures, traduites de `HuntReadout` + `Location` par le service. */
internal sealed interface MilestoneReading {
    /** [afterCapture] vrai = la complétion résulte d'une capture de la cible annoncée. */
    data class AllDiscovered(val afterCapture: Boolean = false) : MilestoneReading
    data class Target(
        val targetId: Long,
        val distanceM: Float,
        /** Bearing géographique vers la cible, 0-360 (0 = nord), comme `HuntReadout.Locked`. */
        val bearingToTargetDeg: Float,
        /** Cap de course (`Location.bearing`) si `hasBearing()`, sinon null. */
        val courseDeg: Float?,
        /** Vitesse (`Location.speed`) si `hasSpeed()`, sinon null. */
        val speedMps: Float?,
        /**
         * La cible annoncée précédente vient d'être capturée (calculé par le
         * service : `announcedTargetId ∈ capturedIds`). Sur un changement d'id,
         * distingue la relance post-capture (« Bien joué… », dérogation courte)
         * du switch naturel (« Nouvelle cible… », throttle global).
         */
        val previousTargetCaptured: Boolean = false,
    ) : MilestoneReading
}

/**
 * Paliers d'approche, du plus proche au plus lointain. [entryM] = seuil
 * d'entrée en approche, [exitM] = seuil de sortie (ré-armement). « Tu y es »
 * à 50 m et pas aux 10 m visuels du panel (choix produit) : à 50 m l'arbre
 * est en vue et l'annonce arrive sereinement, hors du bruit GPS de proximité
 * (précision urbaine 5-15 m + canopée, un seuil serré peut ne jamais se
 * franchir en fix).
 */
internal enum class MilestoneZone(val entryM: Float, val exitM: Float) {
    ARRIVED(50f, 80f),
    M100(100f, 130f),
    M250(250f, 300f),
    M500(500f, 600f),
    KM1(1_000f, 1_200f),
    FAR(Float.MAX_VALUE, Float.MAX_VALUE),
}

/** Zone brute d'une distance (seuils d'entrée, sans hystérésis). NaN tombe en FAR. */
internal fun zoneOf(distanceM: Float): MilestoneZone =
    MilestoneZone.entries.firstOrNull { distanceM <= it.entryM } ?: MilestoneZone.FAR

/**
 * Zone après hystérésis : descente immédiate (zone brute plus proche que la
 * courante — on la prend, même en sautant des seuils) ; montée par seuils de
 * sortie, en cascade (tant que `d > exitM` on remonte d'une zone).
 */
internal fun zoneAfter(current: MilestoneZone, distanceM: Float): MilestoneZone {
    val candidate = zoneOf(distanceM)
    if (candidate.ordinal < current.ordinal) return candidate
    var zone = current
    while (zone != MilestoneZone.FAR && distanceM > zone.exitM) {
        zone = MilestoneZone.entries[zone.ordinal + 1]
    }
    return zone
}

internal data class MilestoneState(
    val launched: Boolean = false,
    val announcedTargetId: Long? = null,
    /** Zone courante pour la cible annoncée ; toujours posée avec [announcedTargetId]. */
    val zone: MilestoneZone? = null,
    val lastSpokenAtMs: Long? = null,
    val allDiscoveredAnnounced: Boolean = false,
)

internal sealed interface Announcement {
    /** Lancement de la chasse. [distanceM] null = pas encore de fix. */
    data class Launch(val distanceM: Float?, val direction: Direction?) : Announcement

    /**
     * La cible change d'identité. [isSwitch] faux = première acquisition
     * (lancement sans fix, le fix arrive après) ; vrai = un autre remarquable
     * est devenu plus proche. [afterCapture] vrai = le changement vient d'une
     * capture de la cible annoncée (la ré-émission Room de
     * `capturedRemarquableIds` traverse ce chemin) : la phrase acquitte la
     * capture avant de relancer.
     */
    data class TargetAcquired(
        val distanceM: Float,
        val direction: Direction?,
        val isSwitch: Boolean,
        val afterCapture: Boolean = false,
    ) : Announcement

    data class Milestone(val distanceM: Float, val direction: Direction?) : Announcement
    data object Arrived : Announcement

    /** [afterCapture] vrai = complétion par capture de la cible annoncée : la phrase l'acquitte. */
    data class AllDiscovered(val afterCapture: Boolean = false) : Announcement
}

internal data class MilestoneStep(val state: MilestoneState, val announcement: Announcement?)

/** Délai minimal entre deux annonces quelconques. À ~3 m/s, 500 → 250 m se court en ~80 s : ne mord que sur les sauts GPS et flip-flops de cible. */
internal const val GLOBAL_MIN_GAP_MS = 12_000L

/** Dérogation courte : « tu y es », la première acquisition de cible et la relance post-capture — événements discrets dont l'info ne doit pas attendre 12 s. */
internal const val SHORT_MIN_GAP_MS = 3_000L

/**
 * Rappel périodique : silence maximal quand une cible est tenue. Courir
 * longtemps entre deux paliers (ex. boucle à 600-900 m de la cible, aucun
 * seuil franchi) resterait muet indéfiniment sans lui. Pas de rappel en zone
 * d'arrivée (< 50 m : l'utilisateur est sur l'arbre, le rituel photo est en
 * cours) ni sans fix frais (le collect ne tick plus, distance périmée).
 */
internal const val REMINDER_GAP_MS = 180_000L

/** Marge minimale de l'hystérésis d'identité de cible. */
internal const val TARGET_SWITCH_MIN_MARGIN_M = 40f

/** Part de la distance de la cible en place exigée en plus de la marge minimale. */
internal const val TARGET_SWITCH_MARGIN_FRAC = 0.15f

/**
 * Hystérésis d'identité : une nouvelle cible ne prend la main que si elle est
 * **nettement** plus proche que celle déjà annoncée — marge
 * `max(40 m, 15 %)`. `incumbentDistanceM` null (cible en place capturée ou
 * disparue) = bascule directe. Appelée par `computeStickyReadout`
 * (`HuntReadout.kt`), qui porte la partie Android de la collance.
 */
internal fun clearlyCloser(newDistanceM: Float, incumbentDistanceM: Float?): Boolean =
    incumbentDistanceM == null ||
        newDistanceM < incumbentDistanceM -
        maxOf(TARGET_SWITCH_MIN_MARGIN_M, incumbentDistanceM * TARGET_SWITCH_MARGIN_FRAC)

/** Un tick de la machine : nouvel état + annonce éventuelle. */
internal fun stepMilestones(
    state: MilestoneState,
    reading: MilestoneReading?,
    nowMs: Long,
): MilestoneStep = when (reading) {
    null ->
        if (!state.launched) {
            MilestoneStep(
                state.copy(launched = true, lastSpokenAtMs = nowMs),
                Announcement.Launch(distanceM = null, direction = null),
            )
        } else {
            MilestoneStep(state, null)
        }
    is MilestoneReading.AllDiscovered ->
        // One-shot hors throttle — couvre aussi le lancement quand tout est
        // déjà découvert. announcedTargetId (et sa zone) est purgé : il ne
        // doit jamais désigner un arbre capturé, sinon une cible revenue en
        // lice après suppression d'une capture serait acquittée d'un faux
        // « Bien joué » (previousTargetCaptured est calculé sur cet id côté
        // service).
        if (!state.allDiscoveredAnnounced) {
            MilestoneStep(
                state.copy(
                    launched = true,
                    announcedTargetId = null,
                    zone = null,
                    allDiscoveredAnnounced = true,
                    lastSpokenAtMs = nowMs,
                ),
                Announcement.AllDiscovered(reading.afterCapture),
            )
        } else {
            MilestoneStep(state, null)
        }
    is MilestoneReading.Target -> stepTarget(state, reading, nowMs)
}

private fun stepTarget(state: MilestoneState, t: MilestoneReading.Target, nowMs: Long): MilestoneStep {
    // Une cible en lice alors que « tous découverts » a été annoncé = une
    // capture de remarquable a été supprimée : ré-arme l'annonce pour la
    // prochaine complétion.
    val armed = if (state.allDiscoveredAnnounced) state.copy(allDiscoveredAnnounced = false) else state
    val direction = directionFor(t.bearingToTargetDeg, t.courseDeg, t.speedMps, t.distanceM)
    if (!armed.launched) {
        // Le Launch porte la distance réelle et initialise la zone : pas de
        // palier doublonné juste après, ni de « tu y es » si on démarre dessus.
        return MilestoneStep(
            armed.copy(
                launched = true,
                announcedTargetId = t.targetId,
                zone = zoneOf(t.distanceM),
                lastSpokenAtMs = nowMs,
            ),
            Announcement.Launch(t.distanceM, direction),
        )
    }
    if (t.targetId != armed.announcedTargetId) {
        // L'hystérésis d'identité vit en amont (computeStickyReadout) : ici
        // un id nouveau est une bascule déjà validée.
        val isSwitch = armed.announcedTargetId != null
        val afterCapture = isSwitch && t.previousTargetCaptured
        val gap = if (isSwitch && !afterCapture) GLOBAL_MIN_GAP_MS else SHORT_MIN_GAP_MS
        return if (canSpeak(armed, nowMs, gap)) {
            MilestoneStep(
                armed.copy(announcedTargetId = t.targetId, zone = zoneOf(t.distanceM), lastSpokenAtMs = nowMs),
                Announcement.TargetAcquired(t.distanceM, direction, isSwitch, afterCapture),
            )
        } else {
            MilestoneStep(armed, null)
        }
    }
    return stepApproach(armed, t.distanceM, direction, nowMs)
}

/** Progression des paliers pour la cible annoncée, à [distanceM] d'elle. */
private fun stepApproach(
    state: MilestoneState,
    distanceM: Float,
    direction: Direction?,
    nowMs: Long,
): MilestoneStep {
    val current = state.zone
        ?: return MilestoneStep(state.copy(zone = zoneOf(distanceM)), null) // défensif, invariant non tenu
    val newZone = zoneAfter(current, distanceM)
    if (newZone.ordinal < current.ordinal) {
        // Plus proche : la zone n'avance que si l'annonce part — un palier
        // throttlé est retenté au tick suivant, jamais perdu.
        return if (newZone == MilestoneZone.ARRIVED) {
            if (canSpeak(state, nowMs, SHORT_MIN_GAP_MS)) {
                MilestoneStep(state.copy(zone = newZone, lastSpokenAtMs = nowMs), Announcement.Arrived)
            } else {
                MilestoneStep(state, null)
            }
        } else if (canSpeak(state, nowMs, GLOBAL_MIN_GAP_MS)) {
            MilestoneStep(
                state.copy(zone = newZone, lastSpokenAtMs = nowMs),
                Announcement.Milestone(distanceM, direction),
            )
        } else {
            MilestoneStep(state, null)
        }
    }
    // Pas de palier à annoncer : ré-armement silencieux éventuel (plus
    // lointaine), puis rappel périodique si le silence dure.
    val rearmed = if (newZone.ordinal > current.ordinal) state.copy(zone = newZone) else state
    val lastSpoken = rearmed.lastSpokenAtMs
    if (newZone != MilestoneZone.ARRIVED && lastSpoken != null && nowMs - lastSpoken >= REMINDER_GAP_MS) {
        return MilestoneStep(
            rearmed.copy(lastSpokenAtMs = nowMs),
            Announcement.Milestone(distanceM, direction),
        )
    }
    return MilestoneStep(rearmed, null)
}

private fun canSpeak(state: MilestoneState, nowMs: Long, gapMs: Long): Boolean =
    state.lastSpokenAtMs == null || nowMs - state.lastSpokenAtMs >= gapMs

// ---------------------------------------------------------------------------
// Direction
// ---------------------------------------------------------------------------

/** Sous ce seuil de vitesse, le cap GPS n'est pas crédible (marche rapide ~1,4 m/s, course ~3). */
internal const val RELATIVE_MIN_SPEED_MPS = 1.0f

/** Sous cette distance, aucune direction : le bearing GPS y est du bruit pur (cf. `DIRECTION_HIDE_M` du radar). */
internal const val DIRECTION_MIN_DISTANCE_M = 25f

internal enum class CardinalPoint(val label: String) {
    NORD("au nord"),
    NORD_EST("au nord-est"),
    EST("à l'est"),
    SUD_EST("au sud-est"),
    SUD("au sud"),
    SUD_OUEST("au sud-ouest"),
    OUEST("à l'ouest"),
    NORD_OUEST("au nord-ouest"),
}

internal enum class RelativeSector(val label: String) {
    DEVANT("devant toi"),
    DEVANT_DROITE("devant, sur ta droite"),
    DROITE("sur ta droite"),
    DERRIERE_DROITE("derrière, sur ta droite"),
    DERRIERE("derrière toi"),
    DERRIERE_GAUCHE("derrière, sur ta gauche"),
    GAUCHE("sur ta gauche"),
    DEVANT_GAUCHE("devant, sur ta gauche"),
}

internal sealed interface Direction {
    data class Cardinal(val point: CardinalPoint) : Direction
    data class Relative(val sector: RelativeSector) : Direction
}

/**
 * Direction hybride : relative au cap de course quand il est disponible et
 * crédible, cardinale sinon, aucune à courte distance.
 */
internal fun directionFor(
    bearingToTargetDeg: Float,
    courseDeg: Float?,
    speedMps: Float?,
    distanceM: Float,
): Direction? = when {
    distanceM < DIRECTION_MIN_DISTANCE_M -> null
    courseDeg != null && speedMps != null && speedMps >= RELATIVE_MIN_SPEED_MPS ->
        Direction.Relative(RelativeSector.entries[sectorIndex(bearingToTargetDeg - courseDeg)])
    else -> Direction.Cardinal(CardinalPoint.entries[sectorIndex(bearingToTargetDeg)])
}

/** Index 0-7 du secteur de 45° contenant [deg], secteurs centrés (0 = ±22,5°). */
private fun sectorIndex(deg: Float): Int =
    ((deg + 22.5f).mod(360f) / 45f).toInt().coerceIn(0, 7)

// ---------------------------------------------------------------------------
// Formulation FR
// ---------------------------------------------------------------------------

/**
 * Granularité orale, distincte du `roundByBand` d'affichage du panel :
 * < 100 m → arrondi 10 m ; < 1 km → arrondi 50 m ; au-delà → arrondi 100 m en
 * kilomètres (« un kilomètre », « 1,4 kilomètre », « 2 kilomètres » — le TTS
 * FR lit « un virgule quatre », usage des apps de navigation).
 */
internal fun formatDistanceSpoken(distanceM: Float): String {
    // roundToInt lève sur NaN — un fix aberrant doit dégrader la phrase, pas
    // tuer la boucle de guidage.
    if (!distanceM.isFinite()) return "distance inconnue"
    if (distanceM < 100f) {
        return "${((distanceM / 10f).roundToInt() * 10).coerceAtLeast(10)} mètres"
    }
    val fifty = (distanceM / 50f).roundToInt() * 50
    if (fifty < 1_000) return "$fifty mètres"
    val hundreds = (distanceM / 100f).roundToInt().coerceAtLeast(10)
    val km = hundreds / 10
    val tenth = hundreds % 10
    return when {
        km == 1 && tenth == 0 -> "un kilomètre"
        tenth == 0 -> "$km kilomètres"
        km >= 2 -> "$km,$tenth kilomètres"
        else -> "$km,$tenth kilomètre"
    }
}

internal fun formatAnnouncement(a: Announcement): String = when (a) {
    is Announcement.Launch ->
        if (a.distanceM == null) {
            "Chasse lancée. En attente du signal GPS."
        } else {
            "Chasse lancée. ${targetPhrase(a.distanceM, a.direction)}"
        }
    is Announcement.TargetAcquired -> when {
        // Majuscule interne sans effet : texte parlé, jamais affiché.
        a.afterCapture -> "Bien joué, arbre capturé ! Nouvelle cible : ${targetPhrase(a.distanceM, a.direction)}"
        a.isSwitch -> "Nouvelle cible. ${targetPhrase(a.distanceM, a.direction)}"
        else -> targetPhrase(a.distanceM, a.direction)
    }
    is Announcement.Milestone -> targetPhrase(a.distanceM, a.direction)
    Announcement.Arrived -> "Tu y es ! L'arbre remarquable est tout proche."
    is Announcement.AllDiscovered ->
        // Une seule phrase fusionnée : HuntVoice est en QUEUE_FLUSH, deux
        // annonces successives se couperaient.
        if (a.afterCapture) {
            "Bien joué, arbre capturé ! Tous les arbres remarquables sont découverts. Bravo !"
        } else {
            "Tous les arbres remarquables sont découverts. Bravo !"
        }
}

private fun targetPhrase(distanceM: Float, direction: Direction?): String {
    val suffix = when (direction) {
        null -> ""
        is Direction.Cardinal -> ", ${direction.point.label}"
        is Direction.Relative -> ", ${direction.sector.label}"
    }
    return "Arbre remarquable à ${formatDistanceSpoken(distanceM)}$suffix."
}
