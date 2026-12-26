package app.arbre.ui.common

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import app.arbre.data.Capture
import app.arbre.data.CaptureRelock
import app.arbre.data.relockAfterDeletion
import app.arbre.data.rememberCaptureRepository
import app.arbre.data.rememberGenreInfoRepository
import app.arbre.data.rememberSpeciesIndex

/**
 * Confirmation de suppression d'une capture : annonce ce qui va se
 * reverrouiller ([relockAfterDeletion]) et le transmet à [onConfirm], pour que
 * l'écran sache s'il doit se fermer. N'apparaît qu'une fois les captures lues
 * (quelques ms) : le texte ne change pas sous les yeux.
 */
@Composable
fun DeleteCaptureDialog(
    capture: Capture,
    onConfirm: (CaptureRelock) -> Unit,
    onDismiss: () -> Unit,
) {
    val captureRepo = rememberCaptureRepository()
    val speciesIndex = rememberSpeciesIndex()
    val genreInfoRepo = rememberGenreInfoRepository()
    val captures by remember(captureRepo) { captureRepo.toutesLesCaptures() }.collectAsState(initial = null)
    val relock = relockAfterDeletion(capture, captures ?: return, speciesIndex)
    val entry = speciesIndex.get(capture.speciesIndex)
    val genre = entry?.genre.orEmpty()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Supprimer cette photo ?") },
        text = {
            Text(
                deleteCaptureMessage(
                    relock = relock,
                    speciesName = entry?.displayNomCommun.orEmpty(),
                    genreName = genreInfoRepo.get(genre)?.nomFr ?: genre,
                ),
            )
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(relock) }) {
                Text(
                    "Supprimer",
                    color = MaterialTheme.colorScheme.error,
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Annuler") }
        },
    )
}

internal fun deleteCaptureMessage(relock: CaptureRelock, speciesName: String, genreName: String): String {
    val trees = if (relock.unidentifiedTrees) ", avec ses arbres à espèce indéterminée" else ""
    val consequence = when {
        relock.remarquable -> "Cet arbre remarquable va se reverrouiller."
        relock.species && relock.genre ->
            "L'espèce « $speciesName » va se reverrouiller, et le genre « $genreName » aussi$trees."
        relock.species -> "L'espèce « $speciesName » va se reverrouiller."
        relock.genre -> "Le genre « $genreName » va se reverrouiller$trees."
        relock.unidentifiedTrees -> "Les arbres à l'essence non spécifiée vont se reverrouiller."
        else -> "Elle sera retirée de ta galerie."
    }
    return "$consequence Action définitive."
}
