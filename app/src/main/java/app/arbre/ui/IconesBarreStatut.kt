package app.arbre.ui

import android.app.Activity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat

/**
 * Couleur des icônes de la barre d'état. La carte et le splash ne suivent pas le mode
 * sombre : la carte est toujours claire, le splash (tant que pas [cartePrete]) et le
 * [voile] de capture toujours verts. Le court splash de la carte filtrée garde les
 * icônes de la carte, lisibles aussi sur le vert.
 *
 * Reposée à chaque changement de configuration : `MainActivity` y rappelle
 * `enableEdgeToEdge`, qui les remet selon le mode sombre.
 */
@Composable
internal fun IconesBarreStatut(route: String?, cartePrete: Boolean, voile: Boolean) {
    val sombres = when {
        voile || route == null -> false
        route == Routes.MAP -> cartePrete
        route == Routes.MAP_FILTERED -> true
        else -> !isSystemInDarkTheme()
    }
    val window = (LocalView.current.context as? Activity)?.window ?: return
    DisposableEffect(window, sombres, LocalConfiguration.current) {
        WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightStatusBars = sombres
        onDispose {}
    }
}
