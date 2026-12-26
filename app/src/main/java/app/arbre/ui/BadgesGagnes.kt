package app.arbre.ui

import android.content.Context
import android.widget.Toast
import app.arbre.ArbresApp
import app.arbre.data.BadgeDef
import app.arbre.data.CaptureEvent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/** Hors main : le premier accès à `badgeRepository` lit des assets. */
private suspend fun ArbresApp.badgesAcquis(): Map<BadgeDef, Long> = withContext(Dispatchers.Default) {
    badgeRepository.badges(onboardingStore.variantesPresentees).first()
        .mapNotNull { badge -> badge.unlockedAt?.let { badge.def to it } }
        .toMap()
}

/** Les badges que cette photo vient de faire gagner : un badge porte la date de sa photo. */
internal suspend fun ArbresApp.badgesGagnesPar(event: CaptureEvent): List<BadgeDef> =
    badgesAcquis().filterValues { it == event.timestamp }.keys.toList()

/** Exécute [action] (des étiquettes de saison), puis annonce les badges qu'elle fait gagner. */
internal suspend fun ArbresApp.enAnnoncantLesBadges(action: suspend () -> Unit) {
    val avant = badgesAcquis().keys
    action()
    val gagnes = badgesAcquis().keys - avant
    withContext(Dispatchers.Main) { annoncerBadges(this@enAnnoncantLesBadges, gagnes.toList()) }
}

/** Un `Toast`, pour la même raison que dans [ApresPhoto]. */
internal fun annoncerBadges(ctx: Context, gagnes: List<BadgeDef>) {
    val texte = texteBadgesGagnes(gagnes.map { it.label }) ?: return
    Toast.makeText(ctx, texte, Toast.LENGTH_LONG).show()
}

/** Au-delà de deux noms, un `Toast` serait coupé. */
internal fun texteBadgesGagnes(noms: List<String>): String? = when (noms.size) {
    0 -> null
    1 -> "Badge gagné : ${noms[0]}"
    2 -> "Badges gagnés : ${noms[0]} et ${noms[1]}"
    else -> "${noms.size} badges gagnés, à voir dans ton Profil"
}
