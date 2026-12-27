package app.arbre.ui.species

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import app.arbre.R
import app.arbre.data.Arbre
import app.arbre.data.ArbreRepository
import app.arbre.data.Capture
import app.arbre.data.EtatVariantes
import app.arbre.data.GenreInfoRepository
import app.arbre.data.HeroPhotos
import app.arbre.data.SpeciesEntry
import app.arbre.data.SpeciesIndex
import app.arbre.data.SpeciesInfo
import app.arbre.data.Variante
import app.arbre.data.catalogueRank
import app.arbre.data.label
import app.arbre.data.moisCourant
import app.arbre.data.parseArrKey
import app.arbre.data.rememberArbreRepository
import app.arbre.data.rememberCaptureRepository
import app.arbre.data.rememberDatasetStats
import app.arbre.data.rememberGenreInfoRepository
import app.arbre.data.rememberSpeciesIndex
import app.arbre.data.rememberSpeciesInfoRepository
import app.arbre.data.rememberSpeciesPhotoRepository
import app.arbre.data.resolvedFile
import app.arbre.ui.common.DeleteCaptureDialog
import app.arbre.ui.common.PhotoGallery
import app.arbre.ui.common.PhotoLightbox
import app.arbre.ui.common.ReferencePhotoLightbox
import app.arbre.ui.common.ShowOnMapButton
import app.arbre.ui.common.WikipediaBlock
import app.arbre.ui.common.rememberVariantesLues
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberCoroutineScope

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SpeciesDetailScreen(
    speciesIndex: Int,
    actions: SpeciesActions,
) {
    val onBack = actions.onBack
    val onShowOnMap = actions.onShowOnMap
    val onShowArbreOnMap = actions.onShowArbreOnMap
    val onRemarquableClick = actions.onRemarquableClick
    val onUnlockLost = actions.onUnlockLost
    val onRedirectToGenre = actions.onRedirectToGenre
    val speciesIndexRepo = rememberSpeciesIndex()
    val arbreRepo = rememberArbreRepository()
    val captureRepo = rememberCaptureRepository()
    val speciesInfoRepo = rememberSpeciesInfoRepository()
    val genreInfoRepo = rememberGenreInfoRepository()
    val datasetStats = rememberDatasetStats()
    val photoRepo = rememberSpeciesPhotoRepository()

    val entry = speciesIndexRepo.get(speciesIndex)
    if (entry == null) {
        LaunchedEffect(speciesIndex) { onBack() }
        return
    }
    if (entry.unknownSpecies) {
        // Deep link historique vers une fiche `(G, sp.)` : redirige vers la
        // fiche genre. `popUpTo(SPECIES) inclusive` côté NavHost évite la
        // boucle visuelle au back depuis la fiche genre.
        LaunchedEffect(entry.index, entry.genre) { onRedirectToGenre(entry.genre) }
        return
    }
    val info = speciesInfoRepo.get(speciesIndex)

    var arbreSample by remember(entry) { mutableStateOf<Arbre?>(null) }
    LaunchedEffect(entry) {
        arbreSample = arbreRepo.unArbreParEspece(entry.genre, entry.espece)
    }

    val lu = rememberContenuLu(speciesIndex)
    val captures = lu?.captures.orEmpty()

    var lightboxIndex by remember(speciesIndex) { mutableStateOf<Int?>(null) }
    var pendingDeleteId by remember(speciesIndex) { mutableStateOf<Long?>(null) }
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val photoFiles = captures.map { it.resolvedFile(ctx) }

    // Photos de référence embarquées (S9/S10) : hero mosaïque + lightbox dédiée.
    // `null` → hero texte (espèce non illustrée).
    val refPhotos = remember(speciesIndex) { photoRepo.get(speciesIndex) }
    val refLicenseName = refPhotos?.let { photoRepo.licenseFor(it.license)?.name }
    val heroPhotos = refPhotos?.let { HeroPhotos(it, refLicenseName) }
    var refLightboxIndex by remember(speciesIndex) { mutableStateOf<Int?>(null) }
    val openRefSource: (String) -> Unit = { url ->
        runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
    }

    // `catalogueRank` retourne `null` pour les `unknownSpecies` — pas de `#`
    // dans l'eyebrow du hero (cohérent avec la section dédiée Arboretum sans
    // numéro). Alimente l'IdentityBlock (le rang ne vit plus en topbar).
    val rank = remember(speciesIndex, speciesIndexRepo, speciesInfoRepo) {
        catalogueRank(speciesIndex, speciesIndexRepo, speciesInfoRepo)
    }
    // Dénominateur Pokédex = totalEspecesIdentifiees certifié backend
    // (exclut `unknownSpecies` et zombies count=0). Source unique alignée
    // avec ArboretumScreen + ProfileScreen.
    val catalogueTotal = datasetStats.totalEspecesIdentifiees
    Scaffold(
        topBar = { SpeciesDetailTopBar(onBack = onBack) },
    ) { padding ->
        if (lu == null) return@Scaffold
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item {
                SpeciesHero(
                    entry = entry,
                    sample = arbreSample,
                    catalogueRank = rank,
                    catalogueTotal = catalogueTotal,
                    hero = heroPhotos,
                    onPhotoClick = { refLightboxIndex = it },
                    onOpenSource = openRefSource,
                )
            }

            if (photoFiles.isNotEmpty()) {
                item {
                    PhotoGallery(
                        photoFiles = photoFiles,
                        onPhotoClick = { idx -> lightboxIndex = idx },
                        onPhotoLongClick = { idx -> pendingDeleteId = captures.getOrNull(idx)?.id },
                    )
                }
            }

            lu.variantes?.let { variantes ->
                variantesItem(
                    speciesIndex = speciesIndex,
                    etat = variantes,
                    captures = captures,
                    onOpenPhoto = { lightboxIndex = it },
                    onChercher = { actions.onChercherVariantes(speciesIndex, entry.displayNomCommun) },
                )
            }

            info?.attributes?.let { attrs ->
                item { SpeciesIdGrid(attrs) }
                if (attrs.identDescriptions != null ||
                    attrs.floraison != null ||
                    attrs.fructification != null
                ) {
                    item {
                        ReconnaitreBlock(
                            attrs.identDescriptions,
                            attrs.floraison,
                            attrs.fructification,
                        )
                    }
                }
                if (attrs.atouts.isNotEmpty() || attrs.limites.isNotEmpty()) {
                    item { ForcesFaiblessesBlock(attrs.atouts, attrs.limites) }
                }
                attrs.services?.let { services ->
                    item { RoleEnVilleBlock(services) }
                }
            }

            info?.let { speciesInfo ->
                item {
                    AParisBlock(
                        speciesInfo.stats,
                        speciesInfo.attributes?.essenceParis,
                        speciesInfo.pdfUrl,
                    )
                }
            }

            item {
                EncyclopedieBlock(entry, info, genreInfoRepo)
            }

            if (lu.remarquables.isNotEmpty()) {
                item {
                    RemarquablesDeCetteEspece(
                        remarquables = lu.remarquables,
                        capturedIds = lu.remarquablesCaptures,
                        onClick = onRemarquableClick,
                    )
                }
            }

            item {
                // La logique de set polymorphe vit dans GenreDetailScreen ;
                // ici on filtre sur le sk de l'espèce identifiée seul.
                ShowOnMapButton(onClick = { onShowOnMap(setOf(entry.index)) })
            }
        }
        PhotoLightbox(
            photoFiles = photoFiles,
            captures = captures,
            selectedIndex = lightboxIndex,
            onDismiss = { lightboxIndex = null },
            onDeleteAt = { idx -> pendingDeleteId = captures.getOrNull(idx)?.id },
            onJumpToMapAt = { idx ->
                captures.getOrNull(idx)?.arbreId?.let(onShowArbreOnMap)
            },
        )
        ReferencePhotoLightbox(
            photos = refPhotos?.all ?: emptyList(),
            licenseName = refLicenseName,
            selectedIndex = refLightboxIndex,
            onDismiss = { refLightboxIndex = null },
            onOpenSource = openRefSource,
        )

        // Par id, pas par position : un import en cours peut décaler la liste.
        pendingDeleteId?.let { id ->
            val idx = captures.indexOfFirst { it.id == id }
            val capture = captures.getOrNull(idx)
            val file = photoFiles.getOrNull(idx)
            if (capture == null || file == null) {
                pendingDeleteId = null
                return@let
            }
            DeleteCaptureDialog(
                capture = capture,
                onConfirm = { relock ->
                    pendingDeleteId = null
                    lightboxIndex = null
                    scope.launch {
                        captureRepo.deleteCapture(capture, file)
                        if (relock.species) onUnlockLost()
                    }
                },
                onDismiss = { pendingDeleteId = null },
            )
        }
    }
}

