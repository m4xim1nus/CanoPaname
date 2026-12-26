package app.arbre.data

/**
 * Ce qu'une suppression de capture reverrouille **réellement**. Mêmes règles
 * que le déverrouillage : une capture de remarquable n'ouvre que cet arbre,
 * jamais son espèce ; une capture ordinaire ouvre l'espèce et le genre, et le
 * genre ouvre ses arbres à espèce indéterminée, `(G, sp.)`
 * ([SpeciesIndex.isDiscovered]).
 */
data class CaptureRelock(
    val remarquable: Boolean = false,
    /** Espèce identifiée. */
    val species: Boolean = false,
    val genre: Boolean = false,
    /** Le genre reverrouillé a des arbres `(G, sp.)`, qui se referment avec lui. */
    val unidentifiedTrees: Boolean = false,
)

fun relockAfterDeletion(
    capture: Capture,
    allCaptures: List<Capture>,
    speciesIndex: SpeciesIndex,
): CaptureRelock {
    val remaining = allCaptures.filter { it.id != capture.id }
    if (capture.remarquable) {
        return CaptureRelock(remarquable = remaining.none { it.remarquable && it.arbreId == capture.arbreId })
    }
    val remainingSks = remaining.filterNot { it.remarquable }.map { it.speciesIndex }.toSet()
    val entry = speciesIndex.get(capture.speciesIndex)
    if (entry == null || capture.speciesIndex in remainingSks) return CaptureRelock()
    val genreLost = !speciesIndex.genreHasAnyCapture(entry.genre, remainingSks)
    return CaptureRelock(
        species = !entry.unknownSpecies,
        genre = genreLost,
        unidentifiedTrees = genreLost && speciesIndex.entriesOfGenre(entry.genre).any { it.unknownSpecies },
    )
}
