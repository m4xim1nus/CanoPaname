package app.arbre.ui.species

import org.junit.Assert.assertEquals
import org.junit.Test

class PeriodeTest {

    private fun bits(vararg mois: Int) = mois.fold(0) { b, m -> b or (1 shl (m - 1)) }

    @Test
    fun periodes() {
        assertEquals("avr. – mai", periode(bits(4, 5)))
        assertEquals("juin", periode(bits(6)))
        assertEquals("déc. – mars", periode(bits(12, 1, 2, 3)))
        assertEquals("mars, sept. – oct.", periode(bits(3, 9, 10)))
        assertEquals("toute l'année", periode(0xFFF))
        assertEquals("", periode(0))
    }

    @Test
    fun `periodes lues a voix haute`() {
        assertEquals("avril à mai", periodeParlee(bits(4, 5)))
        assertEquals("mars, septembre à octobre", periodeParlee(bits(3, 9, 10)))
    }
}
