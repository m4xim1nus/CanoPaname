package app.arbre.ui.profile

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.arbre.data.ProgressionMetric
import app.arbre.data.WeekBucket
import app.arbre.data.WeeklySeries
import app.arbre.ui.common.formatCount
import app.arbre.ui.theme.arbresColors
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.max

/**
 * Sheet ouvert en touchant une barre de `ProgressionCard`. Affiche
 * l'histogramme hebdo des nouveautés liées à la métrique (cf. `ProgressionMetric`)
 * sur une fenêtre adaptative (max 16 semaines, cf. `rollingWindow`).
 *
 * Contrat de précharge : ce composable doit n'être monté que **si `series` est
 * déjà résolu** — sinon la 2e ouverture mesure faux (memo `feedback_compose_sheet`,
 * pattern « précharger AVANT d'afficher »). Côté `ProfileScreen`, le sheet
 * n'est ouvert que quand `openedSeries != null`.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProgressionHistorySheet(
    metric: ProgressionMetric,
    series: WeeklySeries,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                metric.label,
                style = MaterialTheme.typography.titleLarge,
            )
            Text(
                subtitleFor(series),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            WeeklyHistogram(series = series)
        }
    }
}

private fun subtitleFor(series: WeeklySeries): String {
    val n = series.weeks.size
    val nouv = series.totalNew
    val nouvLabel = if (nouv > 1) "${formatCount(nouv)} nouveautés" else "$nouv nouveauté"
    return when {
        n <= 1 -> "Sur la dernière semaine · +$nouvLabel"
        else -> "Sur les $n dernières semaines · +$nouvLabel"
    }
}

private val WEEK_LABEL_FORMATTER: DateTimeFormatter =
    DateTimeFormatter.ofPattern("d MMM", Locale.FRANCE)

/**
 * Une barre par semaine. Toucher une barre donne son détail au-dessus. La dernière
 * (semaine en cours) est à demi transparente pour signaler son caractère partiel.
 */
@Composable
private fun WeeklyHistogram(series: WeeklySeries) {
    val weeks = series.weeks
    if (weeks.isEmpty()) {
        Text(
            "Pas encore d'historique à afficher.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
        return
    }
    var choisie by remember { mutableStateOf<WeekBucket?>(null) }
    val maxCount = max(1, weeks.maxOf { it.count })
    Text(
        choisie?.detail() ?: "Touche une barre pour voir sa semaine.",
        style = MaterialTheme.typography.bodyMedium,
    )
    Column {
        Row(modifier = Modifier.fillMaxWidth().height(180.dp)) {
            for (bucket in weeks) {
                BarreSemaine(
                    bucket = bucket,
                    fraction = bucket.count.toFloat() / maxCount,
                    choisie = bucket == choisie,
                    onClick = { choisie = bucket },
                    modifier = Modifier.weight(1f),
                )
            }
        }
        HorizontalDivider()
        AxisLabels(weeks)
    }
}

private fun WeekBucket.detail(): String {
    val nouveautes = if (count > 1) "${formatCount(count)} nouveautés" else "$count nouveauté"
    return "Semaine du ${week.mondayDate().format(WEEK_LABEL_FORMATTER)} : $nouveautes"
}

/** Toute la hauteur est touchable, pas seulement la barre. */
@Composable
private fun BarreSemaine(
    bucket: WeekBucket,
    fraction: Float,
    choisie: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val couleur = if (choisie) MaterialTheme.colorScheme.primary else MaterialTheme.arbresColors.or
    Box(
        contentAlignment = Alignment.BottomCenter,
        modifier = modifier
            .fillMaxHeight()
            .selectable(selected = choisie, onClick = onClick)
            .semantics { contentDescription = bucket.detail() }
            .padding(horizontal = 2.dp),
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .fillMaxHeight(fraction)
                .background(couleur.copy(alpha = if (bucket.isCurrent) 0.5f else 1f)),
        )
    }
}

@Composable
private fun AxisLabels(weeks: List<WeekBucket>) {
    if (weeks.size < 2) return
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        for (texte in listOf("il y a ${weeks.size - 1} sem.", "cette semaine")) {
            Text(
                texte,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
