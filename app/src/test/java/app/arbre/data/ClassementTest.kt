package app.arbre.data

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Un badge mérité avec un dataset passé reste acquis avec le dataset courant. */
class ClassementTest {

    private fun entry(sk: Int, rang: Int?, genre: String = "Acer") =
        SpeciesEntry(index = sk, genre = genre, espece = "e$sk", pokedexNumber = rang)

    private fun classement(
        rangs: List<Int> = emptyList(),
        rares: Map<Int, Int> = emptyMap(),
        remarquables: Map<ArrKey, Set<Long>> = emptyMap(),
        fin: Long? = null,
        genreDe: (Int) -> String? = { "Genus$it" },
    ) = Classement(rangs, rares, remarquables, fin, genreDe)

    private fun capture(sk: Int, ts: Long, arbreId: Long = sk.toLong(), remarquable: Boolean = false) =
        Capture(
            id = 0L, arbreId = arbreId, speciesIndex = sk, remarquable = remarquable, timestamp = ts,
            latitudeDevice = 48.85, longitudeDevice = 2.35, photoPath = "x.jpg", season = Season.SPRING,
        )

    @Test fun `pokedex reste acquis quand une espece sort du top`() {
        val passe = classement(rangs = (1..12).toList())
        val courant = classement(rangs = (1..9).toList() + listOf(11, 10, 12))
        val captures = (1..10).map { capture(sk = it, ts = it.toLong()) }
        val id = BadgeCatalog.pokedexBadgeId(10)
        assertNull(BadgeEvaluator.evaluate(captures, emptyMap(), courant)[id])
        assertEquals(10L, BadgeEvaluator.evaluateAll(captures, emptyMap(), listOf(passe, courant))[id])
    }

    @Test fun `la date la plus ancienne gagne quel que soit l'ordre des classements`() {
        val passe = classement(rares = mapOf(1 to 1))
        val courant = classement(rares = mapOf(2 to 1))
        val captures = listOf(capture(sk = 2, ts = 5L), capture(sk = 1, ts = 9L))
        for (ordre in listOf(listOf(passe, courant), listOf(courant, passe))) {
            assertEquals(
                5L,
                BadgeEvaluator.evaluateAll(captures, emptyMap(), ordre)[BadgeCatalog.ESPECE_UNIQUE.id],
            )
        }
    }

    @Test fun `rarete reste acquise quand la Ville plante un arbre de plus`() {
        val captures = listOf(capture(sk = 1, ts = 3L))
        val unlocks = BadgeEvaluator.evaluateAll(
            captures, emptyMap(), listOf(classement(rares = mapOf(1 to 5)), classement()),
        )
        assertEquals(3L, unlocks[BadgeCatalog.ESPECE_QUINTETTE.id])
    }

    @Test fun `un classement passe ignore les captures faites apres sa fin`() {
        val classements = listOf(classement(rares = mapOf(1 to 4), fin = 10L), classement())
        fun quatuor(ts: Long) = BadgeEvaluator.evaluateAll(
            listOf(capture(sk = 1, ts = ts)), emptyMap(), classements,
        )[BadgeCatalog.ESPECE_QUATUOR.id]
        assertEquals(9L, quatuor(ts = 9L))
        assertNull(quatuor(ts = 10L))
    }

    @Test fun `la fin lue dans l'asset inclut le jour indique`() {
        val json = """[{"version":"a","rangs":[],"rares":{},"remarquables":{},"fin":"1970-01-02"},
            {"version":"b","rangs":[],"rares":{},"remarquables":{}}]"""
        assertEquals(
            listOf(2 * 86_400_000L, null),
            Classement.parsePasses(json, SpeciesIndex(emptyList())).map { it.fin },
        )
    }

