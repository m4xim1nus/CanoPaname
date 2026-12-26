package app.arbre.ui.remarquables

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.unit.dp
import app.arbre.data.Arbre
import app.arbre.data.ArrKey
import app.arbre.data.headerLabel
import app.arbre.data.parseArrKey
import app.arbre.data.sortKey
import app.arbre.data.rememberArbreRepository
import app.arbre.data.rememberCaptureRepository
import app.arbre.data.resolvedFile
import app.arbre.R
import app.arbre.ui.common.CocheOnglet
import app.arbre.ui.common.EmptyState
import app.arbre.ui.common.PhotoThumbnail
import app.arbre.ui.theme.arbresColors
import androidx.compose.foundation.Image
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import java.io.File
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RemarquablesScreen(
    onBack: () -> Unit,
    onRemarquableClick: (Long) -> Unit = {},
) {
    val arbreRepo = rememberArbreRepository()
    val captureRepo = rememberCaptureRepository()

    // Liste statique côté DB — pas de Flow, le set ne change pas au runtime.
    // Partout ici, `null` = pas encore lu : rien n'est composé avant, sinon l'état
    // vide clignote et la position de défilement se perd au retour.
    var remarquablesLus by remember { mutableStateOf<List<Arbre>?>(null) }
    LaunchedEffect(Unit) {
        remarquablesLus = arbreRepo.arbresRemarquables()
    }

    val capturesLues by captureRepo.capturesRemarquables().collectAsState(initial = null)
    val tousRemarquables = remarquablesLus.orEmpty()
    val capturesRemarquables = capturesLues.orEmpty()
    val capturedIds = remember(capturesRemarquables) { capturesRemarquables.mapTo(HashSet()) { it.arbreId } }

    val ctx = LocalContext.current
    val firstPhotoByArbreId: Map<Long, File> = remember(capturesRemarquables, ctx) {
        capturesRemarquables
            .groupBy { it.arbreId }
            .mapValues { (_, caps) -> caps.minBy { it.timestamp }.resolvedFile(ctx) }
    }
    val lastCaptureTsByArbreId: Map<Long, Long> = remember(capturesRemarquables) {
        capturesRemarquables
            .groupBy { it.arbreId }
            .mapValues { (_, caps) -> caps.maxOf { it.timestamp } }
    }

    val total = tousRemarquables.size
    val nbDecouverts = tousRemarquables.count { it.id in capturedIds }

    // `rememberSaveable` : conserver le mode au retour de la fiche-arbre.
    var viewMode by rememberSaveable { mutableStateOf(RemarquablesViewMode.CATALOGUE) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Remarquables") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Retour")
                    }
                },
            )
        },
    ) { padding ->
        if (remarquablesLus == null || capturesLues == null) return@Scaffold
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            HeaderCard(
                nbDecouverts = nbDecouverts,
                total = total,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp),
            )
            ViewModeSelector(
                current = viewMode,
                onSelect = { viewMode = it },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            )
            when (viewMode) {
                RemarquablesViewMode.CATALOGUE -> CatalogueView(
                    tousRemarquables = tousRemarquables,
                    capturedIds = capturedIds,
                    firstPhotoByArbreId = firstPhotoByArbreId,
                    onRemarquableClick = onRemarquableClick,
                )
                RemarquablesViewMode.MES_CAPTURES -> MesCapturesView(
                    tousRemarquables = tousRemarquables,
                    capturedIds = capturedIds,
                    firstPhotoByArbreId = firstPhotoByArbreId,
                    lastCaptureTsByArbreId = lastCaptureTsByArbreId,
                    onRemarquableClick = onRemarquableClick,
                )
            }
        }
    }
}

private enum class RemarquablesViewMode { CATALOGUE, MES_CAPTURES }

@Composable
private fun ViewModeSelector(
    current: RemarquablesViewMode,
    onSelect: (RemarquablesViewMode) -> Unit,
    modifier: Modifier = Modifier,
) {
    SingleChoiceSegmentedButtonRow(modifier = modifier) {
        SegmentedButton(
            selected = current == RemarquablesViewMode.CATALOGUE,
            onClick = { onSelect(RemarquablesViewMode.CATALOGUE) },
            shape = SegmentedButtonDefaults.itemShape(0, 2),
            icon = { CocheOnglet(current == RemarquablesViewMode.CATALOGUE) },
        ) { Text(stringResource(R.string.segment_catalogue)) }
        SegmentedButton(
            selected = current == RemarquablesViewMode.MES_CAPTURES,
            onClick = { onSelect(RemarquablesViewMode.MES_CAPTURES) },
            shape = SegmentedButtonDefaults.itemShape(1, 2),
            icon = { CocheOnglet(current == RemarquablesViewMode.MES_CAPTURES) },
        ) { Text(stringResource(R.string.segment_mes_captures)) }
    }
}

@Composable
private fun MesCapturesView(
    tousRemarquables: List<Arbre>,
    capturedIds: Set<Long>,
    firstPhotoByArbreId: Map<Long, File>,
    lastCaptureTsByArbreId: Map<Long, Long>,
    onRemarquableClick: (Long) -> Unit,
) {
    val decouverts = remember(tousRemarquables, capturedIds) {
        tousRemarquables.filter { it.id in capturedIds }
            .sortedByDescending { lastCaptureTsByArbreId[it.id] ?: 0L }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (decouverts.isNotEmpty()) {
            item { SectionHeader("Découverts (${decouverts.size}/${tousRemarquables.size})") }
            items(decouverts, key = { it.id }) { arbre ->
                DiscoveredCard(
                    arbre = arbre,
                    photoFile = firstPhotoByArbreId[arbre.id],
                    captureTs = lastCaptureTsByArbreId[arbre.id],
                    onClick = { onRemarquableClick(arbre.id) },
                )
            }
        } else {
            item { RemarquablesEmptyState() }
        }
    }
}

