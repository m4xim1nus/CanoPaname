package app.arbre.ui.map

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.outlined.MyLocation
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.arbre.R
import app.arbre.data.EtatVariantes
import app.arbre.data.GenreInfoRepository
import app.arbre.data.SpeciesEntry
import app.arbre.data.SpeciesIndex
import app.arbre.data.SpeciesInfoRepository
import app.arbre.data.moisCourant
import app.arbre.data.rememberSpeciesIndex
import app.arbre.data.rememberSpeciesInfoRepository
import app.arbre.ui.common.enToutesLettres
import app.arbre.ui.common.formatTreeCount
import app.arbre.ui.common.rememberFramePingPong
import app.arbre.ui.theme.arbresColors
import org.maplibre.android.style.expressions.Expression.get

/**
 * Entry « représentative » d'un filtre (`null` sans filtre). Singleton → l'entry
 * directement. Multi-sk (filtre genre) → l'entry `unknownSpecies` du genre (= le
 * sk `(G, sp.)` qui a déclenché la nav, présent dans le set par construction).
 * Fallback : 1re entry trouvée. Le bandeau l'utilise pour le titre
 * (`displayNomCommun`) et le sous-titre (binôme italique conditionnel).
 */
internal fun representativeEntry(sks: Set<Int>, speciesIndex: SpeciesIndex): SpeciesEntry? =
    sks.firstNotNullOfOrNull { sk -> speciesIndex.get(sk)?.takeIf { it.unknownSpecies } }
        ?: sks.firstNotNullOfOrNull { sk -> speciesIndex.get(sk) }

/**
 * Nom (singulier) affiché par le `FilterSplash` : pour un filtre genre / fiche
 * `(G, sp.)` on prend le nom vernaculaire du genre (« Prunier ») plutôt que le
 * nv de l'entry `(G, sp.)` (« Prunier (Prunus sp.) ») ; sinon le nv de l'espèce
 * (`displayNomCommun` : nv → nomCommun → binôme).
 */
internal fun splashLabel(entry: SpeciesEntry, genreInfoRepo: GenreInfoRepository): String =
    if (entry.unknownSpecies) {
        genreInfoRepo.get(entry.genre)?.nomFr ?: entry.displayNomCommun.substringBefore(" (")
    } else {
        entry.displayNomCommun
    }

/**
 * Bandeau de la carte filtrée. En mode genre (plusieurs sks), un sous-titre
 * donne du grain : combien d'espèces du genre sont capturées sur le total
 * identifié. [onBas] reçoit l'ordonnée de son bas, marge comprise.
 */
@Composable
internal fun BoxScope.FilteredMapBanner(
    entry: SpeciesEntry,
    filterSpecies: Set<Int>,
    onBack: () -> Unit,
    onBas: (Int) -> Unit,
) {
    val speciesIndex = rememberSpeciesIndex()
    val speciesInfoRepo = rememberSpeciesInfoRepository()
    // Count agrégé sur tous les sks du filtre (sommes simples, ordre de
    // grandeur cohérent — pas de doublons puisque chaque sk = 1 espèce
    // distincte). Nul si SpeciesInfo n'a pas encore résolu les stats.
    val count = filterSpecies.sumOf { speciesInfoRepo.get(it)?.stats?.count ?: 0 }.takeIf { it > 0 }
    val genreSubtitle = if (filterSpecies.size > 1) {
        val totalGenre = speciesIndex.genreCount(entry.genre)
        val capturedInSet = filterSpecies.count { sk -> speciesIndex.get(sk)?.unknownSpecies == false }
        if (totalGenre > 0) "$capturedInSet / $totalGenre espèces du genre" else null
    } else null
    FilterBanner(
        entry = entry,
        count = count,
        genreSubtitle = genreSubtitle,
        onBack = onBack,
        modifier = Modifier
            .align(Alignment.TopStart)
            .onSizeChanged { onBas(it.height) }
            .windowInsetsPadding(WindowInsets.statusBars)
            .padding(16.dp),
    )
}

