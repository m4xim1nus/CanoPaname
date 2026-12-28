package app.arbre.ui.map

import android.graphics.PointF
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import app.arbre.data.Arbre
import app.arbre.ui.theme.MapColors
import kotlin.math.abs
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Point

// L'arbre dont la fiche est ouverte : un anneau le désigne (le tap prend le plus
// proche dans ±20 dp, on ne sait pas lequel sinon), et la carte glisse s'il est
// sous la fiche. Rien ne bouge à la fermeture : la caméra reste au joueur.

private const val REPERE_SOURCE_ID = "arbre-ouvert-source"
private const val REPERE_LAYER_ID = "arbre-ouvert"

private const val GLISSEMENT_MS = 300

/** Écart gardé entre le centre de l'arbre et le haut de la fiche : l'anneau et un peu de rue. */
private val MARGE_FICHE = 56.dp

/** Anneau **fixe** : animé, il redessinerait la carte sans fin (cf. `capIdleRendering`). */
internal fun Style.Builder.withRepere(): Style.Builder = apply {
    withSource(GeoJsonSource(REPERE_SOURCE_ID, EMPTY_GEOJSON))
    withLayer(
        CircleLayer(REPERE_LAYER_ID, REPERE_SOURCE_ID).withProperties(
            PropertyFactory.circleOpacity(0f),
            PropertyFactory.circleStrokeColor(MapColors.PIN_ORANGE),
            PropertyFactory.circleStrokeWidth(3.5f),
        ),
    )
}

/** [autourDIcone] : mode variantes, l'anneau entoure l'icône et suit sa taille. */
private fun montrerRepere(style: Style, arbre: Arbre, autourDIcone: Boolean) {
    val rayon = if (autourDIcone) {
        val bord = TAILLE_ICONE_DP / 2
        PropertyFactory.circleRadius(
            Expression.interpolate(
                Expression.linear(),
                Expression.zoom(),
                Expression.stop(15, bord * 0.667f + 2f),
                Expression.stop(18, bord + 2f),
            ),
        )
    } else {
        PropertyFactory.circleRadius(11f)
    }
    style.getLayer(REPERE_LAYER_ID)?.setProperties(rayon)
    style.getSourceAs<GeoJsonSource>(REPERE_SOURCE_ID)
        ?.setGeoJson(Point.fromLngLat(arbre.longitude, arbre.latitude))
}

/**
 * [tailleFiche] : `Zero` tant qu'elle n'est pas mesurée. [tailleCarte] change avec la
 * rotation ou l'écran partagé. [basDesBoutons] : bas de la recherche ou du bandeau, en pixels.
 */
@Composable
internal fun ArbreOuvertEffect(
    slot: MapSlot,
    arbre: Arbre?,
    tailleFiche: IntSize,
    tailleCarte: IntSize,
    basDesBoutons: Int,
    autourDIcone: Boolean,
) {
    val style = slot.style
    DisposableEffect(style, arbre?.id, autourDIcone) {
        if (style != null && arbre != null && style.isFullyLoaded) montrerRepere(style, arbre, autourDIcone)
        onDispose {
            // Style remplacé ou carte détruite entre-temps : y toucher lèverait une exception.
            if (style != null && arbre != null && style.isFullyLoaded) {
                style.getSourceAs<GeoJsonSource>(REPERE_SOURCE_ID)?.setGeoJson(EMPTY_GEOJSON)
            }
        }
    }
    val densite = LocalDensity.current
    // Rejoué si la fiche grandit (photos lues après l'ouverture) : l'arbre reste au-dessus.
    LaunchedEffect(slot.map, arbre?.id, tailleFiche, tailleCarte) {
        val map = slot.map ?: return@LaunchedEffect
        if (arbre == null || tailleFiche == IntSize.Zero || tailleCarte == IntSize.Zero) return@LaunchedEffect
        val fenetre = with(densite) {
            FenetreDeCarte(
                hauteurCarte = tailleCarte.height.toFloat(),
                haut = basDesBoutons.toFloat(),
                hautFiche = (tailleCarte.height - tailleFiche.height).toFloat(),
                marge = MARGE_FICHE.toPx(),
            )
        }
        val position = LatLng(arbre.latitude, arbre.longitude)
        val pixel = map.projection.toScreenLocation(position)
        // En paysage, la fiche ne prend pas toute la largeur.
        if (abs(pixel.x - tailleCarte.width / 2f) > tailleFiche.width / 2f + fenetre.marge) return@LaunchedEffect
        val dy = fenetre.glissement(pixel.y)
        if (dy != 0f) map.glisser(position, pixel, dy)
    }
}

/** Remonte de [dy] pixels le point [position], dessiné en [pixel]. Raisonne au sol : juste même carte inclinée. */
private fun MapLibreMap.glisser(position: LatLng, pixel: PointF, dy: Float) {
    // Pas `cameraPosition` : en cache, il est périmé si un premier glissement est en cours.
    val centre = projection.fromScreenLocation(PointF(width / 2, height / 2))
    val vise = projection.fromScreenLocation(PointF(pixel.x, pixel.y - dy))
    val cible = LatLng(
        centre.latitude + position.latitude - vise.latitude,
        centre.longitude + position.longitude - vise.longitude,
    )
    // `easeCamera` et pas `animateCamera`, qui vole en arc : il dézoome puis rezoome.
    easeCamera(CameraUpdateFactory.newLatLng(cible), GLISSEMENT_MS)
}

/** Ce que la fiche laisse voir de la carte, en pixels : de [haut] (sous les boutons) à [hautFiche]. */
internal class FenetreDeCarte(
    private val hauteurCarte: Float,
    private val haut: Float,
    private val hautFiche: Float,
    val marge: Float,
) {
    /**
     * De combien remonter la carte pour qu'un arbre à l'ordonnée [y] se voie. 0 s'il se
     * voit déjà, ou s'il est loin de l'écran : on ne va pas le chercher. Le strict
     * nécessaire, sauf si la bande est étroite : il se place alors en son milieu.
     */
    fun glissement(y: Float): Float {
        val limite = hautFiche - marge
        if (y <= limite || y > hauteurCarte + marge) return 0f
        return (y - maxOf(limite, (haut + hautFiche) / 2)).coerceAtLeast(0f)
    }
}
