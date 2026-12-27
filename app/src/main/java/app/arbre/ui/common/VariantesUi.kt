package app.arbre.ui.common

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.arbre.R
import app.arbre.data.EtatVariantes
import app.arbre.data.Variante
import app.arbre.data.masque
import app.arbre.data.rememberOnboardingStore
import app.arbre.data.rememberVariantesRepository
import app.arbre.data.versVariantes
import kotlinx.coroutines.flow.combine

@get:DrawableRes
val Variante.icone: Int
    get() = when (this) {
        Variante.FLEUR -> R.drawable.ic_variante_fleur
        Variante.FRUITS -> R.drawable.ic_variante_fruits
        Variante.AUTOMNE -> R.drawable.ic_variante_automne
        Variante.NU -> R.drawable.ic_variante_nu
        Variante.BEBE -> R.drawable.ic_variante_bebe
        Variante.GEANT -> R.drawable.ic_variante_geant
    }

/** « en fleur, bébé » : pour le milieu d'une phrase. */
fun Iterable<Variante>.enToutesLettres(): String = joinToString(", ") { it.label.replaceFirstChar(Char::lowercase) }

/** L'état des variantes une fois calculé ; [etat] `null` = pas encore présentées au joueur. */
class VariantesLues(val etat: EtatVariantes?)

/**
 * `null` tant qu'il n'est pas calculé, et tant que les variantes n'ont pas été
 * présentées au joueur (cf. `VariantesPresentation`) : dans les deux cas, ne rien afficher.
 */
@Composable
fun rememberEtatVariantes(): EtatVariantes? = rememberVariantesLues()?.etat

/** Pour un écran qui attend ses données avant de composer sa liste : `null` = pas encore calculé. */
@Composable
fun rememberVariantesLues(): VariantesLues? {
    val repo = rememberVariantesRepository()
    val store = rememberOnboardingStore()
    val etat by remember(repo, store) {
        combine(repo.etat(), store.variantesPresentees) { etat, presentees -> VariantesLues(etat.takeIf { presentees }) }
    }.collectAsState(initial = null)
    return etat
}

/** Petites pastilles des variantes obtenues, posées sur une photo. À la ligne si la photo est étroite. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PastillesVariantes(variantes: Set<Variante>, modifier: Modifier = Modifier, taille: Dp = 18.dp) {
    FlowRow(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        for (v in variantes) {
            Icon(
                painter = painterResource(v.icone),
                contentDescription = v.label,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .size(taille)
                    .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.88f), CircleShape)
                    .padding(taille / 7),
            )
        }
    }
}

/** Cases à cocher, une par saison. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ChoixSaisons(saisons: Set<Variante>, cochees: Set<Variante>, onChange: (Set<Variante>) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (v in saisons) {
            val cochee = v in cochees
            FilterChip(
                selected = cochee,
                onClick = { onChange(if (cochee) cochees - v else cochees + v) },
                label = { Text(v.label) },
                leadingIcon = {
                    Icon(
                        painterResource(v.icone),
                        contentDescription = null,
                        modifier = Modifier.size(FilterChipDefaults.IconSize),
                    )
                },
            )
        }
    }
}

/**
 * Correction des étiquettes d'une photo. [saisons] = ce qu'on peut cocher à sa date,
 * [actuelles] = ce que la photo porte déjà, taille comprise.
 */
@Composable
fun EtiquettesDialog(
    saisons: Set<Variante>,
    actuelles: Set<Variante>,
    onConfirm: (Set<Variante>) -> Unit,
    onDismiss: () -> Unit,
) {
    val posees = remember { actuelles.filterTo(LinkedHashSet<Variante>()) { it.saison } }
    var cochees by remember { mutableStateOf<Set<Variante>>(posees) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Qu'est-ce qu'on y voit ?") },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.verticalScroll(rememberScrollState()),
            ) {
                // Une étiquette déjà posée reste là, même si l'espèce ou la date ne s'y prêtent pas.
                ChoixSaisons((saisons + posees).masque().versVariantes(), cochees) { cochees = it }
                val taille = actuelles.firstOrNull { !it.saison }
                Text(
                    if (taille != null) {
                        "${taille.label} : reconnu d'après les mesures de la Ville."
                    } else {
                        "Bébé et géant sont reconnus tout seuls, d'après les mesures de la Ville."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = { TextButton(onClick = { onConfirm(cochees) }) { Text("Enregistrer") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Annuler") } },
    )
}
