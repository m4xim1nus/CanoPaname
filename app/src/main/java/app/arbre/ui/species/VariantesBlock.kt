package app.arbre.ui.species

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Map
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.arbre.data.EtatVariantes
import app.arbre.data.Variante
import app.arbre.data.isMonthInBitfield
import app.arbre.data.moisCourant
import app.arbre.ui.common.PhotoThumbnail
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
 * Les variantes de l'espèce, sur une ligne de petites vignettes. Absent tant qu'aucune
 * n'est obtenue. C'est le seul endroit de l'app où une case vide se voit : la toucher
 * dit quand revenir.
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
    val obtenues = etat.obtenues(speciesIndex)
    if (obtenues.isEmpty()) return
    val cases = etat.cases(speciesIndex)
    val complete = etat.complete(speciesIndex)
    var expliquee by rememberSaveable(speciesIndex) { mutableStateOf<Variante?>(null) }
    Card(
        modifier = Modifier.fillMaxWidth(),
        border = if (complete) BorderStroke(2.dp, MaterialTheme.arbresColors.or) else null,
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Variantes", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                Text(
                    if (complete) "Carte complète" else "${obtenues.size} / ${cases.size}",
                    style = MaterialTheme.typography.titleSmall,
                    color = if (complete) MaterialTheme.arbresColors.orTexte else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (v in cases) {
                    val cadre = Modifier.weight(1f, fill = false).widthIn(max = VIGNETTE_MAX).aspectRatio(1f)
                        .clip(RoundedCornerShape(8.dp))
                    val photo = photoDe(v)
                    if (photo != null) {
                        VignetteObtenue(v, photo, onClick = { onPhotoClick(v) }, modifier = cadre)
                    } else {
                        VignetteVide(
                            variante = v,
                            quand = indice(etat.moisDe(speciesIndex, v), ::periodeParlee),
                            choisie = v == expliquee,
                            onClick = { expliquee = v.takeUnless { it == expliquee } },
                            modifier = cadre,
                        )
                    }
                }
            }
            expliquee?.takeIf { it in cases && photoDe(it) == null }?.let { v ->
                val mois = etat.moisDe(speciesIndex, v)
                Text(
                    "${v.label} : ${indice(mois, ::periode)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.semantics {
                        contentDescription = "${v.label} : ${indice(mois, ::periodeParlee)}"
                        liveRegion = LiveRegionMode.Polite
                    },
                )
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

/** Six de front tiennent toujours : elles rétrécissent sur un écran étroit. */
private val VIGNETTE_MAX = 52.dp

/** « déc. – mars, en ce moment » ; [mois] `null` pour une taille, qui n'a pas de saison. */
private fun indice(mois: Int?, enClair: (Int) -> String): String = when {
    mois == null -> "à trouver"
    isMonthInBitfield(mois, moisCourant()) -> "${enClair(mois)}, en ce moment"
    else -> enClair(mois)
}

/** La photo, et l'icône de la variante dans un coin. */
@Composable
private fun VignetteObtenue(variante: Variante, photo: File, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .clickable(onClickLabel = "Agrandir", onClick = onClick)
            .semantics { contentDescription = "Photo : ${variante.label}" },
    ) {
        PhotoThumbnail(photoFile = photo, sampleSize = 8, modifier = Modifier.fillMaxSize())
        Icon(
            painterResource(variante.icone),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(2.dp)
                .size(20.dp)
                .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.88f), CircleShape)
                .padding(3.dp),
        )
    }
}

@Composable
private fun VignetteVide(
    variante: Variante,
    quand: String,
    choisie: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .background(MaterialTheme.colorScheme.surface)
            .then(
                if (choisie) {
                    Modifier.border(1.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(8.dp))
                } else {
                    Modifier
                },
            )
            .clickable(onClickLabel = "Détails", onClick = onClick)
            .semantics { contentDescription = "Il manque : ${variante.label}, $quand" },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painterResource(variante.icone),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.outline,
            modifier = Modifier.fillMaxSize(0.5f),
        )
    }
}
