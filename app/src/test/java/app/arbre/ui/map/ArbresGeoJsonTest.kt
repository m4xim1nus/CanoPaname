package app.arbre.ui.map

import app.arbre.data.FiltreArbres
import app.arbre.data.Variante
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Réécriture du GeoJSON (filtre et découverte). On compare le sens (propriétés relues comme
 * MapLibre les lit : absente = 0 ou `false`), pas le texte produit.
 */
class ArbresGeoJsonTest {

    private data class Pin(
        val id: Long,
        val sk: Int,
        val remarquable: Boolean,
        val discovered: Int,
        val discoveredRemarquable: Int,
        val lon: Double,
    )

    private fun feature(id: Long, sk: Int, remarquable: Boolean = false, lon: Double = 2.35) =
        """{"type":"Feature","geometry":{"type":"Point","coordinates":[$lon,48.85]},""" +
            """"properties":{"id":$id,"remarquable":$remarquable,"sk":$sk}}"""

    private fun collection(vararg features: String) =
        """{"type":"FeatureCollection","features":[${features.joinToString(",")}]}"""

    private fun pins(json: String): List<Pin> {
        val features = JSONObject(json).getJSONArray("features")
        return List(features.length()) { i ->
            val f = features.getJSONObject(i)
            val p = f.getJSONObject("properties")
            Pin(
                id = p.getLong("id"),
                sk = p.getInt("sk"),
                remarquable = p.optBoolean("remarquable", false),
                discovered = p.optInt("discovered", 0),
                discoveredRemarquable = p.optInt("discovered_remarquable", 0),
                lon = f.getJSONObject("geometry").getJSONArray("coordinates").getDouble(0),
            )
        }
    }

    private fun filterGeoJsonBySpecies(json: String, sks: Set<Int>, capturedRemarquables: Set<Long>) =
        buildArbresGeoJson(json.toByteArray(), emptySet(), capturedRemarquables) { _, sk -> sk in sks }

    private fun enrichGeoJsonWithDiscovery(json: String, species: Set<Int>, capturedRemarquables: Set<Long>) =
        buildArbresGeoJson(json.toByteArray(), species, capturedRemarquables)

    private val corpus = collection(
        feature(1, sk = 7, lon = 2.1),
        feature(2, sk = 77, lon = 2.2),
        feature(3, sk = 7, remarquable = true, lon = 2.3),
        feature(4, sk = 7, remarquable = true, lon = 2.4),
        feature(5, sk = 1, lon = 2.5),
    )

    @Test
    fun filtre_garde_l_espece_et_seulement_les_remarquables_captures() {
        val out = pins(filterGeoJsonBySpecies(corpus, setOf(7), capturedRemarquables = setOf(4L)))
        assertEquals(listOf(1L, 4L), out.map { it.id })
        assertEquals(listOf(2.1, 2.4), out.map { it.lon })
    }

    @Test
    fun filtre_ne_confond_pas_7_et_77() {
        assertEquals(listOf(2L), pins(filterGeoJsonBySpecies(corpus, setOf(77), emptySet())).map { it.id })
    }

    @Test
    fun filtre_genre_prend_plusieurs_especes_dernier_arbre_compris() {
        assertEquals(listOf(1L, 5L), pins(filterGeoJsonBySpecies(corpus, setOf(7, 1), emptySet())).map { it.id })
    }

    @Test
    fun filtre_sans_resultat_donne_une_collection_vide_valide() {
        for (json in listOf(
            filterGeoJsonBySpecies(corpus, emptySet(), emptySet()),
            filterGeoJsonBySpecies(corpus, setOf(999), emptySet()),
            filterGeoJsonBySpecies(EMPTY_GEOJSON, setOf(7), emptySet()),
        )) {
            assertTrue(pins(json).isEmpty())
        }
    }