/**
 * Top-start : bandeau du filtre rapide quand il est actif (le FAB
 * Recherche cède son slot — chercher pendant un filtre est
 * marginal, le ✕ rend la carte entière d'abord), sinon 🔍
 * Recherche universelle (discret). Le banner reste affiché sur le
 * filtre désiré OU appliqué : au défiltrage, c'est l'appliqué qui
 * le maintient (avec spinner) jusqu'au re-push du corpus complet.
 */
@Composable
internal fun BoxScope.SearchOrQuickFilter(
    host: MapHost,
    variantes: EtatVariantes?,
    onSearch: () -> Unit,
    onBas: (Int) -> Unit,
) {
    val speciesInfoRepo = rememberSpeciesInfoRepository()
    val desiredQuickFilter = host.quickFilter
    val appliedQuickFilter = host.appliedQuickFilter
    val bannerQuickFilter = desiredQuickFilter ?: appliedQuickFilter
    if (bannerQuickFilter != null) {
        val subtitle = remember(bannerQuickFilter, variantes) {
            quickFilterSubtitle(bannerQuickFilter, speciesInfoRepo, variantes)
        }
        QuickFilterBanner(
            label = bannerQuickFilter.label,
            subtitle = subtitle,
            // Filtrage ou défiltrage en cours : spinner à la place
            // du ✕ tant que la source ne contient pas le désiré.
            busy = desiredQuickFilter != appliedQuickFilter,
            onClear = { host.quickFilter = null },
            modifier = Modifier
                .align(Alignment.TopStart)
                .onSizeChanged { onBas(it.height) }
                .windowInsetsPadding(WindowInsets.statusBars)
                .padding(16.dp),
        )
    } else {
        UtilityFab(
            onClick = onSearch,
            modifier = Modifier
                .align(Alignment.TopStart)
                .onSizeChanged { onBas(it.height) }
                .windowInsetsPadding(WindowInsets.statusBars)
                .padding(16.dp),
        ) {
            Icon(Icons.Outlined.Search, contentDescription = "Recherche")
        }
    }
}

/** Combien d'arbres pour un filtre d'espèces ; quels états chercher pour les variantes. */
private fun quickFilterSubtitle(
    filter: QuickFilter,
    speciesInfoRepo: SpeciesInfoRepository,
    variantes: EtatVariantes?,
): String? = when (filter) {
    is FiltreEspeces -> filter.sks.sumOf { speciesInfoRepo.get(it)?.stats?.count ?: 0 }
        .takeIf { it > 0 }
        ?.let { "${formatTreeCount(it)} dans Paris" }
    is FiltreVariantes -> variantes?.run {
        if (filter.sk == null) aPrendre(moisCourant()) else aPrendre(moisCourant(), setOf(filter.sk))
    }?.variantes?.takeIf { it.isNotEmpty() }?.enToutesLettres()?.replaceFirstChar(Char::uppercase)
}

/**
 * Pile bottom-end (haut → bas) : Remarquables, Arboretum, Profil. Le
 * [bottomShift] la fait grimper au-dessus du HuntPanel.
 */
@Composable
internal fun BoxScope.NavigationFabs(actions: MapActions, bottomShift: Dp) {
    Column(
        modifier = Modifier
            .align(Alignment.BottomEnd)
            .windowInsetsPadding(WindowInsets.navigationBars)
            .padding(16.dp)
            .padding(bottom = bottomShift),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        BoutonCarte(onClick = actions.onRemarquablesClick) {
            // Tint Unspecified pour préserver la bichromie orange/crème
            // de l'asset — la couleur *est* le sens, alignée sur le pin.
            Icon(
                painter = painterResource(R.drawable.ic_remarquable_badge),
                contentDescription = "Remarquables",
                tint = Color.Unspecified,
            )
        }
        BoutonCarte(onClick = actions.onArboretumClick) {
            Icon(
                Icons.AutoMirrored.Outlined.MenuBook,
                contentDescription = "Arboretum",
                tint = MaterialTheme.arbresColors.feuilleSombre,
            )
        }
        BoutonCarte(onClick = actions.onProfileClick) {
            Icon(Icons.Outlined.Person, contentDescription = "Profil")
        }
    }
}

