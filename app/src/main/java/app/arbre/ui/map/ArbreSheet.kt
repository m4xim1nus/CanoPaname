package app.arbre.ui.map

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.arbre.data.Arbre
import app.arbre.data.Capture
import app.arbre.data.EtatVariantes
import app.arbre.data.GenreInfoRepository
import app.arbre.data.SpeciesEntry
import app.arbre.data.SpeciesIndex
import app.arbre.data.moisCourant
import app.arbre.data.rememberCaptureRepository
import app.arbre.data.rememberGenreInfoRepository
import app.arbre.data.rememberRemarquableInfoRepository
import app.arbre.data.rememberSpeciesIndex
import app.arbre.data.rememberSpeciesInfoRepository
import app.arbre.data.resolvedFile
import app.arbre.ui.common.DeleteCaptureDialog
import app.arbre.ui.common.PhotoLightbox
import app.arbre.ui.detail.ArbreDetailActions
import app.arbre.ui.detail.ArbreDetailContent
import app.arbre.ui.detail.ArbreDetailState
import app.arbre.util.LocationProvider
import java.io.File
import org.maplibre.android.style.expressions.Expression.get

/** Fiche de l'arbre tapé sur la carte, avec sa galerie et la suppression de captures. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ArbreSheet(
    arbre: Arbre,
    captured: Captured,
    hasPreciseLocation: Boolean,
    variantes: EtatVariantes?,
    hauteurMax: Dp,
    actions: ArbreSheetActions,
    onDismiss: () -> Unit,
) {
    val ctx = LocalContext.current
    val captureRepo = rememberCaptureRepository()
    val speciesIndex = rememberSpeciesIndex()
    val speciesInfoRepo = rememberSpeciesInfoRepository()
    val genreInfoRepo = rememberGenreInfoRepository()
    val remarquableInfoRepo = rememberRemarquableInfoRepository()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val haptic = LocalHapticFeedback.current
    // Tic LongPress au mount du sheet : la transition pin → fiche
    // mérite un retour kinesthésique. Keyé sur `arbre.id` pour
    // refire à chaque nouveau pin sélectionné sans recompositions
    // parasites (la lambda n'est appelée qu'à la transition d'id).
    LaunchedEffect(arbre.id) {
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
    }
    val sk = speciesIndex.indexOf(arbre)
    // Aligné avec la coloration des pins qui utilise
    // `effectivelyCapturedSpecies` (auto-débloquage genre-based).
    // Sinon, un pin (G, sp.) débloqué indirectement (capture d'une
    // identifiée du genre) serait vert sur la carte mais le sheet
    // afficherait UnknownContent — incohérent.
    val isDiscovered = if (arbre.remarquable) {
        arbre.id in captured.remarquables
    } else {
        sk != null && speciesIndex.isDiscovered(sk, captured.species)
    }
    val capturesArbre by captureRepo.capturesPourArbre(arbre.id)
        .collectAsState(initial = emptyList())
    val photoFiles = remember(capturesArbre) { capturesArbre.map { it.resolvedFile(ctx) } }
    var lightboxIndex by remember(arbre.id) { mutableStateOf<Int?>(null) }
    var pendingDeleteId by remember(arbre.id) { mutableStateOf<Long?>(null) }
    // `captureAvailability` lit le flow `currentLocation` filtré sur
    // âge (non-bloquant) ; recompute live à chaque émission pour que
    // « Active le GPS » bascule vers « Capturer » dès le 1er fix.
    val currentLocation by LocationProvider.currentLocation.collectAsState()
    val availability = remember(arbre.id, currentLocation, hasPreciseLocation) {
        captureAvailability(arbre, hasPreciseLocation)
    }
    val info = sk?.let { speciesInfoRepo.get(it) }
    val remarquableInfo = if (arbre.remarquable) remarquableInfoRepo.get(arbre.id) else null
    val filterable = actions.onQuickFilter != null && !arbre.remarquable && isDiscovered
    val filterEntry = if (filterable) sk?.let { speciesIndex.get(it) } else null
    val quickFilters = quickFiltersFor(filterEntry, speciesIndex, genreInfoRepo, captured.species)
    fun applying(filter: QuickFilter?): (() -> Unit)? = filter?.let {
        {
            onDismiss()
            actions.onQuickFilter?.invoke(it)
        }
    }
    ModalBottomSheet(onDismiss, Modifier.onSizeChanged(actions.onTaille), sheetState) {
        // Cycle Catalogue : préfère le `nv` de l'entrée species-index
        // (« Chêne pédonculé ») au binôme nu (« Quercus robur »). Sur
        // asset legacy, fallback transparent vers `arbre.nomAffichage`.
        val displayName = sk?.let { speciesIndex.get(it)?.displayNomCommun }
            ?: arbre.nomAffichage
        ArbreDetailContent(
            modifier = Modifier.heightIn(max = hauteurMax - POIGNEE).verticalScroll(rememberScrollState()),
            state = ArbreDetailState(
                arbre = arbre,
                isDiscovered = isDiscovered,
                displayName = displayName,
                photoFiles = photoFiles,
                medianHeightM = info?.stats?.medianHeightM,
                medianCircCm = info?.stats?.medianCircCm,
                remarquableInfo = remarquableInfo,
                captureAvailability = availability,
                variantesAPrendre = sk?.let { variantes?.aPrendreSur(arbre, it, moisCourant()) }.orEmpty(),
            ),
            actions = ArbreDetailActions(
                onPhotoClick = { idx -> lightboxIndex = idx },
                onPhotoLongClick = { idx -> pendingDeleteId = capturesArbre.getOrNull(idx)?.id },
                onCapturer = {
                    if (hasPreciseLocation) {
                        actions.onCapturer(arbre)
                    } else {
                        actions.onRequestLocation()
                    }
                },
                onSpeciesClick = if (sk != null && speciesIndex.isDiscovered(sk, captured.species)) {
                    {
                        onDismiss()
                        actions.onSpeciesClick(sk)
                    }
                } else null,
                onRemarquableClick = if (arbre.remarquable &&
                    arbre.id in captured.remarquables
                ) {
                    {
                        onDismiss()
                        actions.onRemarquableDetail(arbre.id)
                    }
                } else null,
                onFilterSpecies = applying(quickFilters.species),
                onFilterGenre = applying(quickFilters.genre),
            ),
        )
    }

    PhotoLightbox(
        photoFiles = photoFiles,
        captures = capturesArbre,
        selectedIndex = lightboxIndex,
        onDismiss = { lightboxIndex = null },
        onDeleteAt = { idx -> pendingDeleteId = capturesArbre.getOrNull(idx)?.id },
        // Pas d'onJumpToMapAt : on est déjà sur la carte sur ce pin.
    )

    PendingDeletionDialog(
        id = pendingDeleteId,
        captures = capturesArbre,
        photoFiles = photoFiles,
        onConfirm = { capture, file ->
            pendingDeleteId = null
            lightboxIndex = null
            actions.onDeleteCapture(capture, file)
            // Pas d'onUnlockLost : on est déjà sur la carte ; la fiche se
            // recompose toute seule en UnknownContent via les Flows réactifs.
        },
        onDismiss = { pendingDeleteId = null },
    )
}

/**
 * Même très longue, la fiche laisse voir une bande de carte, avec l'arbre dedans (cf.
 * [ArbreOuvertEffect]). À poser sur le contenu et jamais sur la fiche elle-même :
 * `ModalBottomSheet` prendrait cette borne pour la hauteur de l'écran, et flotterait.
 *
 * [hauteurCarte] plutôt que `screenHeightDp`, qui exclut les barres système avant
 * Android 15 et les compte ensuite. 0 : carte pas encore mesurée.
 */
