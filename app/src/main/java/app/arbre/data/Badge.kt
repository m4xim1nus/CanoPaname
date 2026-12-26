package app.arbre.data

/**
 * Définition d'un badge. Pas de table Room — le déblocage est calculé à partir
 * des captures par `BadgeEvaluator` (tous binaires : un critère franchi une
 * fois fige le `unlockedAt` sur la capture déclenchante).
 *
 * Deux origines : les badges **statiques** ([BadgeCatalog.ALL]) et deux familles
 * **dynamiques** dérivées du dataset — « Familier des … » (un genre avec ≥
 * [BadgeCatalog.GENRE_FAMILIER_MIN_SPECIES] espèces identifiées) et « Familier
 * du … » (les 20 arrondissements + 2 bois). Le catalogue complet =
 * [BadgeCatalog.full].
 *
 * Ajouter un badge statique : entrée dans [BadgeCatalog] + critère dans
 * `BadgeEvaluator` + icône dans `ui/badges/BadgeIcons.kt`.
 */
data class BadgeDef(
    val id: String,
    val label: String,
    val description: String,
    val category: BadgeCategory,
)

enum class BadgeCategory(val label: String) {
    DECOUVERTE("Découverte"),
    BOTANIQUE("Botanique"),
    GEOGRAPHIE("Géographie"),
    REMARQUABLES("Remarquables"),
    DEMESURE("Démesure"),
    VARIANTES("Variantes"),
}

/** État runtime d'un badge : déf + ts de déblocage figé, ou `null` si verrouillé. */
data class BadgeState(
    val def: BadgeDef,
    val unlockedAt: Long?,
) {
    val unlocked: Boolean get() = unlockedAt != null
}

object BadgeCatalog {

    /** Un genre obtient un badge « Familier des … » s'il a au moins ce nombre
     *  d'espèces **identifiées** (cf. distribution dataset : 26 genres). */
    const val GENRE_FAMILIER_MIN_SPECIES = 7

    const val FAMILIER_GENRE_PREFIX = "familier_genre_"
    const val FAMILIER_ARR_PREFIX = "familier_arr_"

    val PREMIERE_CAPTURE = BadgeDef(
        id = "premiere_capture",
        label = "Première capture",
        description = "Ton premier arbre révélé.",
        category = BadgeCategory.DECOUVERTE,
    )

    // Espèces ultra-rares : une espèce dont le nombre d'individus dans Paris
    // est exactement N. Seuils calés sur la distribution réelle du dataset
    // (≈ 237 espèces à 1 ind., 113 à 2, 75 à 3, 30 à 4, 35 à 5 — toutes
    // atteignables en tapant le bon pin gris).
    val ESPECE_UNIQUE = BadgeDef(
        id = "espece_unique",
        label = "Unique",
        description = "Une espèce dont il n'existe qu'un seul arbre dans Paris.",
        category = BadgeCategory.BOTANIQUE,
    )
    val ESPECE_COUPLE = BadgeDef(
        id = "espece_couple",
        label = "Couple",
        description = "Une espèce dont il n'existe que deux arbres dans Paris.",
        category = BadgeCategory.BOTANIQUE,
    )
    val ESPECE_TRINITE = BadgeDef(
        id = "espece_trinite",
        label = "Trinité",
        description = "Une espèce dont il n'existe que trois arbres dans Paris.",
        category = BadgeCategory.BOTANIQUE,
    )
    val ESPECE_QUATUOR = BadgeDef(
        id = "espece_quatuor",
        label = "Quatuor",
        description = "Une espèce dont il n'existe que quatre arbres dans Paris.",
        category = BadgeCategory.BOTANIQUE,
    )
    val ESPECE_QUINTETTE = BadgeDef(
        id = "espece_quintette",
        label = "Quintette",
        description = "Une espèce dont il n'existe que cinq arbres dans Paris.",
        category = BadgeCategory.BOTANIQUE,
    )

    /** Espèce → palier de rareté correspondant (compte exact 1..5), ou `null`. */
    val ESPECE_RARETE: Map<Int, BadgeDef> = mapOf(
        1 to ESPECE_UNIQUE,
        2 to ESPECE_COUPLE,
        3 to ESPECE_TRINITE,
        4 to ESPECE_QUATUOR,
        5 to ESPECE_QUINTETTE,
    )

