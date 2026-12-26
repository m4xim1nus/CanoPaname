package app.arbre.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/**
 * Tokens couleur custom hors M3 (or remarquable, écorce, feuille…). Exposés
 * via [LocalArbresColors], accessibles par [MaterialTheme.arbresColors].
 */
data class ArbresColors(
    val or: Color,
    val feuilleClaire: Color,
    val feuilleSombre: Color,
    val ecorce: Color,
    val remarquableOrange: Color,
    /** L'or et l'orange, lisibles en texte sur une carte. */
    val orTexte: Color,
    val remarquableTexte: Color,
    /**
     * Boutons posés sur la carte. Identiques en sombre : le fond de carte, lui, reste
     * toujours clair.
     */
    val boutonCarte: Color = Creme,
    val surBoutonCarte: Color = Ecorce,
)

internal val LightArbresColors = ArbresColors(
    or = Or,
    feuilleClaire = FeuilleClaire,
    feuilleSombre = FeuilleSombre,
    ecorce = Ecorce,
    remarquableOrange = RemarquableOrange,
    orTexte = Color(0xFF6E5600),
    remarquableTexte = Color(0xFF964A00),
)

internal val DarkArbresColors = ArbresColors(
    or = Or,
    feuilleClaire = FeuilleClaire,
    feuilleSombre = FeuilleSombre,
    ecorce = EcorceClaire,
    remarquableOrange = RemarquableOrange,
    orTexte = Color(0xFFE3C35A),
    remarquableTexte = Color(0xFFFFA437),
)

internal val LocalArbresColors = staticCompositionLocalOf {
    LightArbresColors
}

val MaterialTheme.arbresColors: ArbresColors
    @Composable
    @ReadOnlyComposable
    get() = LocalArbresColors.current