@Composable
internal fun hauteurMaxFiche(hauteurCarte: Dp, basDesBoutons: Dp): Dp {
    val ecran = if (hauteurCarte > 0.dp) hauteurCarte else LocalConfiguration.current.screenHeightDp.dp
    val barres = WindowInsets.systemBars.asPaddingValues()
    return ecran - barres.calculateTopPadding() - barres.calculateBottomPadding() -
        minOf(maxOf(BANDE_DE_CARTE, basDesBoutons + PLACE_DE_L_ARBRE), ecran * PART_DE_CARTE_MAX)
}

/** Hauteur de la poignée Material, au-dessus du contenu. */
private val POIGNEE = 48.dp

/** Sous la barre d'état. Plus si un bandeau de filtre descend bas, moins sur un écran couché. */
private val BANDE_DE_CARTE = 180.dp
private val PLACE_DE_L_ARBRE = 40.dp
private const val PART_DE_CARTE_MAX = 0.3f

/** Par id, pas par position : un import en cours peut décaler la liste. */
@Composable
private fun PendingDeletionDialog(
    id: Long?,
    captures: List<Capture>,
    photoFiles: List<File>,
    onConfirm: (Capture, File) -> Unit,
    onDismiss: () -> Unit,
) {
    if (id == null) return
    val idx = captures.indexOfFirst { it.id == id }
    val capture = captures.getOrNull(idx)
    val file = photoFiles.getOrNull(idx)
    if (capture == null || file == null) {
        LaunchedEffect(id) { onDismiss() }
        return
    }
    DeleteCaptureDialog(capture = capture, onConfirm = { onConfirm(capture, file) }, onDismiss = onDismiss)
}

private class QuickFilters(val species: QuickFilter? = null, val genre: QuickFilter? = null)

/**
 * Filtres rapides d'un pin non remarquable découvert, sur la carte normale
 * seulement. Le label est figé ici (nv espèce / nom du genre) pour le
 * QuickFilterBanner. La caméra ne bouge ni au filtrage ni au défiltrage — le
 * cadrage de l'utilisateur est sacré, le subset se découvre en dézoomant
 * soi-même.
 */
private fun quickFiltersFor(
    entry: SpeciesEntry?,
    speciesIndex: SpeciesIndex,
    genreInfoRepo: GenreInfoRepository,
    capturedSpecies: Set<Int>,
): QuickFilters {
    if (entry == null) return QuickFilters()
    // Pas de filtre genre quand son set se réduirait au même singleton que
    // l'espèce (bouton redondant), ni quand il est vide (carte vide).
    val genreSks = speciesIndex.genreFilterSet(entry.genre, capturedSpecies)
        .takeIf { it.isNotEmpty() && it != setOf(entry.index) }
    return QuickFilters(
        species = FiltreEspeces(setOf(entry.index), entry.displayNomCommun),
        genre = genreSks?.let { FiltreEspeces(it, genreInfoRepo.get(entry.genre)?.nomFr ?: entry.genre) },
    )
}