/**
 * Vue annuaire : `LazyColumn` groupé par arrondissement avec `stickyHeader`
 * (1er → 20e, Bois de Vincennes/Boulogne, Hors Paris), tri intra-section
 * alpha genre/espèce. Permet de chasser arr par arr.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CatalogueView(
    tousRemarquables: List<Arbre>,
    capturedIds: Set<Long>,
    firstPhotoByArbreId: Map<Long, File>,
    onRemarquableClick: (Long) -> Unit,
) {
    val sections: List<ArrSection> = remember(tousRemarquables) {
        tousRemarquables
            .groupBy { parseArrKey(it.adresse) }
            .map { (key, arbres) ->
                ArrSection(
                    key = key,
                    arbres = arbres.sortedWith(
                        compareBy(
                            { it.genre.lowercase() },
                            { it.espece.lowercase() },
                            { it.id },
                        )
                    ),
                )
            }
            .sortedBy { it.key.sortKey() }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // `for` (pas `forEach`) : `stickyHeader` est une extension du
        // LazyListScope, qu'une lambda de `forEach` masquerait.
        for (section in sections) {
            stickyHeader(key = "header-${section.key.sortKey()}") {
                ArrondissementHeader(
                    label = section.key.headerLabel(),
                    captured = section.arbres.count { it.id in capturedIds },
                    total = section.arbres.size,
                )
            }
            items(section.arbres, key = { it.id }) { arbre ->
                val discovered = arbre.id in capturedIds
                val photoFile = if (discovered) firstPhotoByArbreId[arbre.id] else null
                Box(modifier = Modifier.padding(horizontal = 16.dp)) {
                    if (discovered) {
                        DiscoveredCard(
                            arbre = arbre,
                            photoFile = photoFile,
                            captureTs = null,
                            onClick = { onRemarquableClick(arbre.id) },
                        )
                    } else {
                        LockedRemarquableCard()
                    }
                }
            }
        }
    }
}

private data class ArrSection(
    val key: ArrKey,
    val arbres: List<Arbre>,
)

@Composable
private fun ArrondissementHeader(label: String, captured: Int, total: Int) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        tonalElevation = 2.dp,
        color = MaterialTheme.colorScheme.surface,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                label,
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.weight(1f),
            )
            Text(
                "$captured / $total",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun LockedRemarquableCard() {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface,
        ),
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            PlaceholderThumbnail(modifier = Modifier.size(72.dp))
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    "???",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Image(
                        painter = painterResource(R.drawable.ic_remarquable_badge),
                        contentDescription = null,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        "Remarquable",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.arbresColors.remarquableTexte,
                    )
                }
            }
        }
    }
}

@Composable
private fun HeaderCard(
    nbDecouverts: Int,
    total: Int,
    modifier: Modifier = Modifier,
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer,
        ),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                "$nbDecouverts / $total remarquables découverts",
                style = MaterialTheme.typography.titleLarge,
            )
        }
    }
}

@Composable
private fun SectionHeader(label: String) {
    Text(
        label,
        style = MaterialTheme.typography.titleMedium,
        modifier = Modifier.padding(top = 8.dp),
    )
}

@Composable
private fun DiscoveredCard(
    arbre: Arbre,
    photoFile: File?,
    captureTs: Long?,
    onClick: () -> Unit,
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (photoFile != null) {
                PhotoThumbnail(
                    photoFile = photoFile,
                    modifier = Modifier
                        .size(72.dp)
                        .clip(RoundedCornerShape(8.dp)),
                )
            } else {
                PlaceholderThumbnail(modifier = Modifier.size(72.dp))
            }
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(arbre.nomAffichage, style = MaterialTheme.typography.titleMedium)
                if (arbre.nomCommun != null) {
                    Text(
                        "${arbre.genre} ${arbre.espece}",
                        style = MaterialTheme.typography.bodySmall.copy(fontStyle = FontStyle.Italic),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Image(
                        painter = painterResource(R.drawable.ic_remarquable_badge),
                        contentDescription = null,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        "Remarquable",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.arbresColors.remarquableTexte,
                    )
                }
                arbre.adresse?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall)
                }
                captureTs?.let {
                    Text(
                        "Capture : ${formatDate(it)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun PlaceholderThumbnail(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            "?",
            style = MaterialTheme.typography.headlineMedium,
            color = MaterialTheme.colorScheme.outline,
        )
    }
}

@Composable
private fun RemarquablesEmptyState() {
    EmptyState(
        title = "Aucun remarquable capturé.",
        body = "Pars à la chasse : l'étoile ★ en bas-gauche de la carte ouvre le radar qui t'indique la distance au plus proche.",
        illustration = {
            Image(
                painter = painterResource(R.drawable.illus_empty_remarquables),
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
            )
        },
    )
}

private val DATE_FORMAT: DateFormat = DateFormat.getDateInstance(DateFormat.SHORT)

private fun formatDate(epochMillis: Long): String =
    DATE_FORMAT.format(Date(epochMillis))
