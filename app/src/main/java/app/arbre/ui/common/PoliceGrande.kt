package app.arbre.ui.common

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.platform.LocalDensity

/** Le joueur a réglé une grande police dans Android : les mots n'entrent plus dans un tiers d'écran. */
@Composable
@ReadOnlyComposable
internal fun policeGrande(): Boolean = LocalDensity.current.fontScale >= 1.5f

/** Colonnes des grilles d'espèces, de badges et de variantes. */
@Composable
@ReadOnlyComposable
internal fun colonnesGrille(): Int = if (policeGrande()) 2 else 3

/** Coche d'un onglet. Retirée en grande police : elle ne tient pas à côté du libellé. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CocheOnglet(choisi: Boolean) {
    if (!policeGrande()) SegmentedButtonDefaults.Icon(choisi)
}
