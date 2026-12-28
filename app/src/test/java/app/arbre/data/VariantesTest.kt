package app.arbre.data

import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VariantesTest {

    private fun mois(vararg numeros: Int) = numeros.fold(0) { b, m -> b or (1 shl (m - 1)) }

    // 0 : caduc complet. 1 : persistant, fleurs connues. 2 : marcescent. 3 : rien de connu.
    private val catalogue = VariantesCatalogue.parse(
        """{"feuillage":{"c":[0],"m":[2],"p":[1]},
            "bebes":{"sks":[0],"ids":[10,20]},"geants":{"sks":[0],"ids":[30]}}""",
    ) { sk ->
        when (sk) {
            0 -> VariantesCatalogue.Calendrier(mois(3, 4), mois(9))
            1 -> VariantesCatalogue.Calendrier(mois(4), null)
            else -> VariantesCatalogue.Calendrier(null, null)
        }
    }

    private val dixEspeces = (0..9).toSet()

    private fun etat(vararg obtenues: Pair<Int, Set<Variante>>, especes: Set<Int> = dixEspeces) =
        EtatVariantes(catalogue, especes, obtenues.associate { (sk, v) -> sk to v.masque() })

    private fun arbre(id: Long, circonferenceCm: Int?) =
        Arbre(id, "G", "e", null, null, null, circonferenceCm, false, null, 48.85, 2.35)

    @Test
    fun les_bits_persistes_ne_bougent_pas() {
        assertEquals(listOf(1, 2, 4, 8, 16, 32), Variante.entries.map { it.bit })
        assertEquals(15, Variante.MASQUE_SAISONS)
        assertEquals(63, Variante.MASQUE_TOUTES)
        assertEquals(setOf(Variante.FRUITS, Variante.GEANT), 34.versVariantes())
        assertEquals(emptySet<Variante>(), 64.versVariantes())
    }

    @Test
    fun taille_reconnue_seulement_si_l_arbre_en_base_est_bien_celui_du_catalogue() {
        fun reconnue(id: Long, cm: Int?, skArbre: Int? = 0) = catalogue.tailleReconnue(arbre(id, cm), skArbre, sk = 0)
        assertEquals(Variante.BEBE, reconnue(10, 20))
        assertEquals(Variante.GEANT, reconnue(30, 180))
        assertNull("arbre ordinaire", reconnue(11, 20))
        assertNull("remesuré depuis la photo", reconnue(10, 77))
        assertNull("remesuré depuis la photo", reconnue(30, 20))
        assertNull("mesure absente", reconnue(10, null))
        assertNull("numéro réutilisé pour une autre espèce", reconnue(10, 20, skArbre = 4))
    }

    @Test
    fun cases_selon_l_espece() {
        assertEquals(Variante.entries.toSet(), catalogue.cases(0))
        assertEquals(setOf(Variante.FLEUR), catalogue.cases(1))
        assertEquals(setOf(Variante.AUTOMNE), catalogue.cases(2))
        assertEquals(emptySet<Variante>(), catalogue.cases(3))
    }

    @Test
    fun un_persistant_n_est_jamais_declare_nu() {
        for (m in 1..12) {
            assertFalse(Variante.NU in catalogue.saisonsDeclarables(1, m))
            assertFalse(Variante.AUTOMNE in catalogue.saisonsDeclarables(1, m))
            assertFalse(Variante.NU in catalogue.saisonsDeclarables(2, m))
        }
    }

    @Test
    fun la_date_de_la_photo_borne_les_saisons_a_un_mois_pres() {
        fun moisOu(v: Variante, sk: Int = 0) = (1..12).filter { v in catalogue.saisonsDeclarables(sk, it) }
        assertEquals(listOf(2, 3, 4, 5), moisOu(Variante.FLEUR))
        assertEquals(listOf(8, 9, 10), moisOu(Variante.FRUITS))
        assertEquals(listOf(9, 10, 11, 12), moisOu(Variante.AUTOMNE))
        assertEquals("à cheval sur le Nouvel An", listOf(1, 2, 3, 4, 11, 12), moisOu(Variante.NU))
        assertEquals("calendrier inconnu : toute l'année", (1..12).toList(), moisOu(Variante.FRUITS, sk = 1))
        assertEquals("feuillage inconnu : les mois de Paris", listOf(9, 10, 11, 12), moisOu(Variante.AUTOMNE, sk = 3))
        assertTrue("rien à demander", catalogue.saisonsDeclarables(0, 7).isEmpty())
    }

    @Test
    fun la_marge_passe_le_nouvel_an_dans_les_deux_sens() {
        val c = VariantesCatalogue.parse(
            """{"feuillage":{"c":[],"m":[],"p":[0]},"bebes":{"sks":[],"ids":[]},"geants":{"sks":[],"ids":[]}}""",
        ) { VariantesCatalogue.Calendrier(floraison = mois(1), fructification = mois(12)) }
        assertEquals(listOf(1, 2, 12), (1..12).filter { Variante.FLEUR in c.saisonsDeclarables(0, it) })
        assertEquals(listOf(1, 11, 12), (1..12).filter { Variante.FRUITS in c.saisonsDeclarables(0, it) })
    }

    @Test
    fun ce_que_la_question_propose_reste_cochable_ensuite() {
        for (sk in 0..3) for (m in 1..12) {
            assertTrue(catalogue.saisonsDeclarables(sk, m).containsAll(etat().saisonsPlausibles(sk, m)))
        }
    }

    @Test
    fun rien_ne_se_voit_avant_dix_especes() {
        val debutant = etat(0 to setOf(Variante.FLEUR), especes = (0..8).toSet())
        assertFalse(debutant.actives)
        assertTrue(debutant.obtenues(0).isEmpty())
        assertTrue(debutant.cases(0).isEmpty())
        assertTrue(debutant.saisonsDeclarables(0, 4).isEmpty())
        assertTrue(debutant.aPrendreSur(arbre(10, 20), 0, 4).isEmpty())
        assertTrue(debutant.aPrendre(4).rien)
    }

    @Test
    fun rien_pour_une_espece_pas_capturee() {
        val etat = etat(0 to setOf(Variante.GEANT), especes = (1..10).toSet())
        assertTrue(etat.actives)
        assertTrue(etat.obtenues(0).isEmpty()) // photo d'un remarquable, espèce encore cachée
        assertTrue(etat.cases(0).isEmpty())
        assertTrue(etat.saisonsPlausibles(0, 4).isEmpty())
    }

    @Test
    fun saisons_plausibles_selon_le_mois_et_ce_qui_manque() {
        assertEquals(setOf(Variante.FLEUR, Variante.NU), etat().saisonsPlausibles(0, 3))
        assertEquals(setOf(Variante.NU), etat(0 to setOf(Variante.FLEUR)).saisonsPlausibles(0, 3))
        assertEquals(setOf(Variante.AUTOMNE), etat().saisonsPlausibles(2, 10))
        assertTrue(etat().saisonsPlausibles(0, 7).isEmpty())
    }

    @Test
    fun ce_qu_un_arbre_apporte() {
        assertEquals(setOf(Variante.FLEUR, Variante.BEBE), etat().aPrendreSur(arbre(10, 20), 0, 4))
        assertEquals(setOf(Variante.GEANT), etat().aPrendreSur(arbre(30, 180), 0, 7))
        assertTrue(etat(0 to setOf(Variante.GEANT)).aPrendreSur(arbre(30, 180), 0, 7).isEmpty())
        assertTrue(etat().aPrendreSur(arbre(99, 60), 0, 7).isEmpty())
        assertTrue("jamais promettre ce que la photo ne donnera pas", etat().aPrendreSur(arbre(30, 145), 0, 7).isEmpty())
    }

    @Test
    fun a_prendre_en_ete_seulement_les_tailles() {
        val ete = etat(0 to setOf(Variante.GEANT)).aPrendre(7)
        assertEquals(VariantesAPrendre(emptyMap(), setOf(0), emptySet(), setOf(Variante.BEBE)), ete)
        val octobre = etat().aPrendre(10)
        assertEquals(setOf(0, 2), octobre.saisons.keys)
        assertEquals(setOf(2), etat().aPrendre(10, setOf(2)).saisons.keys)
        assertTrue(etat().aPrendre(7, setOf(1)).rien)
    }

    @Test
    fun la_carte_montre_la_plus_rare() {
        val octobre = etat(0 to setOf(Variante.BEBE)).aPrendre(10)
        assertEquals(Variante.GEANT, octobre.surUnArbre(0, Variante.GEANT))
        assertEquals("bébé déjà pris", Variante.AUTOMNE, octobre.surUnArbre(0, Variante.BEBE))
        assertEquals(Variante.AUTOMNE, octobre.surUnArbre(2, null))
        assertNull(octobre.surUnArbre(1, null))
        assertNull(etat().aPrendre(7).surUnArbre(0, null))
    }

    @Test
    fun carte_doree() {
        assertTrue(etat(0 to Variante.entries.toSet()).complete(0))
        assertFalse(etat(0 to Variante.SAISONS).complete(0))
        assertFalse(etat(1 to setOf(Variante.FLEUR)).complete(1)) // une seule case : pas un exploit
    }

    @Test
    fun une_variante_hors_de_nos_donnees_ajoute_sa_case() {
        val etat = etat(1 to setOf(Variante.FRUITS))
        assertEquals(setOf(Variante.FLEUR, Variante.FRUITS), etat.cases(1))
        assertEquals(setOf(Variante.FLEUR), etat.manquantes(1))
    }

    @Test
    fun le_vrai_asset() {
        val json = File("src/main/assets/variantes.json").readText()
        val vrai = VariantesCatalogue.parse(json) { VariantesCatalogue.Calendrier(null, null) }
        val bebes = JSONObject(json).getJSONObject("bebes").getJSONArray("ids")
        assertEquals(Variante.BEBE, vrai.taille(bebes.getLong(0)))
        assertEquals(Variante.BEBE, vrai.taille(bebes.getLong(bebes.length() - 1)))
        assertNull(vrai.taille(1L))
    }
}