    @Test
    fun enrichi_marque_les_especes_capturees_mais_pas_leurs_remarquables() {
        val out = pins(enrichGeoJsonWithDiscovery(corpus, setOf(7), capturedRemarquables = setOf(4L)))
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L), out.map { it.id })
        assertEquals(listOf(1, 0, 0, 1, 0), out.map { it.discovered })
        assertEquals(listOf(0, 0, 0, 1, 0), out.map { it.discoveredRemarquable })
        assertEquals(listOf(false, false, true, true, false), out.map { it.remarquable })
        assertEquals(listOf(7, 77, 7, 7, 1), out.map { it.sk })
        assertEquals(listOf(2.1, 2.2, 2.3, 2.4, 2.5), out.map { it.lon })
    }

    @Test
    fun enrichi_sans_capture_ne_marque_rien() {
        assertTrue(pins(enrichGeoJsonWithDiscovery(corpus, emptySet(), emptySet())).all { it.discovered == 0 })
        assertTrue(pins(enrichGeoJsonWithDiscovery(EMPTY_GEOJSON, setOf(7), emptySet())).isEmpty())
    }

    @Test
    fun filtre_puis_enrichi() {
        val out = pins(buildArbresGeoJson(corpus.toByteArray(), setOf(7), setOf(4L), { _, sk -> sk == 7 }))
        assertEquals(listOf(1L, 4L), out.map { it.id })
        assertEquals(listOf(1, 1), out.map { it.discovered })
        assertEquals(listOf(0, 1), out.map { it.discoveredRemarquable })
    }

    @Test
    fun le_filtre_pose_sa_variante_sur_les_pions() {
        val filtre = object : FiltreArbres {
            override fun garde(arbreId: Long, sk: Int) = sk != 1
            override fun variante(arbreId: Long, sk: Int) = Variante.GEANT.takeIf { sk == 77 }
        }
        val json = buildArbresGeoJson(corpus.toByteArray(), setOf(7, 77), emptySet(), filtre)
        val features = JSONObject(json).getJSONArray("features")
        val v = List(features.length()) { features.getJSONObject(it).getJSONObject("properties").optInt(VARIANTE, 0) }
        assertEquals(listOf(0, Variante.GEANT.bit), v)
    }

    @Test
    fun filtre_par_arbre_sans_devoiler_de_remarquable() {
        val out = pins(buildArbresGeoJson(corpus.toByteArray(), emptySet(), setOf(4L)) { id, _ -> id >= 3 })
        assertEquals(listOf(4L, 5L), out.map { it.id })
    }

    @Test(expected = IllegalArgumentException::class)
    fun un_format_inattendu_leve_une_exception() {
        enrichGeoJsonWithDiscovery(corpus.replace("\"remarquable\"", "\"rem\""), emptySet(), emptySet())
    }

    @Test
    fun une_enveloppe_inattendue_leve_une_exception_au_lieu_de_vider_la_carte() {
        val ecarts = listOf(
            corpus.replaceFirst("{\"type\"", "{ \"type\""),
            corpus.replaceFirst("}},{", "}} ,{"),
            corpus.dropLast(2) + "}",
        )
        for (json in ecarts) {
            assertThrows(IllegalArgumentException::class.java) {
                enrichGeoJsonWithDiscovery(json, emptySet(), emptySet())
            }
        }
    }

    /** Le format réel de l'asset, pas seulement celui des exemples ci-dessus. */
    @Test
    fun le_vrai_asset_est_lu_en_entier() {
        val raw = File("src/main/assets/arbres-paris.geojson").readText()
        val total = JSONObject(File("src/main/assets/dataset-stats.json").readText()).getInt("totalArbres")
        val enriched = enrichGeoJsonWithDiscovery(raw, setOf(7), emptySet())
        assertEquals(total, Regex("\"id\":").findAll(enriched).count())
        val platanes = pins(filterGeoJsonBySpecies(raw, setOf(7), emptySet()))
        assertEquals(platanes.size, Regex("\"discovered\":1[,}]").findAll(enriched).count())
        assertTrue(platanes.size > 30_000)
        assertFalse(platanes.any { it.remarquable || it.sk != 7 })
    }

    @Test
    fun arbre_le_plus_proche() {
        val json = buildArbresGeoJson(corpus.toByteArray(), emptySet(), emptySet()) { _, sk -> sk != 77 }
        assertEquals(48.85 to 2.1, arbreLePlusProche(json, 48.86, 2.19))
        assertEquals(48.85 to 2.5, arbreLePlusProche(json, 48.8, 2.9))
        assertEquals(null, arbreLePlusProche(EMPTY_GEOJSON, 48.86, 2.19))
    }
}
