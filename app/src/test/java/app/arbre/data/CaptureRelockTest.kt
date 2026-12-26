package app.arbre.data

import app.arbre.ui.common.deleteCaptureMessage
import org.junit.Assert.assertEquals
import org.junit.Test

class CaptureRelockTest {

    private val robur = SpeciesEntry(1, "Quercus", "robur", pokedexNumber = 1)
    private val ilex = SpeciesEntry(2, "Quercus", "ilex", pokedexNumber = 2)
    private val quercusSp = SpeciesEntry(3, "Quercus", "sp.", unknownSpecies = true)
    private val ginkgo = SpeciesEntry(4, "Ginkgo", "biloba", pokedexNumber = 3)
    private val index = SpeciesIndex(listOf(robur, ilex, quercusSp, ginkgo))

    private fun capture(id: Long, species: SpeciesEntry, arbreId: Long = id, remarquable: Boolean = false) = Capture(
        id = id,
        arbreId = arbreId,
        speciesIndex = species.index,
        remarquable = remarquable,
        timestamp = id,
        latitudeDevice = 0.0,
        longitudeDevice = 0.0,
        photoPath = "",
        season = Season.SPRING,
    )

    private fun relock(deleted: Capture, vararg others: Capture) =
        relockAfterDeletion(deleted, listOf(deleted) + others, index)

    @Test
    fun une_autre_capture_de_l_espece_la_garde_ouverte() {
        assertEquals(CaptureRelock(), relock(capture(1, robur), capture(2, robur)))
    }

    @Test
    fun derniere_de_l_espece_le_genre_reste_ouvert() {
        assertEquals(CaptureRelock(species = true), relock(capture(1, robur), capture(2, ilex)))
        assertEquals(CaptureRelock(species = true), relock(capture(1, robur), capture(2, quercusSp)))
    }

    @Test
    fun derniere_du_genre_referme_aussi_ses_arbres_indetermines() {
        assertEquals(
            CaptureRelock(species = true, genre = true, unidentifiedTrees = true),
            relock(capture(1, robur), capture(2, ginkgo)),
        )
    }

    @Test
    fun genre_sans_espece_indeterminee() {
        assertEquals(CaptureRelock(species = true, genre = true), relock(capture(1, ginkgo)))
    }

    @Test
    fun espece_indeterminee_reste_ouverte_par_une_espece_soeur() {
        assertEquals(CaptureRelock(), relock(capture(1, quercusSp), capture(2, robur)))
    }

    @Test
    fun derniere_espece_indeterminee_referme_le_genre() {
        assertEquals(CaptureRelock(genre = true, unidentifiedTrees = true), relock(capture(1, quercusSp)))
    }

    @Test
    fun non_specifie_n_est_pas_annonce_comme_un_genre() {
        val unknown = SpeciesEntry(9, "Non spécifié", "sp.", unknownSpecies = true)
        val deleted = capture(1, unknown)
        val relock = relockAfterDeletion(deleted, listOf(deleted), SpeciesIndex(listOf(robur, unknown)))
        assertEquals(CaptureRelock(unidentifiedTrees = true), relock)
        assertEquals(
            "Les arbres à l'essence non spécifiée vont se reverrouiller. Action définitive.",
            deleteCaptureMessage(relock, "", "Non spécifié"),
        )
    }

    @Test
    fun une_capture_de_remarquable_ne_garde_pas_l_espece_ouverte() {
        assertEquals(
            CaptureRelock(species = true, genre = true, unidentifiedTrees = true),
            relock(capture(1, robur), capture(2, robur, remarquable = true)),
        )
    }

    @Test
    fun remarquable_reverrouille_seulement_a_sa_derniere_capture() {
        val deleted = capture(1, robur, arbreId = 10, remarquable = true)
        assertEquals(
            CaptureRelock(remarquable = true),
            relock(deleted, capture(2, robur), capture(3, robur, arbreId = 11, remarquable = true)),
        )
        assertEquals(CaptureRelock(), relock(deleted, capture(4, robur, arbreId = 10, remarquable = true)))
    }

    @Test
    fun texte_annonce_exactement_ce_qui_se_referme() {
        fun text(relock: CaptureRelock) = deleteCaptureMessage(relock, "Chêne vert", "Chêne")
        assertEquals("Elle sera retirée de ta galerie. Action définitive.", text(CaptureRelock()))
        assertEquals(
            "L'espèce « Chêne vert » va se reverrouiller. Action définitive.",
            text(CaptureRelock(species = true)),
        )
        assertEquals(
            "L'espèce « Chêne vert » va se reverrouiller, et le genre « Chêne » aussi, " +
                "avec ses arbres à espèce indéterminée. Action définitive.",
            text(CaptureRelock(species = true, genre = true, unidentifiedTrees = true)),
        )
        assertEquals(
            "Le genre « Chêne » va se reverrouiller, avec ses arbres à espèce indéterminée. Action définitive.",
            text(CaptureRelock(genre = true, unidentifiedTrees = true)),
        )
    }
}
