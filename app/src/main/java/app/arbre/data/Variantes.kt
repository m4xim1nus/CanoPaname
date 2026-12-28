package app.arbre.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * Variantes d'une espèce : les états dans lesquels on peut photographier ses
 * arbres. Elles se collectionnent **par espèce** (n'importe quel platane en
 * fleur remplit la case « en fleur » du platane) et enrichissent sa carte de
 * l'Arboretum, sans rien ajouter au catalogue.
 *
 * - Les quatre **saisons** sont déclarées par le joueur, sur sa photo.
 * - Les deux **tailles** sont reconnues seules, d'après l'arbre photographié.
 *
 * Elles restent invisibles avant [VARIANTES_MIN_ESPECES] espèces capturées : un
 * débutant ne voit ni case, ni bouton, ni question.
 *
 * [bit] est persisté dans `CaptureEntity.variants` et dans les sauvegardes :
 * **ne jamais le changer**, ajouter à la fin.
 */
enum class Variante(val bit: Int, val label: String, val saison: Boolean) {
    FLEUR(1, "En fleur", saison = true),
    FRUITS(2, "En fruits", saison = true),
    AUTOMNE(4, "Couleurs d'automne", saison = true),
    NU(8, "Tout nu", saison = true),
    BEBE(16, "Bébé", saison = false),
    GEANT(32, "Géant", saison = false);

    companion object {
        val SAISONS: Set<Variante> = entries.filterTo(LinkedHashSet()) { it.saison }
        val MASQUE_SAISONS: Int = SAISONS.masque()
        val MASQUE_TOUTES: Int = entries.masque()
        val MASQUE_TAILLES: Int = MASQUE_TOUTES xor MASQUE_SAISONS
    }
}

const val VARIANTES_MIN_ESPECES = 10

/** En dessous, une carte complète n'a rien d'un exploit : pas de dorure. */
const val CARTE_DOREE_MIN_CASES = 3

fun Iterable<Variante>.masque(): Int = fold(0) { bits, v -> bits or v.bit }

fun Int.versVariantes(): Set<Variante> =
    if (this == 0) emptySet() else Variante.entries.filterTo(LinkedHashSet()) { this and it.bit != 0 }

fun moisCourant(): Int = LocalDate.now().monthValue

/** Mois (1-12) où une photo a été prise, à l'heure du téléphone comme [moisCourant]. */
fun moisDeLaPhoto(timestamp: Long): Int = Instant.ofEpochMilli(timestamp).atZone(ZoneId.systemDefault()).monthValue

/** Le mois d'avant et celui d'après comptent aussi : l'année peut être en avance ou en retard. */
private fun Int.avecUnMoisDeMarge(): Int = (this or (this shl 1) or (this shr 1) or (this shr 11) or (this shl 11)) and 0xFFF

private fun mois(vararg numeros: Int): Int = numeros.fold(0) { bits, m -> bits or (1 shl (m - 1)) }

// À Paris, toutes espèces confondues. Volontairement large : c'est le joueur qui
// tranche, sur sa photo.
private val MOIS_AUTOMNE = mois(10, 11)
private val MOIS_NU = mois(12, 1, 2, 3)

/** Comportement du feuillage ; inconnu = absent de `variantes.json`. */
enum class Feuillage { CADUC, MARCESCENT, PERSISTANT }

/**
 * Ce qui est possible, espèce par espèce et arbre par arbre. Lu dans
 * `variantes.json` (écrit par `tools/variantes.py`, qui définit bébé et géant),
 * et dans les calendriers de `species-info.json`.
 */
