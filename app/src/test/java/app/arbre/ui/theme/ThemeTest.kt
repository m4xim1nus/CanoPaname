package app.arbre.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertEquals
import org.junit.Test

class ThemeTest {

    private fun contraste(a: Color, b: Color): Float {
        val (clair, fonce) = listOf(a.luminance(), b.luminance()).sortedDescending()
        return (clair + 0.05f) / (fonce + 0.05f)
    }

    /** Les fonds sur lesquels l'app écrit. */
    private fun fonds(s: ColorScheme) = mapOf(
        "surface" to s.surface,
        "surfaceVariant" to s.surfaceVariant,
        "containerLow" to s.surfaceContainerLow,
        "container" to s.surfaceContainer,
        "containerHigh" to s.surfaceContainerHigh,
        "containerHighest" to s.surfaceContainerHighest,
    )

    private fun tropFaibles(s: ColorScheme, c: ArbresColors): List<String> {
        val textes = mapOf(
            "onSurface" to s.onSurface,
            "onSurfaceVariant" to s.onSurfaceVariant,
            "primary" to s.primary,
            "error" to s.error,
            "ecorce" to c.ecorce,
            "orTexte" to c.orTexte,
            "remarquableTexte" to c.remarquableTexte,
        )
        val surFonds = fonds(s).flatMap { (fond, f) ->
            textes.map { (texte, t) -> "$texte sur $fond" to contraste(t, f) }
        }
        val couples = mapOf(
            "onPrimary" to contraste(s.onPrimary, s.primary),
            "onPrimaryContainer" to contraste(s.onPrimaryContainer, s.primaryContainer),
            "onSurfaceVariant sur primaryContainer" to contraste(s.onSurfaceVariant, s.primaryContainer),
            "onSecondaryContainer" to contraste(s.onSecondaryContainer, s.secondaryContainer),
            "onTertiary" to contraste(s.onTertiary, s.tertiary),
            "onTertiaryContainer" to contraste(s.onTertiaryContainer, s.tertiaryContainer),
            "onSurfaceVariant sur tertiaryContainer" to contraste(s.onSurfaceVariant, s.tertiaryContainer),
            "inverseOnSurface" to contraste(s.inverseOnSurface, s.inverseSurface),
            "inversePrimary" to contraste(s.inversePrimary, s.inverseSurface),
            "surBoutonCarte" to contraste(c.surBoutonCarte, c.boutonCarte),
            "blanc sur splash" to contraste(Color.White, c.feuilleSombre),
        )
        return (surFonds + couples.toList()).filter { it.second < 4.5f }.map { "${it.first} = ${it.second}" }
    }

    @Test
    fun `textes lisibles en clair`() =
        assertEquals(emptyList<String>(), tropFaibles(HerbierClair, LightArbresColors))

    @Test
    fun `textes lisibles en sombre`() =
        assertEquals(emptyList<String>(), tropFaibles(HerbierSombre, DarkArbresColors))

    /** Un rôle oublié garderait la valeur Material, donc du violet. */
    @Test
    fun `aucun role ne garde sa valeur Material`() {
        fun roles(s: ColorScheme) = with(s) {
            listOf(
                primary, primaryContainer, onPrimaryContainer, inversePrimary, secondary, secondaryContainer,
                onSecondaryContainer, tertiary, tertiaryContainer, onTertiaryContainer, background, onBackground,
                surface, onSurface, surfaceVariant, onSurfaceVariant, surfaceTint, inverseSurface,
                inverseOnSurface, outline, outlineVariant, surfaceBright, surfaceDim, surfaceContainerLowest,
                surfaceContainerLow, surfaceContainer, surfaceContainerHigh, surfaceContainerHighest,
            )
        }
        for ((notre, material) in listOf(HerbierClair to lightColorScheme(), HerbierSombre to darkColorScheme())) {
            val restes = roles(notre).zip(roles(material)).withIndex().filter { it.value.first == it.value.second }
            assertEquals(emptyList<Int>(), restes.map { it.index })
        }
    }
}