@Composable
internal fun BoxScope.HuntFab(onClick: () -> Unit) {
    BoutonCarte(
        onClick = onClick,
        modifier = Modifier
            .align(Alignment.BottomStart)
            .windowInsetsPadding(WindowInsets.navigationBars)
            .padding(16.dp),
    ) {
        Icon(
            Icons.Outlined.Star,
            contentDescription = "Chasse aux remarquables",
            tint = MaterialTheme.arbresColors.remarquableOrange,
        )
    }
}

@Composable
internal fun BoxScope.LocateFab(awaitingFix: Boolean, onClick: () -> Unit) {
    // Pulse 1.0 → 1.12 → 1.0 pendant `awaitingFix`, piloté `withFrameNanos`
    // (cf. `ui/common/FrameClock.kt`) — vivant même à échelle d'animation système 0,
    // là où `rememberInfiniteTransition` se fige. `Modifier.scale` affecte le draw,
    // pas le layout, donc la hitbox du FAB reste stable.
    // Horloge composée seulement pendant l'attente : elle produit des frames sans fin.
    val pulse = if (awaitingFix) rememberFramePingPong(periodMs = 1_600) else null
    UtilityFab(
        onClick = onClick,
        modifier = Modifier
            .align(Alignment.TopEnd)
            .windowInsetsPadding(WindowInsets.statusBars)
            .padding(16.dp)
            .graphicsLayer {
                val scale = 1f + (pulse?.value ?: 0f) * 0.12f
                scaleX = scale
                scaleY = scale
            },
    ) {
        Icon(Icons.Outlined.MyLocation, contentDescription = "Me localiser")
    }
}

/** Bouton de jeu : crème opaque, là où les utilitaires ([UtilityFab]) sont translucides. */
@Composable
internal fun BoutonCarte(onClick: () -> Unit, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    FloatingActionButton(
        onClick = onClick,
        modifier = modifier,
        containerColor = MaterialTheme.arbresColors.boutonCarte,
        contentColor = MaterialTheme.arbresColors.surBoutonCarte,
        content = content,
    )
}

// Palette verre dépoli des FAB utilitaires, figée hors du thème (cf. commentaire
// d'`UtilityFab`) : pas de `MaterialTheme` ici, c'est volontaire — ces tokens
// s'alignent sur la chromie claire de la carte, pas sur le scheme app.
private val FAB_GLASS_CONTAINER = Color.White.copy(alpha = 0.78f)
private val FAB_GLASS_CONTENT = Color(0xFF3C4043)

// FAB « utilitaire » discret (Recherche, Localiser) : même taille que les FAB
// gameplay (56 dp, touch target intact) mais palette **verre dépoli** figée
// hors du thème système. Raison : ces FAB survolent toujours la carte
// OpenFreeMap, qui n'a pas de variant dark — en thème dark, un
// `surfaceContainerHigh` se résoudrait en gris quasi-noir et tomberait
// comme un trou sur la chromie claire de la carte. On s'aligne donc sur le
// repère carte (toujours clair), pas sur le repère app. Le HuntPanel garde
// sa palette thème-aware : il est posé sur l'inset NavigationBar, un autre
// repère visuel.
//
// `elevation` strictement à 0 sur tous les états : sinon le `Surface` interne
// du FloatingActionButton applique un `surfaceColorAtElevation()` comme
// overlay par-dessus le container, et avec notre container translucide cet
// overlay clair devient visible — il dessine alors un mini-carré plus opaque
// au centre du FAB. Pas d'ombre nécessaire, le contraste icône/fond suffit
// à détacher le bouton de la carte.
@Composable
private fun UtilityFab(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    FloatingActionButton(
        onClick = onClick,
        modifier = modifier,
        containerColor = FAB_GLASS_CONTAINER,
        contentColor = FAB_GLASS_CONTENT,
        elevation = FloatingActionButtonDefaults.elevation(
            defaultElevation = 0.dp,
            pressedElevation = 0.dp,
            focusedElevation = 0.dp,
            hoveredElevation = 0.dp,
        ),
        content = { content() },
    )
}
