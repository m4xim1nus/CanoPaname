package app.arbre.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.ZoneOffset

/**
 * Ce que les badges dépendant du dataset ont besoin de savoir d'une version des
 * données : rang des espèces, espèces ultra-rares, espèces par genre, arbres
 * remarquables par arrondissement.
 *
 * Un refresh OpenData change ces listes, donc les critères. Pour qu'un badge
 * reste acquis, `BadgeRepository` évalue les captures avec le classement
 * [courant] **et** avec ceux des versions passées ([chargerPasses]), embarqués
 * dans l'APK. Rien n'est stocké côté utilisateur : le résultat survit à une
 * réinstallation et à un import de sauvegarde.
 *
 * Un classement passé ne juge que les captures de son époque ([fin]) : il
 * protège les badges déjà gagnés, il n'en facilite pas de nouveaux.
 *
 * Il les juge aussi avec les espèces de son époque ([espece]) : deux espèces
 * fusionnées depuis y comptent encore pour deux.
 */
class Classement(
    /** `speciesIndex` des espèces identifiées présentes à Paris, de la plus commune à la plus rare. */
    val rangs: List<Int>,
    /** `speciesIndex` → nombre d'arbres, pour les seules espèces à 1..5 individus. */
    val effectifsRares: Map<Int, Int>,
    /** Arbres remarquables de chaque arrondissement ; vide si la version ne les connaissait pas. */
    val remarquablesParArr: Map<ArrKey, Set<Long>>,
    /** Les captures à partir de cet instant ne comptent plus ; `null` = toutes comptent. */
    val fin: Long? = null,
    genreDe: (Int) -> String?,
) {
    private val connues: Set<Int> = rangs.toHashSet() + effectifsRares.keys

    /** L'espèce de la photo si ce classement la connaît, sinon celle où elle a été fusionnée. */
    fun espece(capture: Capture): Int =
        capture.speciesIndexEnregistre.takeIf { it in connues } ?: capture.speciesIndex

    /** Genre → espèces de [rangs]. Le genre d'un `speciesIndex` ne change jamais. */
    val especesParGenre: Map<String, Set<Int>> = buildMap<String, MutableSet<Int>> {
        for (sk in rangs) genreDe(sk)?.let { getOrPut(it) { HashSet() }.add(sk) }
    }

    /** Genres assez fournis pour porter un badge « Familier des … ». */
    val genresFamiliers: Set<String> =
        especesParGenre.filterValues { it.size >= BadgeCatalog.GENRE_FAMILIER_MIN_SPECIES }.keys

    companion object {
        /** Classement du dataset embarqué dans cette version de l'app. */
        fun courant(
            speciesIndex: SpeciesIndex,
            speciesInfo: SpeciesInfoRepository,
            arrSpecies: ArrSpeciesIndex,
        ): Classement {
            val rares = HashMap<Int, Int>()
            for (entry in speciesIndex.entries()) {
                val count = speciesInfo.get(entry.index)?.stats?.count ?: continue
                if (count in BadgeCatalog.ESPECE_RARETE) rares[entry.index] = count
            }
            return Classement(
                rangs = speciesIndex.entries()
                    .filter { it.isActive }
                    .sortedBy { it.pokedexNumber }
                    .map { it.index },
                effectifsRares = rares,
                remarquablesParArr = arrSpecies.keysWithRemarquables
                    .associateWith(arrSpecies::remarquableArbreIdsOf),
                genreDe = speciesIndex::genreOf,
            )
        }

        fun chargerPasses(
            context: Context,
            speciesIndex: SpeciesIndex,
            asset: String = "classements-passes.json",
        ): List<Classement> =
            parsePasses(context.assets.open(asset).bufferedReader().use { it.readText() }, speciesIndex)

        /** Format écrit par `archiver_classement` dans `tools/build_dataset.py`. */
        internal fun parsePasses(json: String, speciesIndex: SpeciesIndex): List<Classement> {
            val passes = JSONArray(json)
            return List(passes.length()) { i -> parse(passes.getJSONObject(i), speciesIndex) }
        }

        /** `fin` est le dernier jour qui compte encore. */
        private fun finDuJour(date: String): Long =
            LocalDate.parse(date).plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()

        private fun parse(o: JSONObject, speciesIndex: SpeciesIndex): Classement {
            val rares = HashMap<Int, Int>()
            val raresJson = o.getJSONObject("rares")
            for (count in raresJson.keys()) {
                val sks = raresJson.getJSONArray(count)
                for (i in 0 until sks.length()) rares[sks.getInt(i)] = count.toInt()
            }
            val remarquables = HashMap<ArrKey, Set<Long>>()
            val remarquablesJson = o.getJSONObject("remarquables")
            for (slug in remarquablesJson.keys()) {
                val key = slugToArrKey(slug) ?: continue
                val ids = remarquablesJson.getJSONArray(slug)
                remarquables[key] = (0 until ids.length()).mapTo(HashSet()) { ids.getLong(it) }
            }
            val rangs = o.getJSONArray("rangs")
            return Classement(
                rangs = List(rangs.length()) { rangs.getInt(it) },
                effectifsRares = rares,
                remarquablesParArr = remarquables,
                fin = if (o.has("fin")) finDuJour(o.getString("fin")) else null,
                genreDe = speciesIndex::genreOf,
            )
        }
    }
}
