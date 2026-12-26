package app.arbre.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext

/** À demander au joueur juste après sa photo : laquelle de ces [saisons] y voit-on ? */
data class QuestionVariante(val captureId: Long, val speciesIndex: Int, val saisons: Set<Variante>)

/** Côté variantes, ce qu'une photo vient d'apporter et ce qu'il reste à demander. */
data class ApresPhoto(val taille: Variante?, val question: QuestionVariante?)

/** Source unique de l'état des variantes, pour tous les écrans et pour la carte. */
class VariantesRepository(
    catalogue: () -> VariantesCatalogue,
    private val captureRepo: CaptureRepository,
    private val speciesIndex: SpeciesIndex,
) {
    /** Paresseux : 37 000 arbres à lire, jamais sur le main thread. */
    private val catalogue by lazy(catalogue)

    fun etat(): Flow<EtatVariantes> = combine(
        captureRepo.capturedSpeciesIndices().distinctUntilChanged(),
        captureRepo.variantesParEspece().distinctUntilChanged(),
    ) { especes, obtenues ->
        val identifiees = especes.filterTo(HashSet()) { speciesIndex.get(it)?.unknownSpecies == false }
        EtatVariantes(catalogue, identifiees, obtenues)
    }.flowOn(Dispatchers.Default)

    /** À appeler une fois la capture enregistrée. Vide si l'espèce n'a pas (encore) de variantes. */
    suspend fun apresPhoto(event: CaptureEvent, mois: Int = moisCourant()): ApresPhoto {
        val etat = etat().first()
        val sk = event.speciesIndex
        return ApresPhoto(
            taille = event.nouvelleTaille?.takeIf { it in etat.obtenues(sk) },
            question = etat.saisonsPlausibles(sk, mois).takeIf { it.isNotEmpty() }
                ?.let { QuestionVariante(event.captureId, sk, it) },
        )
    }

    /** Filtre de carte : les arbres qui peuvent donner une des variantes de [aPrendre]. */
    suspend fun arbresPour(aPrendre: VariantesAPrendre): FiltreArbres =
        withContext(Dispatchers.Default) {
            val c = catalogue
            FiltreArbres { id, sk ->
                sk in aPrendre.especes || when (c.taille(id)) {
                    Variante.BEBE -> sk in aPrendre.bebes
                    Variante.GEANT -> sk in aPrendre.geants
                    else -> false
                }
            }
        }
}
