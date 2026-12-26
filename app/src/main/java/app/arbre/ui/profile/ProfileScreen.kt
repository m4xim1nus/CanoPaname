package app.arbre.ui.profile

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.BarChart
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.HelpOutline
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Upload
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.arbre.backup.BackupState
import app.arbre.backup.BackupTask
import app.arbre.backup.defaultExportFilename
import app.arbre.backup.message
import app.arbre.data.Arbre
import app.arbre.data.ArbresDecouverts
import app.arbre.data.ArrKey
import app.arbre.data.BadgeCatalog
import app.arbre.data.BadgeDef
import app.arbre.data.BadgeState
import app.arbre.data.ProgressionMetric
import app.arbre.data.SeriesContext
import app.arbre.data.WeeklySeries
import app.arbre.data.computeSeries
import app.arbre.data.parseArrKey
import app.arbre.data.rememberArbreRepository
import app.arbre.data.rememberArrSpeciesIndex
import app.arbre.data.rememberBackupExporter
import app.arbre.data.rememberBackupImporter
import app.arbre.data.rememberBackupSession
import app.arbre.data.rememberBadges
import app.arbre.data.rememberCaptureRepository
import app.arbre.data.rememberDatasetStats
import app.arbre.data.rememberGenreInfoRepository
import app.arbre.data.rememberRemarquableInfoRepository
import app.arbre.data.rememberSpeciesIndex
import app.arbre.data.rememberSpeciesInfoRepository
import app.arbre.R
import app.arbre.ui.badges.BadgeIconCircle
import app.arbre.ui.common.EmptyState
import androidx.compose.foundation.Image
import androidx.compose.ui.res.painterResource
import app.arbre.ui.common.colonnesGrille
import app.arbre.ui.common.formatCount
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.Date

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProfileScreen(
    onBack: () -> Unit,
    onBadgesClick: () -> Unit = {},
    onHowToPlayClick: () -> Unit = {},
    onAboutClick: () -> Unit = {},
) {
    val captureRepo = rememberCaptureRepository()
    val arbreRepo = rememberArbreRepository()
    val speciesInfoRepo = rememberSpeciesInfoRepository()
    val remarquableInfoRepo = rememberRemarquableInfoRepository()
    val datasetStats = rememberDatasetStats()
    val genreInfoRepo = rememberGenreInfoRepository()
    val speciesIndex = rememberSpeciesIndex()
    val arrSpecies = rememberArrSpeciesIndex()
    val backupExporter = rememberBackupExporter()
    val backupImporter = rememberBackupImporter()
    val coScope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val backupSession = rememberBackupSession()
    val backupState by backupSession.state.collectAsState()

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip")
    ) { uri ->
        if (uri != null) backupSession.start(BackupTask.EXPORT) { backupExporter.export(uri).message() }
    }
    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) backupSession.start(BackupTask.IMPORT) { backupImporter.import(uri).message() }
    }
    // Acquitté APRÈS l'affichage : quitter l'écran pendant le message le
    // rejoue au retour.
    LaunchedEffect(backupState) {
        val finished = backupState as? BackupState.Finished ?: return@LaunchedEffect
        snackbar.showSnackbar(finished.message)
        backupSession.acknowledge(finished)
    }

    // `null` = pas encore lu : l'écran attend les captures et les badges, sinon
    // l'accueil des débutants clignote et la position se perd au retour. Les deux
    // comptes plus lents (arbres, arrondissements) ont leur barre à sa place d'emblée.
    val capturesLues by captureRepo.toutesLesCaptures().collectAsState(initial = null)
    val badgesLus = rememberBadges()
    val toutesCaptures = capturesLues.orEmpty()
    val allBadges = badgesLus.orEmpty()
    val firstCaptureTs = toutesCaptures.minOfOrNull { it.timestamp }
    val capturedSpecies = remember(toutesCaptures) {
        toutesCaptures.filter { !it.remarquable }.mapTo(HashSet()) { it.speciesIndex }
    }
    val capturedRemarquables = remember(toutesCaptures) {
        toutesCaptures.filter { it.remarquable }.mapTo(HashSet()) { it.arbreId }
    }

    // Cycle Catalogue : split en sks identifiés (compteur principal) vs sks
    // `unknownSpecies` (« + N espèces indéterminées » — compte parallèle, pas
    // un total). Sur asset legacy `unknownSks` est vide → tout retombe sur
    // `nbIdentifiees == capturedSpecies.size` (comportement historique).
    val nbIndeterminees = capturedSpecies.count { it in speciesIndex.unknownSks }
    val nbIdentifiees = capturedSpecies.size - nbIndeterminees
    val nbRemarquables = capturedRemarquables.size

    var comptesArbres by remember { mutableStateOf<ArbresDecouverts?>(null) }
    LaunchedEffect(capturedRemarquables) { // relu après un import de sauvegarde
        comptesArbres = ArbresDecouverts.load(arbreRepo, captureRepo, speciesIndex, speciesInfoRepo, remarquableInfoRepo)
    }
    val arbresDecouverts = comptesArbres?.compter(capturedSpecies, capturedRemarquables)

    // Genres « croisés » : un genre compte dès qu'une espèce capturée en relève
    // (y compris une capture `(G, sp.)`). Même compte que l'Arboretum — un
    // `Genista|Vitex|Ziziphus sp.` capturé fait monter le compteur.
    val genresRecenses = remember(speciesIndex, genreInfoRepo) {
        speciesIndex.allGenres().filter(genreInfoRepo::estRecense)
    }
    val genresDecouverts = remember(capturedSpecies, genresRecenses) {
        genresRecenses.count { g -> speciesIndex.genreHasAnyCapture(g, capturedSpecies) }
    }

    // Familles « Familier » : on lit l'état des badges plutôt que de recalculer.
    val genresComplets = allBadges.count {
        it.def.id.startsWith(BadgeCatalog.FAMILIER_GENRE_PREFIX) && it.unlocked
    }
    val totalGenresMajeurs = allBadges.count {
        it.def.id.startsWith(BadgeCatalog.FAMILIER_GENRE_PREFIX)
    }
    val arrComplets = allBadges.count {
        it.def.id.startsWith(BadgeCatalog.FAMILIER_ARR_PREFIX) && it.unlocked
    }
    // « Visités » : 22 arr (20 + 2 bois) — ≥ 1 capture quelconque suffit.
    // « Complétés » : exclut les arr sans remarquable (deux concrets) — leur
    // badge « Familier du Xe » n'existe pas, on les sort donc du dénominateur.
    val totalArrVisites = arrSpecies.keys.size
    // `allBadges` porte aussi les badges acquis dont la Ville a retiré le dernier
    // remarquable : sans eux, le total afficherait « complet » trop tôt.
    val totalArrComplets = maxOf(
        arrSpecies.keysWithRemarquables.size,
        allBadges.count { it.def.id.startsWith(BadgeCatalog.FAMILIER_ARR_PREFIX) },
    )

    // `arbresById` est partagé : (a) compteur « Arrondissements visités »,
    // (b) jointure capture→arbre pour les graphiques hebdo (Genres découverts,
    // Arrondissements visités) ouverts en touchant une barre.
    var arbresById by remember { mutableStateOf<Map<Long, Arbre>>(emptyMap()) }
    var arrVisites by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(capturesLues) {
        val toutesCaptures = capturesLues ?: return@LaunchedEffect
        val byId = arbreRepo.arbresParIds(toutesCaptures.map { it.arbreId }.toSet())
        arbresById = byId
        arrVisites = byId.values
            .map { parseArrKey(it.adresse) }
            .filter { it != ArrKey.Other }
            .distinct()
            .size
    }

    var openedMetric by remember { mutableStateOf<ProgressionMetric?>(null) }
    var openedSeries by remember { mutableStateOf<WeeklySeries?>(null) }

    val recentUnlocks = remember(allBadges) {
        allBadges.mapNotNull { state ->
            state.unlockedAt?.let { ts ->
                BadgeUnlock(def = state.def, displayLabel = state.def.label, unlockedAt = ts)
            }
        }.sortedByDescending { it.unlockedAt }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Profil") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Retour")
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        if (capturesLues == null || badgesLus == null) return@Scaffold
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (firstCaptureTs == null) {
                item {
                    EmptyState(
                        title = "Ton aventure commence ici",
                        body = "Approche-toi d'un arbre, capture-le pour révéler son espèce. Tes stats et tes badges s'écriront ici au fil des captures.",
                        illustration = {
                            Image(
                                painter = painterResource(R.drawable.illus_empty_profile),
                                contentDescription = null,
                                modifier = Modifier.fillMaxSize(),
                            )
                        },
                    )
                }
            } else {
                item { DaysSinceLine(firstCaptureTs) }
                item {
                    Text(
                        "Progression",
                        style = MaterialTheme.typography.titleLarge,
                    )
                }
                item {
                    ProgressionCard(
                        counts = ProgressionCounts(
                            arbres = ProgressionState(arbresDecouverts, datasetStats.totalArbres),
                            remarquables = ProgressionState(nbRemarquables, datasetStats.totalRemarquables),
                            especes = ProgressionState(nbIdentifiees, datasetStats.totalEspecesIdentifiees),
                            genresDecouverts = ProgressionState(genresDecouverts, genresRecenses.size),
                            genresComplets = ProgressionState(genresComplets, totalGenresMajeurs),
                            arrVisites = ProgressionState(arrVisites, totalArrVisites),
                            arrComplets = ProgressionState(arrComplets, totalArrComplets),
                        ),
                        onMetricClick = onMetricClick@{ metric ->
                            val enCalcul = when (metric) {
                                ProgressionMetric.ARBRES -> comptesArbres == null
                                ProgressionMetric.GENRES_DEC, ProgressionMetric.ARR_VIS -> arrVisites == null
                                else -> false
                            }
                            if (enCalcul) return@onMetricClick
                            // Précharge AVANT d'ouvrir le sheet — la 2e ouverture
                            // tronquerait la hauteur si le contenu était async
                            // (cf. memo `feedback_compose_sheet`).
                            openedMetric = metric
                            openedSeries = null
                            launchHistoryFetch(
                                metric = metric,
                                deps = HistoryFetchDeps(
                                    captures = toutesCaptures,
                                    arbresById = arbresById,
                                    speciesIndex = speciesIndex,
                                    badges = allBadges,
                                    firstCaptureTs = firstCaptureTs,
                                    comptesArbres = comptesArbres,
                                ),
                                scope = coScope,
                                onSeriesReady = { openedSeries = it },
                            )
                        },
                    )
                }
            }
            item {
                Text(
                    "Badges",
                    style = MaterialTheme.typography.titleLarge,
                )
            }
            if (recentUnlocks.isNotEmpty()) {
                item {
                    BadgesRecents(recentUnlocks)
                }
            }
            item {
                AllBadgesEntry(onClick = onBadgesClick)
            }
            item {
                Text(
                    "Infos",
                    style = MaterialTheme.typography.titleLarge,
                )
            }
            item {
                HowToPlayEntry(onClick = onHowToPlayClick)
            }
            item {
                AboutEntry(onClick = onAboutClick)
            }
            item {
                Text(
                    "Sauvegarde",
                    style = MaterialTheme.typography.titleLarge,
                )
            }
            item {
                BackupActionCard(
                    title = "Exporter mes captures",
                    icon = Icons.Outlined.Upload,
                    busy = backupState == BackupState.Running(BackupTask.EXPORT),
                    enabled = backupState !is BackupState.Running,
                    progressLabel = "Export en cours…",
                    onClick = { exportLauncher.launch(defaultExportFilename()) },
                )
            }
            item {
                BackupActionCard(
                    title = "Importer une sauvegarde",
                    icon = Icons.Outlined.Download,
                    busy = backupState == BackupState.Running(BackupTask.IMPORT),
                    enabled = backupState !is BackupState.Running,
                    progressLabel = "Import en cours…",
                    onClick = {
                        importLauncher.launch(arrayOf("application/zip", "application/octet-stream"))
                    },
                )
            }
        }
    }

    // Précharge respectée (memo `feedback_compose_sheet`) : le sheet n'est monté
    // qu'avec `openedSeries` déjà résolu — un appui déclenche la coroutine,
    // et le sheet apparaît à completion. Pour les 6 métriques triviales : < 50 ms,
    // ouverture quasi-instantanée. « Arbres déverrouillés » peut prendre 200-500 ms.
    HistoryOverlay(
        metric = openedMetric,
        series = openedSeries,
        onDismiss = {
            openedMetric = null
            openedSeries = null
        },
    )
}

