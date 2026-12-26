package app.arbre.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider

@Composable
fun ArbresTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val motion = ArbresMotion()
    val colorScheme = if (darkTheme) HerbierSombre else HerbierClair
    val arbresColors = if (darkTheme) DarkArbresColors else LightArbresColors

    CompositionLocalProvider(
        LocalArbresColors provides arbresColors,
        LocalArbresMotion provides motion,
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = ArbresTypography,
            content = content,
        )
    }
}