    val GEANT = BadgeDef(
        id = "geant",
        label = "Géant",
        description = "Un arbre de plus de 30 m de haut.",
        category = BadgeCategory.DEMESURE,
    )
    val BONSAI = BadgeDef(
        id = "bonsai",
        label = "Bonsaï",
        description = "Un arbre de moins de 2 m de haut.",
        category = BadgeCategory.DEMESURE,
    )
    val VIEUX_SAGE = BadgeDef(
        id = "vieux_sage",
        label = "Vieux sage",
        description = "Un arbre de plus de 4 m de circonférence.",
        category = BadgeCategory.DEMESURE,
    )
    val JEUNE_POUSSE = BadgeDef(
        id = "jeune_pousse",
        label = "Jeune pousse",
        description = "Un arbre de moins de 10 cm de circonférence.",
        category = BadgeCategory.DEMESURE,
    )

    // Variantes. Critères indépendants du dataset, pour qu'un refresh ne les
    // reverrouille pas : « toutes » veut dire les six, pas les cases de l'espèce.
    val VARIANTE_PREMIERE = BadgeDef(
        id = "variante_premiere",
        label = "Autre visage",
        description = "Une première variante d'une espèce : en fleur, tout nu, bébé…",
        category = BadgeCategory.VARIANTES,
    )
    val VARIANTE_QUATRE_SAISONS = BadgeDef(
        id = "variante_quatre_saisons",
        label = "Quatre saisons",
        description = "Une même espèce en fleur, en fruits, en couleurs d'automne et toute nue.",
        category = BadgeCategory.VARIANTES,
    )
    val VARIANTE_BEBE_GEANT = BadgeDef(
        id = "variante_bebe_geant",
        label = "Du gland au chêne",
        description = "Un bébé et un géant de la même espèce.",
        category = BadgeCategory.VARIANTES,
    )
    val VARIANTE_TOUTES = BadgeDef(
        id = "variante_toutes",
        label = "Sous toutes les coutures",
        description = "Les six variantes d'une même espèce.",
        category = BadgeCategory.VARIANTES,
    )

    const val VARIANTES_PREFIX = "variantes_"

    /** Nombre total de variantes obtenues, toutes espèces confondues. */
    val VARIANTES_PALIERS: Map<Int, BadgeDef> = mapOf(
        25 to BadgeDef(
            id = "variantes_25",
            label = "Œil exercé",
            description = "25 variantes, toutes espèces confondues.",
            category = BadgeCategory.VARIANTES,
        ),
        100 to BadgeDef(
            id = "variantes_100",
            label = "Au fil des saisons",
            description = "100 variantes, toutes espèces confondues.",
            category = BadgeCategory.VARIANTES,
        ),
    )

    val VARIANTES: List<BadgeDef> =
        listOf(VARIANTE_PREMIERE, VARIANTE_QUATRE_SAISONS, VARIANTE_BEBE_GEANT, VARIANTE_TOUTES) +
            VARIANTES_PALIERS.values

    const val POKEDEX_PREFIX = "pokedex_"

    /** Paliers Pokédex (binaires). Couvrir 1..N pour débloquer pokedex_N. */
    val POKEDEX_THRESHOLDS: List<Int> = listOf(10, 20, 50, 100, 200, 500)

    fun pokedexBadgeId(threshold: Int): String = POKEDEX_PREFIX + threshold

    private val POKEDEX_LABELS: Map<Int, Pair<String, String>> = mapOf(
        10 to ("Promeneur curieux" to "Les 10 espèces les plus communes de Paris, capturées."),
        20 to ("Apprenti botaniste" to "Les 20 espèces les plus communes de Paris, capturées."),
        50 to ("Botaniste" to "Les 50 espèces les plus communes de Paris, capturées."),
        100 to ("Herboriste" to "Les 100 espèces les plus communes de Paris, capturées."),
        200 to ("Naturaliste" to "Les 200 espèces les plus communes de Paris, capturées."),
        500 to ("Dendrologue" to "Les 500 espèces les plus communes de Paris, capturées."),
    )

    /** Palier Pokédex → BadgeDef. */
    val POKEDEX: Map<Int, BadgeDef> = POKEDEX_THRESHOLDS.associateWith { n ->
        val (label, desc) = POKEDEX_LABELS.getValue(n)
        BadgeDef(
            id = pokedexBadgeId(n),
            label = label,
            description = desc,
            category = BadgeCategory.DECOUVERTE,
        )
    }

    /** Les badges statiques. Les familles « Familier » s'y ajoutent dans [full]. */
    val ALL: List<BadgeDef> = listOf(
        PREMIERE_CAPTURE,
        ESPECE_UNIQUE,
        ESPECE_COUPLE,
        ESPECE_TRINITE,
        ESPECE_QUATUOR,
        ESPECE_QUINTETTE,
        GEANT,
        BONSAI,
        VIEUX_SAGE,
        JEUNE_POUSSE,
    ) + POKEDEX_THRESHOLDS.map(POKEDEX::getValue) + VARIANTES