class VariantesCatalogue(
    private val calendrierDe: (sk: Int) -> Calendrier,
    private val feuillages: Map<Int, Feuillage>,
    private val bebes: Tailles,
    private val geants: Tailles,
) {
    /** Bitfields de mois, bit 0 = janvier (cf. [isMonthInBitfield]). */
    class Calendrier(val floraison: Int?, val fructification: Int?)

    /** [especes] où un arbre ordinaire a cette taille ; [arbres] triés. */
    class Tailles(val especes: Set<Int>, private val arbres: LongArray) {
        operator fun contains(arbreId: Long): Boolean = arbres.binarySearch(arbreId) >= 0
    }

    /** Les cases de l'espèce : seulement celles que l'on sait atteignables. */
    fun cases(sk: Int): Set<Variante> = Variante.entries.filterTo(LinkedHashSet()) { v ->
        when (v) {
            Variante.BEBE -> sk in bebes.especes
            Variante.GEANT -> sk in geants.especes
            else -> moisDe(sk, v) != null
        }
    }

    /** Mois où la saison [v] se voit sur l'espèce ; `null` si elle n'existe pas ou si on l'ignore. */
    fun moisDe(sk: Int, v: Variante): Int? = when (v) {
        Variante.FLEUR -> calendrierDe(sk).floraison
        Variante.FRUITS -> calendrierDe(sk).fructification
        Variante.AUTOMNE -> MOIS_AUTOMNE.takeIf {
            feuillages[sk] == Feuillage.CADUC || feuillages[sk] == Feuillage.MARCESCENT
        }
        Variante.NU -> MOIS_NU.takeIf { feuillages[sk] == Feuillage.CADUC }
        Variante.BEBE, Variante.GEANT -> null
    }

    fun enSaison(sk: Int, v: Variante, mois: Int): Boolean =
        moisDe(sk, v)?.let { isMonthInBitfield(it, mois) } == true

    /**
     * Saisons que le joueur peut poser sur une photo de l'espèce prise en [mois], à un
     * mois près. Plus que ses cases, car nos calendriers ont des trous : une floraison
     * inconnue reste possible toute l'année ; mais jamais un if tout nu.
     */
    fun saisonsDeclarables(sk: Int, mois: Int): Set<Variante> {
        val selonFeuillage = when (feuillages[sk]) {
            Feuillage.PERSISTANT -> setOf(Variante.FLEUR, Variante.FRUITS)
            Feuillage.MARCESCENT -> setOf(Variante.FLEUR, Variante.FRUITS, Variante.AUTOMNE)
            Feuillage.CADUC, null -> Variante.SAISONS
        }
        return selonFeuillage.filterTo(LinkedHashSet()) { v ->
            val quand = when (v) {
                Variante.AUTOMNE -> MOIS_AUTOMNE
                Variante.NU -> MOIS_NU
                else -> moisDe(sk, v)
            }
            quand == null || isMonthInBitfield(quand.avecUnMoisDeMarge(), mois)
        }
    }

    fun taille(arbreId: Long): Variante? = when (arbreId) {
        in bebes -> Variante.BEBE
        in geants -> Variante.GEANT
        else -> null
    }

    /**
     * Taille à inscrire sur une photo de l'espèce [sk] prise sur [arbre], tel qu'il est
     * en base. La Ville réutilise ses numéros et remesure ses arbres, alors que la base
     * garde les mesures d'un arbre capturé (cf. `diffArbres`) : si l'espèce ou la
     * circonférence ne colle plus, la photo montre autre chose que le catalogue.
     */
    fun tailleReconnue(arbre: Arbre, skArbre: Int?, sk: Int): Variante? {
        val circonference = arbre.circonferenceCm ?: return null
        return taille(arbre.id)?.takeIf { taille ->
            skArbre == sk && when (taille) {
                Variante.BEBE -> circonference <= BEBE_MAX_CM
                else -> circonference >= GEANT_MIN_CM
            }
        }
    }

    companion object {
        // Mêmes seuils que `tools/variantes.py`.
        private const val BEBE_MAX_CM = 25
        private const val GEANT_MIN_CM = 150

        fun load(context: Context, infos: SpeciesInfoRepository, asset: String = "variantes.json") =
            parse(context.assets.open(asset).bufferedReader().use { it.readText() }) { sk ->
                val attributs = infos.get(sk)?.attributes
                Calendrier(attributs?.floraison, attributs?.fructification)
            }

        internal fun parse(json: String, calendrierDe: (Int) -> Calendrier): VariantesCatalogue {
            val racine = JSONObject(json)
            val parCode = racine.getJSONObject("feuillage")
            val feuillages = HashMap<Int, Feuillage>()
            for ((code, f) in listOf(
                "c" to Feuillage.CADUC, "m" to Feuillage.MARCESCENT, "p" to Feuillage.PERSISTANT,
            )) {
                parCode.getJSONArray(code).ints().associateWithTo(feuillages) { f }
            }
            return VariantesCatalogue(
                calendrierDe, feuillages,
                bebes = tailles(racine.getJSONObject("bebes")),
                geants = tailles(racine.getJSONObject("geants")),
            )
        }

        private fun tailles(o: JSONObject): Tailles {
            val ids = o.getJSONArray("ids")
            return Tailles(o.getJSONArray("sks").ints().toSet(), LongArray(ids.length()) { ids.getLong(it) })
        }

        private fun JSONArray.ints(): List<Int> = List(length()) { getInt(it) }
    }
}

