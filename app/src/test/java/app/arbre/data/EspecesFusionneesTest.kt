package app.arbre.data

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Une capture faite sous un nom fusionné depuis (Sorbus aria → Aria edulis) suit l'espèce retenue. */
class EspecesFusionneesTest {

    private val aria = 1
    private val edulis = 2
    private val index = SpeciesIndex(
        listOf(
            SpeciesEntry(aria, "Sorbus", "aria", fusionneeDans = edulis),
            SpeciesEntry(edulis, "Aria", "edulis", pokedexNumber = 1),
            SpeciesEntry(3, "Acer", "rubrum", pokedexNumber = 2),
        ),
    )

    private val dao = FakeCaptureDao()
    private val tailles = mutableListOf<Pair<Long, Int>>()
    private val repo = CaptureRepository(dao, index::retenue) { arbreId, sk ->
        tailles += arbreId to sk
        Variante.BEBE.takeIf { sk == edulis }
    }

    private fun enBase(sk: Int, arbreId: Long, ts: Long = arbreId, variants: Int = 0, remarquable: Boolean = false) =
        runBlocking {
            dao.insert(
                CaptureEntity(
                    arbreId = arbreId, speciesIndex = sk, remarquable = remarquable, timestamp = ts,
                    latitudeDevice = 48.85, longitudeDevice = 2.35, photoPath = "$arbreId.jpg", season = 0,
                    variants = variants,
                ),
            )
        }

    @Test fun `l'ancien nom mene a l'espece retenue`() {
        assertEquals(edulis, index.retenue(aria))
        assertEquals(edulis, index.indexOf("Sorbus", "aria"))
        assertEquals(3, index.retenue(3))
        assertEquals(99, index.retenue(99))
    }

    @Test fun `tout ce qui sort du depot parle de l'espece retenue`() = runBlocking {
        enBase(aria, arbreId = 10, variants = Variante.FLEUR.bit)
        enBase(edulis, arbreId = 11, variants = Variante.FRUITS.bit)
        enBase(aria, arbreId = 12, remarquable = true)
        assertEquals(setOf(edulis), repo.capturedSpeciesIndices().first())
        assertTrue(repo.speciesAlreadyCaptured(edulis))
        assertFalse(repo.speciesAlreadyCaptured(3))
        assertEquals(
            mapOf(edulis to (Variante.FLEUR.bit or Variante.FRUITS.bit)), repo.variantesParEspece().first(),
        )
        assertEquals(listOf(edulis, edulis, edulis), repo.toutesLesCaptures().first().map { it.speciesIndex })
        assertEquals(edulis, repo.capturesPourArbre(10).first().single().speciesIndex)
        assertEquals(edulis, repo.capturesRemarquables().first().single().speciesIndex)
        // Rien n'est réécrit : une sauvegarde garde l'indice d'origine.
        assertEquals(listOf(aria, edulis, aria), dao.inserts.map { it.speciesIndex })
    }

    @Test fun `la taille d'une ancienne photo est reconnue sous l'espece retenue`() = runBlocking {
        enBase(aria, arbreId = 10)
        repo.reconnaitreTailles()
        assertEquals(listOf(10L to edulis), tailles)
        assertEquals(Variante.BEBE.bit, dao.inserts.single().variants)
    }

    @Test fun `recapturer l'espece retenue n'est pas une premiere`() = runBlocking {
        enBase(aria, arbreId = 10, variants = Variante.BEBE.bit)
        val annonce = async(start = CoroutineStart.UNDISPATCHED) { repo.captureConfirmed.first() }
        repo.insertCapture(
            arbreId = 11, speciesIndex = edulis, remarquable = false,
            latitudeDevice = 48.85, longitudeDevice = 2.35, photoPath = "11.jpg", timestamp = 11,
        )
        assertFalse(annonce.await().isFirstOfSpecies)
        assertNull(annonce.await().nouvelleTaille)
        assertEquals(listOf(aria, edulis), dao.inserts.map { it.speciesIndex })
    }

    private fun capture(sk: Int, ts: Long, variants: Int = 0) = CaptureEntity(
        arbreId = ts, speciesIndex = sk, remarquable = false, timestamp = ts,
        latitudeDevice = 48.85, longitudeDevice = 2.35, photoPath = "x.jpg", season = 0, variants = variants,
    ).toCapture(index::retenue)

    private fun classement(vararg rangs: Int, rares: Map<Int, Int> = emptyMap()) =
        Classement(rangs.toList(), rares, emptyMap(), genreDe = index::genreOf)

    @Test fun `un badge gagne avec les deux noms reste acquis`() {
        val id = BadgeCatalog.pokedexBadgeId(10)
        val avant = classement(aria, edulis, 3)
        val apres = classement(edulis, 3)
        val captures = listOf(capture(aria, 1), capture(edulis, 2), capture(3, 3))
        assertEquals(3L, BadgeEvaluator.evaluateAll(captures, emptyMap(), listOf(avant, apres))[id])
        // Le classement d'avant demandait les deux : un seul nom ne suffit toujours pas.
        assertNull(BadgeEvaluator.evaluateAll(listOf(capture(aria, 1), capture(3, 3)), emptyMap(), listOf(avant))[id])
        // Celui d'après n'en demande qu'une, quel que soit le nom du jour de la photo.
        assertEquals(
            3L, BadgeEvaluator.evaluateAll(listOf(capture(aria, 1), capture(3, 3)), emptyMap(), listOf(apres))[id],
        )
    }

    @Test fun `la rarete se juge avec l'espece du classement`() {
        val avant = classement(aria, edulis, rares = mapOf(aria to 1))
        val apres = classement(edulis)
        val captures = listOf(capture(aria, 1))
        assertEquals(
            1L, BadgeEvaluator.evaluateAll(captures, emptyMap(), listOf(avant, apres))[BadgeCatalog.ESPECE_UNIQUE.id],
        )
        assertNull(BadgeEvaluator.evaluateAll(captures, emptyMap(), listOf(apres))[BadgeCatalog.ESPECE_UNIQUE.id])
    }

    @Test fun `la meme variante sous les deux noms ne compte qu'une fois`() {
        // 9 espèces à 1 variante (BEBE) et l'alisier en fleur sous ses deux noms : 10, pas 11.
        val captures = (101..109).map { capture(it, it.toLong(), Variante.BEBE.bit) } +
            listOf(capture(aria, 110, Variante.FLEUR.bit), capture(edulis, 111, Variante.FLEUR.bit))
        val (palier, def) = BadgeCatalog.VARIANTES_PALIERS.entries.first()
        val manquantes = palier - 11
        val enPlus = (201 until 201 + manquantes).map { capture(it, it.toLong(), Variante.BEBE.bit) }
        assertNull(BadgeEvaluator.evaluateVariantes(captures + enPlus) { true }[def.id])
        val derniere = capture(300, 300, Variante.BEBE.bit)
        assertEquals(300L, BadgeEvaluator.evaluateVariantes(captures + enPlus + derniere) { true }[def.id])
    }
}
