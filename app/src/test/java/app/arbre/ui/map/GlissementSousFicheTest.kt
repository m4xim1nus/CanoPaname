package app.arbre.ui.map

import org.junit.Assert.assertEquals
import org.junit.Test

class GlissementSousFicheTest {

    // Carte de 2400 px, boutons jusqu'à 300 px, marge de 150 px.
    private fun glissement(y: Float, hautFiche: Float) =
        FenetreDeCarte(hauteurCarte = 2400f, haut = 300f, hautFiche = hautFiche, marge = 150f).glissement(y)

    @Test
    fun un_arbre_visible_ne_fait_rien_bouger() {
        assertEquals(0f, glissement(y = 300f, hautFiche = 1400f))
        assertEquals(0f, glissement(y = 1250f, hautFiche = 1400f))
    }

    @Test
    fun un_arbre_couvert_remonte_juste_au_dessus_de_la_fiche() {
        assertEquals(750f, glissement(y = 2000f, hautFiche = 1400f))
        assertEquals(50f, glissement(y = 1300f, hautFiche = 1400f))
    }

    @Test
    fun une_bande_etroite_le_met_en_son_milieu() {
        assertEquals(1600f, glissement(y = 2000f, hautFiche = 500f))
        assertEquals(0f, glissement(y = 380f, hautFiche = 500f))
    }

    @Test
    fun un_arbre_hors_de_l_ecran_n_est_pas_cherche() {
        assertEquals(0f, glissement(y = 9000f, hautFiche = 1400f))
        assertEquals("touché au ras du bord", 1200f, glissement(y = 2450f, hautFiche = 1400f), 0.01f)
    }

    private fun assertEquals(attendu: Float, obtenu: Float) = assertEquals(attendu, obtenu, 0.01f)
}
