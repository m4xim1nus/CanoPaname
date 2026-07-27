package app.arbre.hunt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Tests du noyau pur de l'alerte espèce nouvelle ([stepNewSpeciesAlert]).
 * Le toggle utilisateur, les gardes de qualité (voix prête, fix frais et
 * précis), les filtres amont (non-remarquable, `isActive`, nom prononçable)
 * et le throttle bbox vivent côté service (imports Android) : non testables
 * ici, documentés en tête de `NewSpeciesAlert.kt`.
 */
class NewSpeciesAlertTest {

    private fun candidate(sk: Int, distanceM: Float) =
        NewSpeciesCandidate(speciesIndex = sk, distanceM = distanceM)

    private fun step(
        state: NewSpeciesAlertState = NewSpeciesAlertState(),
        candidates: List<NewSpeciesCandidate>,
        captured: Set<Int> = emptySet(),
        lastGuidanceSpokenAtMs: Long? = null,
        nowMs: Long = 0L,
    ) = stepNewSpeciesAlert(state, candidates, captured, lastGuidanceSpokenAtMs, nowMs)

    // ---------- annonce ----------

    @Test
    fun annonce_l_espece_la_plus_proche_dans_le_rayon() {
        val s = step(candidates = listOf(candidate(1, 38f), candidate(2, 25f)))
        assertNotNull(s.announcement)
        assertEquals(2, s.announcement!!.speciesIndex)
        assertEquals(setOf(2), s.state.announcedSpecies)
        assertEquals(0L, s.state.lastAlertAtMs)
    }

    @Test
    fun candidat_hors_rayon_ignore() {
        val s = step(candidates = listOf(candidate(1, 45f)))
        assertNull(s.announcement)
        assertEquals(NewSpeciesAlertState(), s.state)
    }

    @Test
    fun espece_deja_capturee_ignoree() {
        val s = step(candidates = listOf(candidate(1, 20f)), captured = setOf(1))
        assertNull(s.announcement)
    }

    // ---------- one-shot par espèce ----------

    @Test
    fun une_seule_annonce_par_espece_meme_apres_cooldown() {
        val s1 = step(candidates = listOf(candidate(1, 20f)))
        val s2 = step(state = s1.state, candidates = listOf(candidate(1, 12f)), nowMs = 120_000L)
        assertNull(s2.announcement)
        val s3 = step(state = s1.state, candidates = listOf(candidate(2, 30f)), nowMs = 120_000L)
        assertEquals(2, s3.announcement!!.speciesIndex)
    }

    // ---------- cooldown global ----------

    @Test
    fun cooldown_global_bloque_puis_libere_une_deuxieme_espece() {
        val s1 = step(candidates = listOf(candidate(1, 20f)))
        val blocked = step(state = s1.state, candidates = listOf(candidate(2, 20f)), nowMs = 30_000L)
        assertNull(blocked.announcement)
        assertEquals(s1.state, blocked.state)
        val released = step(state = s1.state, candidates = listOf(candidate(2, 20f)), nowMs = 61_000L)
        assertEquals(2, released.announcement!!.speciesIndex)
    }

    // ---------- priorité guidage ----------

    @Test
    fun gap_court_apres_une_annonce_guidage() {
        // Le guidage vient de parler ce tick (gap 0) : silence — jamais deux
        // speak le même tick (QUEUE_FLUSH couperait le jalon).
        val same = step(candidates = listOf(candidate(1, 20f)), lastGuidanceSpokenAtMs = 5_000L, nowMs = 5_000L)
        assertNull(same.announcement)
        val later = step(candidates = listOf(candidate(1, 20f)), lastGuidanceSpokenAtMs = 5_000L, nowMs = 8_000L)
        assertNotNull(later.announcement)
    }

    @Test
    fun annonce_bloquee_ne_mute_pas_l_etat() {
        val blocked = step(candidates = listOf(candidate(1, 20f)), lastGuidanceSpokenAtMs = 0L, nowMs = 1_000L)
        assertNull(blocked.announcement)
        assertEquals(NewSpeciesAlertState(), blocked.state)
        // Le même candidat repasse 3 s plus tard : l'alerte n'est pas perdue.
        val retry = step(state = blocked.state, candidates = listOf(candidate(1, 20f)), lastGuidanceSpokenAtMs = 0L, nowMs = 3_000L)
        assertEquals(1, retry.announcement!!.speciesIndex)
    }

    // ---------- formulation ----------

    @Test
    fun format_annonce_espece_nouvelle_sans_nom() {
        // No-spoil : la phrase ne nomme jamais l'espèce (parité info écran).
        val text = formatNewSpeciesAnnouncement(
            NewSpeciesAnnouncement(speciesIndex = 1, distanceM = 37f),
        )
        assertEquals("Espèce nouvelle à 40 mètres.", text)
    }
}
