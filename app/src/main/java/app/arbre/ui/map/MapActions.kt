package app.arbre.ui.map

import androidx.compose.ui.unit.IntSize
import app.arbre.data.Arbre
import app.arbre.data.Capture
import java.io.File

/** Navigation depuis la carte. Les entrées inutiles au mode filtré restent vides. */
class MapActions(
    val onArboretumClick: () -> Unit = {},
    val onRemarquablesClick: () -> Unit = {},
    val onProfileClick: () -> Unit = {},
    val onSpeciesClick: (Int) -> Unit = {},
    val onGenreClick: (String) -> Unit = {},
    val onRemarquableDetail: (Long) -> Unit = {},
    val onFirstSpeciesCapture: (Int) -> Unit = {},
)

/** Sorties de la fiche d'un arbre vers le reste de l'app. */
internal class ArbreSheetActions(
    val onCapturer: (Arbre) -> Unit,
    val onRequestLocation: () -> Unit,
    val onSpeciesClick: (Int) -> Unit,
    val onRemarquableDetail: (Long) -> Unit,
    /** Doit survivre à la fermeture de la fiche. */
    val onDeleteCapture: (Capture, File) -> Unit,
    /** `null` en mode filtré : pas de filtre rapide sur la carte jetable. */
    val onQuickFilter: ((QuickFilter) -> Unit)?,
    /** Taille de la fiche, à l'ouverture et à chaque changement (cf. [ArbreOuvertEffect]). */
    val onTaille: (IntSize) -> Unit,
)
