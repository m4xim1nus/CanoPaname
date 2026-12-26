package app.arbre.ui.map

import org.junit.Assert.assertEquals
import org.junit.Test

class BaseStyleTest {

    @Test
    fun les_retours_rates_au_vrai_fond_de_carte_s_espacent_jusqu_a_16_minutes() {
        assertEquals(listOf(1L, 2L, 4L, 8L, 16L, 16L), (1..6).map { returnDelayMs(it) / 60_000 })
    }
}