    /** Id stable d'un badge « Familier des … » à partir du genre latin. */
    fun genreBadgeId(genre: String): String =
        FAMILIER_GENRE_PREFIX + genre.lowercase().replace(' ', '_')

    /** Id stable d'un badge « Familier du … » à partir d'un ArrKey. */
    fun arrBadgeId(key: ArrKey): String = FAMILIER_ARR_PREFIX + key.idSlug()

    /**
     * Genres éligibles à un badge « Familier des … » (≥
     * [GENRE_FAMILIER_MIN_SPECIES] espèces identifiées), ordre count décroissant
     * puis latin. Le critère de comptage est `SpeciesIndex.genreCount` (exclut
     * les `unknownSpecies`).
     */
    fun familierGenres(speciesIndex: SpeciesIndex): List<String> =
        speciesIndex.allGenres()
            .filter { speciesIndex.genreCount(it) >= GENRE_FAMILIER_MIN_SPECIES }
            .sortedWith(compareByDescending<String> { speciesIndex.genreCount(it) }.thenBy { it })

    /** Badges « Familier des … » (un par genre éligible). */
    fun genreBadges(speciesIndex: SpeciesIndex, genreInfo: GenreInfoRepository): List<BadgeDef> =
        familierGenres(speciesIndex).map { genreBadge(it, genreInfo) }

    private fun genreBadge(genre: String, genreInfo: GenreInfoRepository): BadgeDef {
        val plural = frenchPluralLower(genreInfo.get(genre)?.nomFr ?: genre)
        return BadgeDef(
            id = genreBadgeId(genre),
            label = "Familier des $plural",
            description = "Toutes les espèces de $plural recensées à Paris, capturées.",
            category = BadgeCategory.BOTANIQUE,
        )
    }

    /** Badges « Familier du … » (un par ArrKey ayant au moins un arbre
     *  remarquable). Les arr sans remarquable sont absents du catalogue. */
    fun arrBadges(arrSpecies: ArrSpeciesIndex): List<BadgeDef> =
        arrSpecies.keysWithRemarquables.map(::arrBadge)

    private fun arrBadge(key: ArrKey): BadgeDef {
        val where = when (key) {
            is ArrKey.Paris -> "du ${key.label()} arrondissement"
            else -> "du ${key.label()}"
        }
        return BadgeDef(
            id = arrBadgeId(key),
            label = "Familier du ${key.label()}",
            description = "Tous les arbres remarquables $where, capturés.",
            category = BadgeCategory.GEOGRAPHIE,
        )
    }

    /**
     * Badges « Familier » qui existaient avec un classement passé et plus avec
     * le dataset courant (genre repassé sous le seuil, arrondissement sans
     * remarquable). Affichés seulement s'ils sont acquis.
     */
    fun retires(
        passes: List<Classement>,
        genreInfo: GenreInfoRepository,
        catalog: List<BadgeDef>,
    ): List<BadgeDef> {
        val presents = catalog.map { it.id }.toSet()
        val genres = passes.flatMap { it.genresFamiliers }.distinct().sorted()
        val arrs = passes.flatMap { it.remarquablesParArr.filterValues(Set<Long>::isNotEmpty).keys }
            .distinct().sortedBy { it.sortKey() }
        return (genres.map { genreBadge(it, genreInfo) } + arrs.map(::arrBadge))
            .filter { it.id !in presents }
    }

    /** Catalogue complet : statiques + Familier de genre + Familier d'arrondissement. */
    fun full(
        speciesIndex: SpeciesIndex,
        genreInfo: GenreInfoRepository,
        arrSpecies: ArrSpeciesIndex,
    ): List<BadgeDef> = ALL + genreBadges(speciesIndex, genreInfo) + arrBadges(arrSpecies)
}

/**
 * Pluriel français du nom vernaculaire d'un genre, minuscule initiale, pour les
 * libellés « Familier des chênes / bouleaux / érables ». Règle « -eau → -eaux »
 * + défaut « +s » : couvre les 26 genres à badge (seul irrégulier : Bouleau).
 */
private fun frenchPluralLower(nomFr: String): String {
    val plural = if (nomFr.endsWith("eau")) nomFr + "x" else nomFr + "s"
    return plural.replaceFirstChar { it.lowercase() }
}
