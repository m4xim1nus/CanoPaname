package app.arbre.hunt

import android.location.Location
import app.arbre.data.Arbre

/**
 * Lecture partagée du mode chasse : le radar (`HuntPanel`) et la machine à
 * jalons ([HuntAudioService]) sont deux consommateurs indépendants, chacun à
 * son rythme (sweep 5 s côté panel, collect GPS ~500 ms côté service) — ils
 * ne se parlent pas. Deux variantes coexistent :
 *
 * - [computeReadout], **dynamique pure** (le remarquable non capturé le plus
 *   proche gagne à chaque tick, aucun verrouillage) — le radar : un blip qui
 *   saute entre deux candidats est sans conséquence visuelle.
 * - [computeStickyReadout], **collante** — le guidage vocal : la cible
 *   annoncée garde la main tant qu'une autre n'est pas nettement plus proche,
 *   sinon le bruit GPS ferait flip-flopper les annonces entre remarquables
 *   quasi équidistants.
 */
internal sealed interface HuntReadout {
    /** Liste des remarquables pas encore chargée. */
    data object Loading : HuntReadout
    /** Plus aucun remarquable à découvrir. */
    data object AllDiscovered : HuntReadout
    /** On a une cible candidate mais pas de fix GPS exploitable. */
    data class NoFix(val target: Arbre) : HuntReadout
    /** Cible verrouillée + distance en mètres + bearing géographique 0-360 (0 = nord). */
    data class Locked(val target: Arbre, val distanceM: Float, val bearingDeg: Float) : HuntReadout
}

/**
 * Variante collante de [computeReadout] pour le guidage vocal : la cible déjà
 * annoncée ([stickyTargetId]) garde la main tant qu'elle est en lice et
 * qu'aucune autre n'est **nettement** plus proche ([clearlyCloser]) — le
 * `minBy` nu flip-flopperait au bruit GPS entre remarquables quasi
 * équidistants (61 paires du dataset sont à moins de 40 m l'une de l'autre),
 * et une hystérésis posée plus bas rendrait direction et notification
 * incohérentes avec la voix. Le radar du panel garde la lecture dynamique
 * pure (divergence visuelle du blip ≤ un sweep, sans conséquence).
 */
internal fun computeStickyReadout(
    remarquables: List<Arbre>?,
    capturedIds: Set<Long>,
    loc: Location?,
    stickyTargetId: Long?,
): HuntReadout {
    val raw = computeReadout(remarquables, capturedIds, loc)
    if (raw !is HuntReadout.Locked || loc == null) return raw
    if (stickyTargetId == null || stickyTargetId == raw.target.id || stickyTargetId in capturedIds) return raw
    val incumbent = remarquables?.firstOrNull { it.id == stickyTargetId } ?: return raw
    val results = FloatArray(2)
    Location.distanceBetween(loc.latitude, loc.longitude, incumbent.latitude, incumbent.longitude, results)
    if (clearlyCloser(raw.distanceM, incumbentDistanceM = results[0])) return raw
    return HuntReadout.Locked(incumbent, results[0], (results[1] + 360f) % 360f)
}

internal fun computeReadout(
    remarquables: List<Arbre>?,
    capturedIds: Set<Long>,
    loc: Location?,
): HuntReadout {
    if (remarquables == null) return HuntReadout.Loading
    val candidates = remarquables.filterNot { it.id in capturedIds }
    if (candidates.isEmpty()) return HuntReadout.AllDiscovered
    if (loc == null) return HuntReadout.NoFix(candidates.first())
    // results[1] = initial bearing (±180), rempli gratuitement par le même appel.
    val results = FloatArray(2)
    val (nearest, dist, bearing) = candidates.map { rem ->
        Location.distanceBetween(loc.latitude, loc.longitude, rem.latitude, rem.longitude, results)
        Triple(rem, results[0], results[1])
    }.minBy { it.second }
    return HuntReadout.Locked(nearest, dist, (bearing + 360f) % 360f)
}