@Composable
private fun HowToPlayEntry(onClick: () -> Unit) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
        ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Icon(Icons.Outlined.HelpOutline, contentDescription = null)
            Text(
                "Comment jouer",
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.weight(1f),
            )
            Icon(
                Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                contentDescription = null,
            )
        }
    }
}

@Composable
private fun AboutEntry(onClick: () -> Unit) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
        ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Icon(Icons.Outlined.Info, contentDescription = null)
            Text(
                "À propos",
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.weight(1f),
            )
            Icon(
                Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                contentDescription = null,
            )
        }
    }
}

@Composable
private fun BackupActionCard(
    title: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    busy: Boolean,
    enabled: Boolean,
    progressLabel: String,
    onClick: () -> Unit,
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .alpha(if (enabled) 1f else 0.4f)
            .clickable(enabled = enabled, onClick = onClick),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
        ),
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Icon(icon, contentDescription = null)
                Text(
                    title,
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f),
                )
            }
            if (busy) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Text(
                    progressLabel,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                )
            }
        }
    }
}

@Composable
private fun DaysSinceLine(firstCaptureTs: Long) {
    val days = daysSince(firstCaptureTs)
    val text = when (days) {
        0L -> "Première capture aujourd'hui"
        1L -> "1 jour depuis ta première capture"
        else -> "$days jours depuis ta première capture"
    }
    Text(
        text,
        style = MaterialTheme.typography.titleLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth(),
    )
}