    @Test fun `familier genre reste acquis quand une espece s'ajoute au genre`() {
        val passe = classement(rangs = (1..7).toList()) { "Acer" }
        val courant = classement(rangs = (1..8).toList()) { "Acer" }
        val captures = (1..7).map { capture(sk = it, ts = it.toLong()) }
        val id = BadgeCatalog.genreBadgeId("Acer")
        assertNull(BadgeEvaluator.evaluate(captures, emptyMap(), courant)[id])
        assertEquals(7L, BadgeEvaluator.evaluateAll(captures, emptyMap(), listOf(passe, courant))[id])
    }

    @Test fun `familier arrondissement reste acquis quand un remarquable s'ajoute`() {
        val arr = ArrKey.Paris(5)
        val passe = classement(remarquables = mapOf(arr to setOf(10L)))
        val courant = classement(remarquables = mapOf(arr to setOf(10L, 11L)))
        val captures = listOf(capture(sk = 1, ts = 4L, arbreId = 10L, remarquable = true))
        val id = BadgeCatalog.arrBadgeId(arr)
        assertNull(BadgeEvaluator.evaluate(captures, emptyMap(), courant)[id])
        assertEquals(4L, BadgeEvaluator.evaluateAll(captures, emptyMap(), listOf(passe, courant))[id])
    }

    @Test fun `un badge sorti du catalogue garde une definition`() {
        val index = SpeciesIndex((1..7).map { entry(it, rang = it.takeIf { n -> n < 7 }) })
        val passe = classement(
            rangs = (1..7).toList(),
            remarquables = mapOf(ArrKey.Paris(5) to setOf(1L)),
        ) { "Acer" }
        val infos = GenreInfoRepository(emptyMap())
        val catalog = BadgeCatalog.full(index, infos, ArrSpeciesIndex(emptySet()))
        val acer = BadgeCatalog.genreBadgeId("Acer")
        assertFalse(catalog.any { it.id == acer })
        assertEquals(
            listOf(acer, BadgeCatalog.arrBadgeId(ArrKey.Paris(5))),
            BadgeCatalog.retires(listOf(passe), infos, catalog).map { it.id },
        )
    }

    // ---------- asset embarqué ----------

    private fun asset(name: String) = File("src/main/assets/$name").readText()

    private val index: SpeciesIndex by lazy { SpeciesIndex.parse(asset("species-index.json")) }

    private val passes by lazy { Classement.parsePasses(asset("classements-passes.json"), index) }

    /** `v1.6.0` publiée : c'est sur elle que des badges ont été gagnés. */
    @Test fun `l'archive contient les versions publiees et reference des especes connues`() {
        val versions = JSONArray(asset("classements-passes.json"))
            .let { a -> List(a.length()) { a.getJSONObject(it).getString("version") } }
        assertTrue(versions.containsAll(listOf("v1.2.0", "v1.4.0", "v1.6.0")))
        assertTrue(passes.all { p -> p.rangs.isNotEmpty() && p.rangs.all { index.get(it) != null } })
        assertEquals(778, passes[versions.indexOf("v1.6.0")].rangs.size)
        assertEquals(183, passes[versions.indexOf("v1.6.0")].remarquablesParArr.values.sumOf { it.size })
    }

    @Test fun `le top 10 de la v1_6_0 donne toujours Promeneur curieux`() {
        val top10 = passes.last { it.rangs.size == 778 }.rangs.take(10)
        val captures = top10.mapIndexed { i, sk -> capture(sk = sk, ts = i + 1L) }
        val unlocks = BadgeEvaluator.evaluateAll(captures, emptyMap(), passes)
        assertEquals(10L, unlocks[BadgeCatalog.pokedexBadgeId(10)])
    }

    /** Fusions du cycle Données : captures et arbres d'avant pointent sur une espèce du catalogue. */
    @Test fun `les especes de la v1_6_0 fusionnees depuis menent a une espece du catalogue`() {
        val v160 = passes.last { it.rangs.size == 778 }
        val fusionnees = v160.rangs.filter { index.retenue(it) != it }
        assertTrue(fusionnees.size >= 7)
        assertTrue(fusionnees.all { index.get(index.retenue(it))?.isActive == true })
        assertEquals(index.indexOf("Aria", "edulis"), index.indexOf("Sorbus", "aria"))
    }
}
