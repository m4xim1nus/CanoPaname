package app.arbre.ui.theme

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color

// Source unique de vérité pour la palette. Les pins MapLibre sont en hex
// String (l'API MapLibre Java ne consomme pas les Color Compose).
internal val FeuilleClaire = Color(0xFF81C784)
internal val FeuilleSombre = Color(0xFF2E7D32)
internal val Ecorce = Color(0xFF6D4C41)
internal val EcorceClaire = Color(0xFFBCAAA4)
internal val Or = Color(0xFFC9A227)

/** Crème « papier » : texte des splashes, boutons posés sur la carte. */
internal val Creme = Color(0xFFF5F1E6)

// DOIT rester aligné avec `MapColors.PIN_ORANGE` pour que badge ↔ pin carte.
internal val RemarquableOrange = Color(0xFFFB8C00)

/** Pins MapLibre — l'API Java consomme du String hex, pas de [Color]. */
object MapColors {
    const val PIN_GREEN: String = "#2E7D32"
    const val PIN_ORANGE: String = "#FB8C00"
    const val PIN_GREY: String = "#9E9E9E"
    const val CLUSTER_MIXED: String = "#81C784"

    /** Pion creux d'une variante à prendre : une case vide, ni verte (acquis) ni grise (inconnu). */
    const val CREUX_FOND: String = "#F5F1E6"
    const val CREUX_TRAIT: String = "#6D4C41"
}

// Thème « Herbier » : fonds crème, cartes vert tendre et beige écorce ; en sombre,
// vert-brun. Tout le schéma Material est fixé ici : un rôle oublié retombe sur le
// violet de Material. Les couples texte/fond tiennent 4,5:1, vérifié par `ThemeTest`.

internal val HerbierClair = lightColorScheme(
    primary = Color(0xFF236B28),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFD2E6C8),
    onPrimaryContainer = Color(0xFF0C2B0F),
    inversePrimary = FeuilleClaire,
    secondary = Ecorce,
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFEBDAC7),
    onSecondaryContainer = Color(0xFF301D13),
    tertiary = Color(0xFF7A5A4E),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFF2E2B9),
    onTertiaryContainer = Color(0xFF2D2200),
    background = Color(0xFFFBF8EF),
    onBackground = Color(0xFF1F1C14),
    surface = Color(0xFFFBF8EF),
    onSurface = Color(0xFF1F1C14),
    surfaceVariant = Color(0xFFE5DFCD),
    onSurfaceVariant = Color(0xFF4F4A3C),
    surfaceTint = Color(0xFF236B28),
    inverseSurface = Color(0xFF343026),
    inverseOnSurface = Color(0xFFF6F1E4),
    error = Color(0xFFB3261E),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFF9DEDC),
    onErrorContainer = Color(0xFF410E0B),
    outline = Color(0xFF7B7564),
    outlineVariant = Color(0xFFCBC4B0),
    scrim = Color(0xFF000000),
    surfaceBright = Color(0xFFFBF8EF),
    surfaceDim = Color(0xFFDCD8CA),
    surfaceContainerLowest = Color(0xFFFFFDF8),
    surfaceContainerLow = Creme,
    surfaceContainer = Color(0xFFF0ECDF),
    surfaceContainerHigh = Color(0xFFECE7D8),
    surfaceContainerHighest = Color(0xFFEBE6D7),
)

internal val HerbierSombre = darkColorScheme(
    primary = FeuilleClaire,
    onPrimary = Color(0xFF06310C),
    primaryContainer = Color(0xFF2B4A2C),
    onPrimaryContainer = Color(0xFFD0EBCB),
    inversePrimary = Color(0xFF236B28),
    secondary = Color(0xFFD8C3B5),
    onSecondary = Color(0xFF3B2A20),
    secondaryContainer = Color(0xFF554334),
    onSecondaryContainer = Color(0xFFF5E0D1),
    tertiary = Color(0xFFD8BE73),
    onTertiary = Color(0xFF392E00),
    tertiaryContainer = Color(0xFF4A3F21),
    onTertiaryContainer = Color(0xFFF6E4B4),
    background = Color(0xFF14170F),
    onBackground = Color(0xFFE7E4D6),
    surface = Color(0xFF14170F),
    onSurface = Color(0xFFE7E4D6),
    surfaceVariant = Color(0xFF353A2C),
    onSurfaceVariant = Color(0xFFC9C7B5),
    surfaceTint = FeuilleClaire,
    inverseSurface = Color(0xFFE7E4D6),
    inverseOnSurface = Color(0xFF312F25),
    error = Color(0xFFF2B8B5),
    onError = Color(0xFF601410),
    errorContainer = Color(0xFF8C1D18),
    onErrorContainer = Color(0xFFF9DEDC),
    outline = Color(0xFF949482),
    outlineVariant = Color(0xFF4B4F40),
    scrim = Color(0xFF000000),
    surfaceBright = Color(0xFF3A3E33),
    surfaceDim = Color(0xFF14170F),
    surfaceContainerLowest = Color(0xFF0F120B),
    surfaceContainerLow = Color(0xFF1B1F16),
    surfaceContainer = Color(0xFF20241A),
    surfaceContainerHigh = Color(0xFF282C21),
    surfaceContainerHighest = Color(0xFF2C3125),
)
