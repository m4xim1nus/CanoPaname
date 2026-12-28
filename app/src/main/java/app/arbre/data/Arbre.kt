package app.arbre.data

/** Modèle d'arbre minimal aligné sur le dataset OpenData Paris `les-arbres`. */
data class Arbre(
    val id: Long,
    val genre: String,
    val espece: String,
    val varieteCultivar: String?,
    val nomCommun: String?,
    val hauteurM: Int?,
    val circonferenceCm: Int?,
    val remarquable: Boolean,
    val adresse: String?,
    val latitude: Double,
    val longitude: Double,
) {
    val nomAffichage: String
        get() = nomCommun ?: "$genre $espece"
}

/** Quels arbres montrer sur une carte filtrée. `fun interface` : appelé 220 000 fois, sans boxing. */
fun interface FiltreArbres {
    fun garde(arbreId: Long, sk: Int): Boolean

    /** Variante que la carte affiche sur un arbre gardé ; `null` = pion ordinaire. */
    fun variante(arbreId: Long, sk: Int): Variante? = null
}