private fun LazyListScope.variantesItem(
    speciesIndex: Int,
    etat: EtatVariantes,
    captures: List<Capture>,
    onOpenPhoto: (Int) -> Unit,
    onChercher: () -> Unit,
) {
    if (etat.obtenues(speciesIndex).isEmpty()) return
    item {
        val ctx = LocalContext.current
        // La photo la plus récente de chaque variante.
        fun photoDe(v: Variante): Int? = captures.indices
            .filter { v in captures[it].variantes }
            .maxByOrNull { captures[it].timestamp }
        VariantesBlock(
            speciesIndex = speciesIndex,
            etat = etat,
            photoDe = { v -> photoDe(v)?.let { captures[it].resolvedFile(ctx) } },
            onPhotoClick = { v -> photoDe(v)?.let(onOpenPhoto) },
            onChercher = onChercher.takeUnless { etat.aPrendre(moisCourant(), setOf(speciesIndex)).rien },
        )
    }
}

/**
 * Espèces sans page Wikipedia dédiée (~32 % des identifiées, surtout
 * hybrides/cultivars/sous-espèces) : repli sur le résumé du GENRE,
 * étiqueté explicitement pour ne pas faire passer le texte du genre
 * pour celui de l'espèce. Le lien « Lire sur Wikipedia » et
 * l'attribution du bloc pointent alors l'article du genre.
 */