/**
 * `numerator` nullable = calcul en cours (« … ») ; à `0`, pas de barre. `denominator` toujours connu (vient de `DatasetStats` /
 * `SpeciesIndex`).
 */
internal data class ProgressionState(val numerator: Int?, val denominator: Int)

internal data class ProgressionCounts(
    val arbres: ProgressionState,
    val remarquables: ProgressionState,
    val especes: ProgressionState,
    val genresDecouverts: ProgressionState,
    val genresComplets: ProgressionState,
    val arrVisites: ProgressionState,
    val arrComplets: ProgressionState,
)

@Composable
private fun ProgressionCard(
    counts: ProgressionCounts,
    onMetricClick: (ProgressionMetric) -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer,
        ),
    ) {
        Column(
            modifier = Modifier.padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            ProgressBar("Arbres déverrouillés", counts.arbres, ProgressionMetric.ARBRES, onMetricClick)
            ProgressBar("Remarquables capturés", counts.remarquables, ProgressionMetric.REMARQUABLES, onMetricClick)
            ProgressBar("Espèces capturées", counts.especes, ProgressionMetric.ESPECES, onMetricClick)
            ProgressBar("Genres découverts", counts.genresDecouverts, ProgressionMetric.GENRES_DEC, onMetricClick)
            ProgressBar("Genres complétés", counts.genresComplets, ProgressionMetric.GENRES_COMPL, onMetricClick)
            ProgressBar("Arrondissements visités", counts.arrVisites, ProgressionMetric.ARR_VIS, onMetricClick)
            ProgressBar("Arrondissements complétés", counts.arrComplets, ProgressionMetric.ARR_COMPL, onMetricClick)
        }
    }
}

