package app.arbre.data

import org.junit.Assert.assertEquals
import org.junit.Test

class ArbresDecouvertsTest {

    private val comptes = ArbresDecouverts(
        countOf = { sk -> mapOf(1 to 100, 2 to 10)[sk] ?: 0 },
        remarquablesParSk = mapOf(1 to 3, 5 to 1),
    )

    @Test
    fun une_espece_capturee_deverrouille_ses_arbres_ordinaires_pas_ses_remarquables() {
        assertEquals(97 + 10, comptes.compter(setOf(1, 2), emptySet()))
    }

    @Test
    fun un_remarquable_ne_compte_que_par_sa_propre_capture() {
        assertEquals(1, comptes.compter(emptySet(), setOf(42L)))
        assertEquals(97 + 1, comptes.compter(setOf(1), setOf(42L)))
    }

    @Test
    fun un_remarquable_declasse_ne_compte_pas_en_plus_de_son_espece() {
        val declasse = ArbresDecouverts({ 100 }, remarquablesParSk = mapOf(1 to 3), declasses = mapOf(42L to 1))
        assertEquals(97, declasse.compter(setOf(1), setOf(42L)))
        assertEquals(1, declasse.compter(emptySet(), setOf(42L)))
    }

    @Test
    fun rien_de_capture_rien_de_deverrouille() {
        assertEquals(0, comptes.compter(emptySet(), emptySet()))
    }
}