@Composable
private fun EncyclopedieBlock(entry: SpeciesEntry, info: SpeciesInfo?, genreInfoRepo: GenreInfoRepository) {
    val genreFallback = remember(entry.genre, info?.summary) {
        if (info?.summary.isNullOrBlank()) {
            genreInfoRepo.get(entry.genre)?.takeIf { !it.summary.isNullOrBlank() }
        } else {
            null
        }
    }
    if (genreFallback != null) {
        WikipediaBlock(
            summary = genreFallback.summary,
            wikipediaTitle = genreFallback.wikipediaTitle,
            title = "À propos du genre ${genreFallback.nomFr ?: entry.genre}",
            collapsedLines = 5,
        )
    } else {
        WikipediaBlock(
            summary = info?.summary,
            wikipediaTitle = info?.wikipediaTitle,
            emptyMessage = "Pas d'info encyclopédique disponible pour cette espèce.",
            collapsedLines = 5,
        )
    }
}

private class ContenuLu(
    val captures: List<Capture>,
    /** Ceux de l'espèce, découverts ou non. */
    val remarquables: List<Arbre>,
    /** Décide ligne par ligne entre adresse dévoilée et « ??? + arrondissement ». */
    val remarquablesCaptures: Set<Long>,
    val variantes: EtatVariantes?,
)

/**
 * Tout ce que la fiche lit en base, d'un seul tenant : `null` tant qu'il en manque.
 * Des blocs insérés après coup décaleraient la page et perdraient la position au retour.
 */
@Composable
private fun rememberContenuLu(speciesIndex: Int): ContenuLu? {
    val arbreRepo = rememberArbreRepository()
    val captureRepo = rememberCaptureRepository()
    val speciesIndexRepo = rememberSpeciesIndex()
    val toutes by remember(captureRepo) { captureRepo.toutesLesCaptures() }.collectAsState(initial = null)
    var remarquables by remember(speciesIndex) { mutableStateOf<List<Arbre>?>(null) }
    LaunchedEffect(speciesIndex) {
        remarquables = loadRemarquablesPourEspece(arbreRepo, speciesIndexRepo, speciesIndex)
    }
    val variantes = rememberVariantesLues()
    return remember(speciesIndex, toutes, remarquables, variantes) {
        ContenuLu(
            captures = toutes?.filter { it.speciesIndex == speciesIndex } ?: return@remember null,
            remarquables = remarquables ?: return@remember null,
            remarquablesCaptures = toutes.orEmpty().filter { it.remarquable }.mapTo(HashSet()) { it.arbreId },
            variantes = (variantes ?: return@remember null).etat,
        )
    }
}

private suspend fun loadRemarquablesPourEspece(
    arbreRepo: ArbreRepository,
    speciesIndexRepo: SpeciesIndex,
    sk: Int,
): List<Arbre> {
    val all = arbreRepo.arbresRemarquables()
    return all.filter { speciesIndexRepo.indexOf(it) == sk }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SpeciesDetailTopBar(onBack: () -> Unit) {
    // Topbar minimaliste : plus de titre ni de rang (déplacés dans le hero
    // IdentityBlock). On ne garde que le bouton retour.
    TopAppBar(
        title = {},
        navigationIcon = {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Retour")
            }
        },
    )
}

@Composable
private fun RemarquablesDeCetteEspece(
    remarquables: List<Arbre>,
    capturedIds: Set<Long>,
    onClick: (Long) -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                "Arbres remarquables de cette espèce (${remarquables.size})",
                style = MaterialTheme.typography.titleMedium,
            )
            remarquables.forEach { arbre ->
                if (arbre.id in capturedIds) {
                    DiscoveredRemarquableRow(arbre = arbre, onClick = onClick)
                } else {
                    LockedRemarquableRow(arbre = arbre)
                }
            }
        }
    }
}

@Composable
private fun DiscoveredRemarquableRow(arbre: Arbre, onClick: (Long) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onClick(arbre.id) }
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(
            painter = painterResource(R.drawable.ic_remarquable_badge),
            contentDescription = null,
            tint = Color.Unspecified,
            modifier = Modifier.size(20.dp),
        )
        Text(
            arbre.adresse ?: "Adresse inconnue",
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
        )
        Icon(
            Icons.AutoMirrored.Outlined.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun LockedRemarquableRow(arbre: Arbre) {
    val lieu = parseArrKey(arbre.adresse).label()
    Row(
        modifier = Modifier
            .clearAndSetSemantics { contentDescription = "À découvrir, $lieu" }
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(
            painter = painterResource(R.drawable.ic_remarquable_badge),
            contentDescription = null,
            tint = Color.Unspecified,
            modifier = Modifier.size(20.dp),
        )
        Text(
            "??? · $lieu",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
    }
}
