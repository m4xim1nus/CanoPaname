package app.arbre.ui.common

import org.junit.Assert.assertEquals
import org.junit.Test

/** Libellés chiffrés des cartes « À Paris » (pluriel, petites parts, ratio). */
class ParisStatsTest {

    // Espaces insécables (fines ou non) selon la version de la JVM.
    private fun String.plainSpaces() = replace('\u00A0', ' ').replace('\u202F', ' ')

    @Test
    fun `le pluriel commence a deux arbres`() {
        assertEquals("0 arbre", formatTreeCount(0))
        assertEquals("1 arbre", formatTreeCount(1))
        assertEquals("2 arbres", formatTreeCount(2))
        assertEquals("37 966 arbres", formatTreeCount(37_966).plainSpaces())
    }

    @Test
    fun `une petite part ne s'affiche jamais 0,0 pour cent`() {
        assertEquals("moins de 0,1 %", formatShare(0.0).plainSpaces())
        assertEquals("moins de 0,1 %", formatShare(0.0009).plainSpaces())
        assertEquals("0,1 %", formatShare(0.001).plainSpaces())
        assertEquals("17,3 %", formatShare(0.1728).plainSpaces())
    }

    @Test
    fun `le ratio garde une decimale`() {
        assertEquals("×1,1", formatRatio(1.1))
        assertEquals("×12,0", formatRatio(12.0))
    }
}
