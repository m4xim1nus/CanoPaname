package app.arbre.ui.map

import app.arbre.data.SplashTip
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Filtre des tips joueur du splash : ni « 0 espèces », ni « 1 espèces ». */
class SplashTipEligibilityTest {

    private val plural = SplashTip("p", "player", "Tu as croisé {speciesCount} espèces.", listOf("speciesCount"))
    private val noNumber = SplashTip("n", "player", "Au moins une espèce capturée.", listOf("speciesCount"))
    private val free = SplashTip("f", "app", "Un tip sans condition.")

    @Test
    fun `un nombre insere vaut au moins deux`() {
        assertFalse(isEligible(plural, mapOf("speciesCount" to 0)))
        assertFalse(isEligible(plural, mapOf("speciesCount" to 1)))
        assertTrue(isEligible(plural, mapOf("speciesCount" to 2)))
    }

    @Test
    fun `sans nombre dans la phrase, une seule capture suffit`() {
        assertFalse(isEligible(noNumber, emptyMap()))
        assertTrue(isEligible(noNumber, mapOf("speciesCount" to 1)))
    }

    @Test
    fun `un tip sans condition passe toujours`() {
        assertTrue(isEligible(free, emptyMap()))
    }
}
