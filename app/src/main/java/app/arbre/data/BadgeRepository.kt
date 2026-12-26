package app.arbre.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn

/**
 * Source unique du `Flow<List<BadgeState>>` consommé par `ProfileScreen`
 * (preview des derniers débloqués) et `BadgesScreen` (grille complète). Ré-émet
 * à chaque INSERT capture via le Flow Room sous-jacent.
 *
 * Le catalogue complet (statiques + familles dynamiques « Familier ») est
 * dérivé une fois du dataset ; `BadgeEvaluator` ne renvoie que les ts de
 * déblocage, qu'on zippe ici avec le catalogue.
 *
 * Les badges acquis avec un dataset passé le restent (cf. [Classement]).
 */
class BadgeRepository(
    private val captureRepo: CaptureRepository,
    private val arbreRepo: ArbreRepository,
    private val speciesInfoRepo: SpeciesInfoRepository,
    private val speciesIndex: SpeciesIndex,
    private val genreInfo: GenreInfoRepository,
    private val arrSpecies: ArrSpeciesIndex,
    private val classementsPasses: List<Classement>,
) {
    /** Catalogue complet, constant pour un dataset donné. */
    private val catalog: List<BadgeDef> by lazy {
        BadgeCatalog.full(speciesIndex, genreInfo, arrSpecies)
    }

    private val retires: List<BadgeDef> by lazy {
        BadgeCatalog.retires(classementsPasses, genreInfo, catalog)
    }

    private val classements: List<Classement> by lazy {
        classementsPasses + Classement.courant(speciesIndex, speciesInfoRepo, arrSpecies)
    }

    /**
     * Catalogue courant, suivi des badges retirés du catalogue mais acquis. Ceux
     * des variantes n'y figurent qu'une fois les variantes dévoilées au joueur.
     */
    fun badges(variantesPresentees: Flow<Boolean>): Flow<List<BadgeState>> =
        combine(captureRepo.toutesLesCaptures(), variantesPresentees) { captures, presentees ->
            val arbreIds = captures.map { it.arbreId }.toSet()
            val arbresById = arbreRepo.arbresParIds(arbreIds)
            val identifiee = { sk: Int -> speciesIndex.get(sk)?.unknownSpecies == false }
            val unlocks = BadgeEvaluator.evaluateAll(captures, arbresById, classements) +
                BadgeEvaluator.evaluateVariantes(captures, identifiee)
            val especes = captures.filter { !it.remarquable && identifiee(it.speciesIndex) }
                .distinctBy { it.speciesIndex }.size
            val visibles = catalog.filter {
                it.category != BadgeCategory.VARIANTES || (presentees && especes >= VARIANTES_MIN_ESPECES)
            }
            (visibles + retires.filter { it.id in unlocks })
                .map { def -> BadgeState(def = def, unlockedAt = unlocks[def.id]) }
        }.flowOn(Dispatchers.Default)
}