/** Ce qu'il reste à prendre en ce moment, prêt à filtrer la carte. */
data class VariantesAPrendre(
    /** Espèces dont tous les arbres sont à voir, avec la saison manquante en cours (la 1re s'il y en a plusieurs). */
    val saisons: Map<Int, Variante>,
    /** Espèces dont seuls les bébés, ou les géants, sont à voir. */
    val bebes: Set<Int>,
    val geants: Set<Int>,
    /** Les états concernés, pour les nommer. */
    val variantes: Set<Variante>,
) {
    val rien: Boolean get() = variantes.isEmpty()

    /**
     * Ce que la carte montre sur un arbre de l'espèce [sk] et de cette [taille] ; `null` =
     * rien à y prendre. La taille d'abord : bien plus rare qu'une saison, qui se voit sur
     * toute l'espèce.
     */
    fun surUnArbre(sk: Int, taille: Variante?): Variante? =
        taille?.takeIf { sk in if (it == Variante.BEBE) bebes else geants } ?: saisons[sk]
}

/** Où en est le joueur. Pur, recalculé à chaque capture ou étiquette. */
class EtatVariantes(
    private val catalogue: VariantesCatalogue,
    /** Espèces identifiées capturées (hors remarquables). */
    private val especes: Set<Int>,
    /** Masque des variantes obtenues, toutes photos de l'espèce confondues. */
    private val obtenues: Map<Int, Int>,
) {
    /** Faux pour un débutant : rien des variantes ne doit alors s'afficher. */
    val actives: Boolean get() = especes.size >= VARIANTES_MIN_ESPECES

    val nbEspeces: Int get() = especes.size

    /** Les variantes de l'espèce peuvent s'afficher. */
    operator fun contains(sk: Int): Boolean = actives && sk in especes

    fun obtenues(sk: Int): Set<Variante> =
        if (actives && sk in especes) (obtenues[sk] ?: 0).versVariantes() else emptySet()

    /** Cases de la fiche : les possibles, plus celles obtenues hors de nos données. */
    fun cases(sk: Int): Set<Variante> {
        val masque = catalogue.cases(sk).masque() or obtenues(sk).masque()
        return if (actives && sk in especes) masque.versVariantes() else emptySet()
    }

    fun manquantes(sk: Int): Set<Variante> =
        if (actives && sk in especes) catalogue.cases(sk) - obtenues(sk) else emptySet()

    /** Carte dorée. */
    fun complete(sk: Int): Boolean =
        cases(sk).size >= CARTE_DOREE_MIN_CASES && manquantes(sk).isEmpty()

    fun moisDe(sk: Int, v: Variante): Int? = catalogue.moisDe(sk, v)

    /** Saisons que le joueur peut poser sur une photo prise en [mois] ; vide tant que les variantes sont cachées. */
    fun saisonsDeclarables(sk: Int, mois: Int): Set<Variante> =
        if (actives && sk in especes) catalogue.saisonsDeclarables(sk, mois) else emptySet()

    /** Saisons manquantes que le calendrier rend plausibles sur une photo prise en [mois]. */
    fun saisonsPlausibles(sk: Int, mois: Int): Set<Variante> =
        manquantes(sk).filterTo(LinkedHashSet()) { catalogue.enSaison(sk, it, mois) }

    /** Ce que cet arbre-là, de l'espèce [sk], peut apporter aujourd'hui. */
    fun aPrendreSur(arbre: Arbre, sk: Int, mois: Int): Set<Variante> {
        val taille = catalogue.tailleReconnue(arbre, skArbre = sk, sk = sk)?.takeIf { it in manquantes(sk) }
        return saisonsPlausibles(sk, mois) + listOfNotNull(taille)
    }

    fun aPrendre(mois: Int, parmi: Set<Int> = especes): VariantesAPrendre {
        val enSaison = HashMap<Int, Variante>()
        val bebes = HashSet<Int>()
        val geants = HashSet<Int>()
        val variantes = HashSet<Variante>()
        for (sk in parmi) {
            val manquantes = manquantes(sk)
            val saisons = saisonsPlausibles(sk, mois)
            saisons.minOrNull()?.let { enSaison[sk] = it }
            if (Variante.BEBE in manquantes) bebes += sk
            if (Variante.GEANT in manquantes) geants += sk
            variantes += saisons
            variantes += manquantes.filterNot { it.saison }
        }
        return VariantesAPrendre(enSaison, bebes, geants, variantes.masque().versVariantes())
    }
}