/**
 * Barre de progression Material 3 : titre, `X / Y · Z %`, barre pleine largeur
 * épaisse, « … » pendant le calcul. **Masquée intégralement à zéro** — on n'expose pas les
 * compteurs tant que le joueur n'a rien marqué dessus. Appui → graphique
 * hebdo dans un sheet (cf. `ProgressionHistorySheet`).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProgressBar(
    label: String,
    state: ProgressionState,
    metric: ProgressionMetric,
    onClick: (ProgressionMetric) -> Unit,
) {
    val total = state.denominator
    if (state.numerator == 0 || total <= 0) return
    val value = state.numerator ?: 0
    val chiffres = if (state.numerator == null) {
        "… / ${formatCount(total)}"
    } else {
        val pct = (value.toLong() * 100 / total).toInt().coerceIn(0, 100)
        "${formatCount(value)} / ${formatCount(total)} · $pct %"
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClickLabel = "Voir l'historique") { onClick(metric) }
            .padding(vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // Chiffres à la ligne quand la police est grande.
        FlowRow(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(end = 8.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    chiffres,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Icon(
                    Icons.Outlined.BarChart,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
        LinearProgressIndicator(
            progress = { (value.toFloat() / total).coerceIn(0f, 1f) },
            modifier = Modifier
                .fillMaxWidth()
                .height(12.dp),
            trackColor = MaterialTheme.colorScheme.surface,
            strokeCap = StrokeCap.Round,
            gapSize = 0.dp,
            drawStopIndicator = {},
        )
    }
}

private data class BadgeUnlock(
    val def: BadgeDef,
    val displayLabel: String,
    val unlockedAt: Long,
)

/** Une seule rangée : les derniers gagnés, autant que de [colonnes]. */
@Composable
private fun BadgesRecents(unlocks: List<BadgeUnlock>, colonnes: Int = colonnesGrille()) {
    Row(
        modifier = Modifier.height(IntrinsicSize.Min),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        for (unlock in unlocks.take(colonnes)) BadgeCell(unlock, Modifier.weight(1f).fillMaxHeight())
        repeat(colonnes - unlocks.size) { Spacer(Modifier.weight(1f)) }
    }
}

