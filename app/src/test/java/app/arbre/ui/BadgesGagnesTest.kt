package app.arbre.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BadgesGagnesTest {

    @Test
    fun `un message court quel que soit le nombre de badges`() {
        assertNull(texteBadgesGagnes(emptyList()))
        assertEquals("Badge gagné : Géant", texteBadgesGagnes(listOf("Géant")))
        assertEquals("Badges gagnés : Géant et Quintette", texteBadgesGagnes(listOf("Géant", "Quintette")))
        assertEquals("3 badges gagnés, à voir dans ton Profil", texteBadgesGagnes(listOf("A", "B", "C")))
    }
}
