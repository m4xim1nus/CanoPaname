package app.arbre.ui.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlusProcheDuDoigtTest {

    private class Cible(val nom: String, val distance: Float, val rayon: Float)

    private fun choix(vararg cibles: Cible) = plusProcheDuDoigt(cibles.toList(), { it.distance }, { it.rayon })?.nom

    @Test
    fun `rien sous le doigt`() = assertNull(choix())

    @Test
    fun `le pin le plus proche et pas le premier rendu`() =
        assertEquals("proche", choix(Cible("loin", 15f, 6f), Cible("proche", 8f, 6f)))

    @Test
    fun `un pin sous le doigt l'emporte sur le cluster voisin`() =
        assertEquals("pin", choix(Cible("cluster", 40f, 22f), Cible("pin", 3f, 6f)))

    @Test
    fun `un cluster sous le doigt l'emporte sur le pin voisin`() =
        assertEquals("cluster", choix(Cible("pin", 18f, 6f), Cible("cluster", 20f, 22f)))

    @Test
    fun `sous le doigt tous les deux, le centre le plus proche gagne`() =
        assertEquals("pin", choix(Cible("cluster", 20f, 22f), Cible("pin", 2f, 6f)))
}