@Composable
private fun BadgeCell(unlock: BadgeUnlock, modifier: Modifier = Modifier) {
    Card(
        modifier = modifier.semantics(mergeDescendants = true) {},
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.tertiaryContainer,
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            BadgeIconCircle(state = BadgeState(def = unlock.def, unlockedAt = unlock.unlockedAt))
            Text(
                unlock.displayLabel,
                style = MaterialTheme.typography.labelMedium,
                textAlign = TextAlign.Center,
            )
            Text(
                formatDate(unlock.unlockedAt),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun AllBadgesEntry(onClick: () -> Unit) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
        ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                "Voir tous les badges",
                style = MaterialTheme.typography.titleSmall,
            )
            Icon(
                Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                contentDescription = null,
            )
        }
    }
}

internal data class HistoryFetchDeps(
    val captures: List<app.arbre.data.Capture>,
    val arbresById: Map<Long, Arbre>,
    val speciesIndex: app.arbre.data.SpeciesIndex,
    val badges: List<BadgeState>,
    val firstCaptureTs: Long?,
    /** Seulement pour « Arbres déverrouillés ». */
    val comptesArbres: ArbresDecouverts?,
)

/**
 * Préchargement asynchrone de la série hebdo. Le callback `onSeriesReady`
 * est appelé une fois la série calculée — le sheet ne s'affiche qu'à ce
 * moment-là (cf. memo `feedback_compose_sheet`).
 */
private fun launchHistoryFetch(
    metric: ProgressionMetric,
    deps: HistoryFetchDeps,
    scope: kotlinx.coroutines.CoroutineScope,
    onSeriesReady: (app.arbre.data.WeeklySeries) -> Unit,
) {
    val firstTs = deps.firstCaptureTs ?: return
    val ctx = SeriesContext(
        captures = deps.captures,
        arbresById = deps.arbresById,
        speciesIndex = deps.speciesIndex,
        badges = deps.badges,
        nowMs = System.currentTimeMillis(),
        firstMs = firstTs,
    )
    scope.launch {
        val series = computeSeries(
            metric = metric,
            ctx = ctx,
            arbresDecouvertsAt = { sk, rem ->
                deps.comptesArbres?.compter(sk, rem) ?: 0
            },
        )
        onSeriesReady(series)
    }
}

@Composable
private fun HistoryOverlay(
    metric: ProgressionMetric?,
    series: WeeklySeries?,
    onDismiss: () -> Unit,
) {
    if (metric != null && series != null) {
        ProgressionHistorySheet(metric = metric, series = series, onDismiss = onDismiss)
    }
}

private fun daysSince(epochMillis: Long): Long {
    val zone = ZoneId.of("Europe/Paris")
    val captureDate = Instant.ofEpochMilli(epochMillis).atZone(zone).toLocalDate()
    val today = LocalDate.now(zone)
    return ChronoUnit.DAYS.between(captureDate, today).coerceAtLeast(0L)
}

private val DATE_FORMAT: DateFormat = DateFormat.getDateInstance(DateFormat.SHORT)

private fun formatDate(epochMillis: Long): String =
    DATE_FORMAT.format(Date(epochMillis))
