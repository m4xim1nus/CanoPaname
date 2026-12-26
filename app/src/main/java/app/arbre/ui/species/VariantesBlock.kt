package app.arbre.ui.species

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Map
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.arbre.data.EtatVariantes
import app.arbre.data.Variante
import app.arbre.data.isMonthInBitfield
import app.arbre.data.moisCourant
import app.arbre.ui.common.PhotoThumbnail
import app.arbre.ui.common.colonnesGrille
import app.arbre.ui.common.icone
import app.arbre.ui.theme.arbresColors
import java.io.File

private val MOIS_COMPLETS = listOf(
    "janvier", "février", "mars", "avril", "mai", "juin",
    "juillet", "août", "septembre", "octobre", "novembre", "décembre",
)

private val MOIS = listOf(
    "janv.", "févr.", "mars", "avr.", "mai", "juin", "juil.", "août", "sept.", "oct.", "nov.", "déc.",
)

/**
 * « avr. – mai », « déc. – mars », « toute l'année ». Plusieurs périodes sont
 * séparées par une virgule ; une période à cheval sur le Nouvel An reste entière.
 */
internal fun periode(bits: Int): String = periode(bits, MOIS, " – ")

/** Pour la synthèse vocale : « avril à mai ». */
internal fun periodeParlee(bits: Int): String = periode(bits, MOIS_COMPLETS, " à ")

private fun periode(bits: Int, noms: List<String>, a: String): String {
    val actifs = (1..12).filter { isMonthInBitfield(bits, it) }
    if (actifs.size == 12) return "toute l'année"
    fun precedent(m: Int) = if (m == 1) 12 else m - 1
    return actifs.filter { precedent(it) !in actifs }.joinToString(", ") { debut ->
        var fin = debut
        while (fin % 12 + 1 in actifs) fin = fin % 12 + 1
        if (fin == debut) noms[debut - 1] else noms[debut - 1] + a + noms[fin - 1]
    }
}

/**
 * Les variantes de l'espèce : celles qui manquent disent quand revenir. C'est le
 * seul endroit de l'app où une case vide se voit.
 *
 * @param photoDe photo où l'on voit la variante, `null` si aucune.
 * @param onChercher `null` quand aucun arbre n'en apporte une nouvelle en ce moment.
 */
@Composable
internal fun VariantesBlock(
    speciesIndex: Int,
    etat: EtatVariantes,
    photoDe: (Variante) -> File?,
    onPhotoClick: (Variante) -> Unit,
    onChercher: (() -> Unit)?,
) {
    val cases = etat.cases(speciesIndex)
    if (cases.isEmpty()) return
    val obtenues = etat.obtenues(speciesIndex)
    val complete = etat.complete(speciesIndex)
    val or = MaterialTheme.arbresColors.or
    Card(
        modifier = Modifier.fillMaxWidth(),
        border = if (complete) BorderStroke(2.dp, or) else null,
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Variantes", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                Text(
                    if (complete) "Carte complète" else "${obtenues.size} / ${cases.size}",
                    style = MaterialTheme.typography.titleSmall,
                    color = if (complete) MaterialTheme.arbresColors.orTexte else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            val colonnes = colonnesGrille()
            for (ligne in cases.chunked(colonnes)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (v in ligne) {
                        CaseVariante(
                            variante = v,
                            photo = photoDe(v),
                            indice = etat.moisDe(speciesIndex, v)?.let { mois ->
                                if (isMonthInBitfield(mois, moisCourant())) "en ce moment" else periode(mois)
                            } ?: "à trouver",
                            onClick = { onPhotoClick(v) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                    repeat(colonnes - ligne.size) { Spacer(Modifier.weight(1f)) }
                }
            }
            if (onChercher != null) {
                OutlinedButton(onClick = onChercher, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Outlined.Map, contentDescription = null, modifier = Modifier.size(20.dp))
                    Text("Où en trouver maintenant", modifier = Modifier.padding(start = 8.dp))
                }
            }
        }
    }
}

@Composable
private fun CaseVariante(
    variante: Variante,
    photo: File?,
    indice: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        val cadre = Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(8.dp))
        if (photo != null) {
            PhotoThumbnail(
                photoFile = photo,
                sampleSize = 4,
                modifier = cadre
                    .semantics { contentDescription = "Photo : ${variante.label}" }
                    .clickable(onClickLabel = "Agrandir", onClick = onClick),
            )
        } else {
            Box(
                modifier = cadre.background(MaterialTheme.colorScheme.surface),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painterResource(variante.icone),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.outline,
                    modifier = Modifier.fillMaxSize(0.4f),
                )
            }
        }
        Text(variante.label, style = MaterialTheme.typography.bodySmall, minLines = 1, maxLines = 2)
        if (photo == null) {
            Text(
                indice,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
