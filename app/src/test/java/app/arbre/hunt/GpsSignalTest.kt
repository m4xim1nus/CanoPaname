package app.arbre.hunt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GpsSignalTest {

    private val lostAge = GPS_LOST_AFTER_MS + 1

    @Test
    fun perte_annoncee_une_seule_fois() {
        val fresh = stepGpsSignal(GpsSignalState(), 500L, 0L)
        assertNull(fresh.change)
        val lost = stepGpsSignal(fresh.state, lostAge, 31_000L)
        assertEquals(GpsSignalChange.LOST, lost.change)
        assertNull(stepGpsSignal(lost.state, lostAge + 5_000L, 36_000L).change)
        // Même au-delà du délai minimal : la perte en cours est déjà connue.
        assertNull(stepGpsSignal(lost.state, 600_000L, 31_000L + GPS_LOST_MIN_GAP_MS).change)
    }

    @Test
    fun retour_annonce_une_fois_apres_une_perte_annoncee() {
        val lost = stepGpsSignal(GpsSignalState(), lostAge, 0L)
        val back = stepGpsSignal(lost.state, 200L, 60_000L)
        assertEquals(GpsSignalChange.BACK, back.change)
        assertNull(stepGpsSignal(back.state, 200L, 60_500L).change)
    }

    @Test
    fun signal_hache_perte_et_retour_restent_muets_jusqu_au_delai() {
        val lost = stepGpsSignal(GpsSignalState(), lostAge, 0L)
        val back = stepGpsSignal(lost.state, 200L, 10_000L)
        val lostAgain = stepGpsSignal(back.state, lostAge, 50_000L)
        assertNull(lostAgain.change)
        assertNull(stepGpsSignal(lostAgain.state, 200L, 55_000L).change)
        // Toujours perdu une fois le délai écoulé : là, il faut le dire.
        assertEquals(GpsSignalChange.LOST, stepGpsSignal(lostAgain.state, lostAge, GPS_LOST_MIN_GAP_MS).change)
    }

    @Test
    fun rien_a_surveiller_sans_cible_ni_premier_fix() {
        assertNull(stepGpsSignal(GpsSignalState(), null, 600_000L).change)
    }

    @Test
    fun une_seule_phrase_par_tick() {
        assertNull(spokenTick(null, null))
        assertEquals("Cible.", spokenTick(null, "Cible."))
        assertEquals("Signal GPS retrouvé. Cible.", spokenTick(GpsSignalChange.BACK, "Cible."))
        assertEquals(
            "Cible. Plus de signal GPS fiable, guidage en pause.",
            spokenTick(GpsSignalChange.LOST, "Cible."),
        )
    }

    @Test
    fun guidage_relance_puis_abandonne_au_troisieme_echec_rapproche() {
        val first = onGuidanceFailure(GuidanceFailures(), 0L)
        assertEquals(GUIDANCE_RETRY_DELAY_MS, first.retryDelayMs)
        val second = onGuidanceFailure(first.failures, 2_000L)
        assertEquals(GUIDANCE_RETRY_DELAY_MS, second.retryDelayMs)
        assertNull(onGuidanceFailure(second.failures, 4_000L).retryDelayMs)
    }

    @Test
    fun erreurs_espacees_ne_s_additionnent_pas() {
        var failures = GuidanceFailures()
        repeat(5) { i ->
            val restart = onGuidanceFailure(failures, i * GUIDANCE_STABLE_MS)
            assertEquals(GUIDANCE_RETRY_DELAY_MS, restart.retryDelayMs)
            failures = restart.failures
        }
    }

    @Test
    fun la_duree_de_silence_affichee_change_rarement() {
        assertEquals("30 s", formatSilence(34))
        assertEquals("30 s", formatSilence(39))
        assertEquals("1 min", formatSilence(60))
        assertEquals("1 min", formatSilence(119))
        assertEquals("12 min", formatSilence(12 * 60 + 5))
    }
}
