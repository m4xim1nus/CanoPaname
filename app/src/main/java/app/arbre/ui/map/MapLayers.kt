package app.arbre.ui.map

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import app.arbre.ui.theme.MapColors
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.expressions.Expression.eq
import org.maplibre.android.style.expressions.Expression.get
import org.maplibre.android.style.expressions.Expression.has
import org.maplibre.android.style.expressions.Expression.literal
import org.maplibre.android.style.expressions.Expression.match
import org.maplibre.android.style.expressions.Expression.not
import org.maplibre.android.style.expressions.Expression.switchCase
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.Layer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonOptions
import org.maplibre.android.style.sources.GeoJsonSource

internal const val PULSE_SOURCE_ID = "arbres-pulse-source"
internal const val PULSE_LAYER_ID = "arbres-pulse-layer"

private val PIN_GREEN: String = MapColors.PIN_GREEN
private val PIN_ORANGE: String = MapColors.PIN_ORANGE
private val PIN_GREY: String = MapColors.PIN_GREY
private val CLUSTER_MIXED: String = MapColors.CLUSTER_MIXED

/**
 * Une source d'arbres clusterisée et ses trois layers (pins, bulles, comptes).
 * Deux exemplaires sur la carte principale :
 *
 * - [CORPUS] : les 220 000 arbres, re-poussés seulement quand les captures
 *   changent.
 * - [FILTER] : le subset du filtre rapide. Filtrer remplit cette source et cache
 *   [CORPUS] ; défiltrer ne fait que le ré-afficher — rien à re-parser ni à
 *   regrouper. Ses layers sont SOUS celles du corpus : pendant la bascule, les
 *   deux sont visibles et le corpus masque le subset.
 *
 * La carte filtrée (`FilteredMap`) n'a que [CORPUS], rempli du seul subset.
 */
internal enum class PinLayers(prefix: String) {
    FILTER("filtre"),
    CORPUS("arbres"),
    ;

    val sourceId = "$prefix-source"
    val pointsId = "$prefix-points"
    val clustersId = "$prefix-clusters"
    val countId = "$prefix-cluster-count"

    /** Main thread : MapLibre refuse de construire une source ailleurs. */
    fun newSource(): GeoJsonSource = GeoJsonSource(
        sourceId,
        EMPTY_GEOJSON,
        GeoJsonOptions()
            .withCluster(true)
            .withClusterMaxZoom(14)
            .withClusterRadius(60)
            // Accumule la propriété `discovered` (0|1 par feature, posée par
            // `buildArbresGeoJson`) dans `discovered_count`. Couplé
            // au `point_count` natif Supercluster, ça donne 3 buckets de
            // couleur sur la layer cluster (cf. `circleColor` ci-dessous).
            // L'accumulation se fait au moment du clustering : pour qu'elle
            // reflète l'état actuel des captures, il faut re-pousser le
            // GeoJSON enrichi à chaque changement.
            .withClusterProperty(
                "discovered_count",
                Expression.sum(
                    Expression.accumulated(),
                    Expression.toNumber(Expression.get("discovered_count"))
                ),
                Expression.coalesce(Expression.get("discovered"), Expression.literal(0))
            )
            // Accumule le sous-ensemble « remarquables capturés » pour
            // déclencher le ring orange sur la layer cluster (cf. plus bas).
            // Sémantique : célébrer les remarquables découverts dans la zone,
            // pas signaler ce qui reste à trouver — distinct du FAB ★ qui lui
            // pointe vers les non découverts.
            .withClusterProperty(
                "discovered_remarquable_count",
                Expression.sum(
                    Expression.accumulated(),
                    Expression.toNumber(Expression.get("discovered_remarquable_count"))
                ),
                Expression.coalesce(Expression.get("discovered_remarquable"), Expression.literal(0))
            ),
    )

    /**
     * [withLabels] = `false` sur le style de repli, qui ne sert aucune police : un
     * texte sans glyphes bloque le rendu de TOUTE la source. La layer des comptes
     * est posée quand même (vide) — le puck GPS s'y ancre.
     */
    fun newLayers(withLabels: Boolean): List<Layer> {
        // Points individuels (pas dans un cluster). Couleur initiale = gris : la
        // vraie expression case/match est appliquée par `applyDiscoveryColor` dès
        // que le LaunchedEffect collecte les Flows captures (sub-frame).
        val points = CircleLayer(pointsId, sourceId).withProperties(
            PropertyFactory.circleRadius(5f),
            PropertyFactory.circleColor(PIN_GREY),
            PropertyFactory.circleStrokeColor("#FFFFFF"),
            PropertyFactory.circleStrokeWidth(1f),
        )
        points.setFilter(not(has("point_count")))

        // Bulles de clusters : 3 buckets selon `discovered_count` vs `point_count`.
        //   - 0 capturé          → gris (`PIN_GREY`)
        //   - mixte              → vert clair (`CLUSTER_MIXED` = vert du splash)
        //   - tous capturés      → vert foncé (`PIN_GREEN`, = pins identifiés)
        // Sémantique « progression dans la zone ». Default en DERNIER (cf. note
        // `buildDiscoveryExpression` plus bas — un default mal placé serait pris
        // pour un label et l'expression silencieusement ignorée).
        val clusters = CircleLayer(clustersId, sourceId).withProperties(
            PropertyFactory.circleColor(
                Expression.switchCase(
                    Expression.eq(
                        Expression.toNumber(Expression.get("discovered_count")),
                        Expression.literal(0)
                    ),
                    Expression.color(android.graphics.Color.parseColor(PIN_GREY)),
                    Expression.eq(
                        Expression.toNumber(Expression.get("discovered_count")),
                        Expression.toNumber(Expression.get("point_count"))
                    ),
                    Expression.color(android.graphics.Color.parseColor(PIN_GREEN)),
                    Expression.color(android.graphics.Color.parseColor(CLUSTER_MIXED))
                )
            ),
            // Ring orange ssi ≥1 remarquable a été capturé dans le cluster.
            // Empilé par-dessus le bucket gris/vert clair/vert foncé du cluster.
            // L'expression `switchCase` sur stroke n'est pas utilisée ailleurs dans
            // le projet — si MapLibre Native 11.11.0 venait à ne pas la supporter,
            // fallback double-layer (ring orange filtré dédié, sous la principale).
            PropertyFactory.circleStrokeColor(
                Expression.switchCase(
                    Expression.gt(
                        Expression.toNumber(Expression.get("discovered_remarquable_count")),
                        Expression.literal(0)
                    ),
                    Expression.color(android.graphics.Color.parseColor(PIN_ORANGE)),
                    Expression.color(android.graphics.Color.parseColor("#FFFFFF"))
                )
            ),
            PropertyFactory.circleStrokeWidth(
                Expression.switchCase(
                    Expression.gt(
                        Expression.toNumber(Expression.get("discovered_remarquable_count")),
                        Expression.literal(0)
                    ),
                    Expression.literal(3f),
                    Expression.literal(2f)
                )
            ),
            PropertyFactory.circleOpacity(0.85f),
            PropertyFactory.circleRadius(20f),
        )
        clusters.setFilter(has("point_count"))

        // Compte du cluster, en blanc, centré.
        // textFont DOIT pointer une fontstack que le style sert : OpenFreeMap
        // "liberty" sert "Noto Sans Regular". Une fontstack absente déclenche un
        // 404 sur /fonts/ qui invalide le rendu de toute la source côté natif.
        val count = SymbolLayer(countId, sourceId)
        if (withLabels) {
            count.setProperties(
                PropertyFactory.textField(Expression.toString(get("point_count"))),
                PropertyFactory.textFont(arrayOf("Noto Sans Regular")),
                PropertyFactory.textSize(12f),
                PropertyFactory.textColor("#FFFFFF"),
                PropertyFactory.textAllowOverlap(true),
                PropertyFactory.textIgnorePlacement(true),
            )
        }
        count.setFilter(has("point_count"))
        val visibility = if (this == CORPUS) Property.VISIBLE else Property.NONE
        return listOf(points, clusters, count)
            .onEach { it.setProperties(PropertyFactory.visibility(visibility)) }
    }

    fun setVisible(style: Style, visible: Boolean) {
        val value = if (visible) Property.VISIBLE else Property.NONE
        for (id in listOf(pointsId, clustersId, countId)) {
            style.getLayer(id)?.setProperties(PropertyFactory.visibility(value))
        }
    }

    /**
     * Pousse [json]. Rend la main tout de suite : MapLibre parse et regroupe en
     * arrière-plan (1-3 s sur le corpus). Seule la copie de la chaîne bloque le
     * main thread, en proportion de sa taille.
     */
    fun setGeoJson(style: Style, json: String) {
        style.getSourceAs<GeoJsonSource>(sourceId)?.setGeoJson(json)
    }

    /**
     * Pousse [json] puis attend que la source l'ait **réellement intégré**, signalé
     * par `onSourceChanged`. Le listener est posé AVANT le push (aucun event raté) ;
     * timeout de sécurité car une view en pause gèle les events du render thread.
     */
    suspend fun setGeoJsonAndAwait(mapView: MapView, style: Style, json: String, timeoutMs: Long = 6_000L) {
        withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine { cont ->
                val listener = object : MapView.OnSourceChangedListener {
                    override fun onSourceChangedListener(id: String) {
                        if (id == sourceId) {
                            mapView.removeOnSourceChangedListener(this)
                            if (cont.isActive) cont.resume(Unit)
                        }
                    }
                }
                mapView.addOnSourceChangedListener(listener)
                cont.invokeOnCancellation { mapView.removeOnSourceChangedListener(listener) }
                setGeoJson(style, json)
            }
        }
    }
}

/**
 * Pose les arbres (sources vides) avec le style lui-même : dès qu'un style est
 * chargé, ses layers d'arbres existent. Le puck GPS en dépend — ancré par
 * `layerAbove(CORPUS.countId)`, il fait planter MapLibre en natif si la layer
 * manque, y compris quand MapLibre le repose seul après un changement de style.
 */
internal fun Style.Builder.withPins(sets: List<PinLayers>, withLabels: Boolean): Style.Builder = apply {
    for (set in sets) {
        withSource(set.newSource())
        withLayers(*set.newLayers(withLabels).toTypedArray())
    }
}

/**
 * Zoom après un tap sur un cluster : +2, borné au maximum de la carte. Pas de
 * `getClusterExpansionZoom` (le zoom exact où le cluster éclate) : il peut
 * planter en natif, hors de portée d'un try/catch (maplibre-native #3519). Un
 * cluster très dense demande donc parfois un second tap.
 */
internal fun zoomAfterClusterTap(currentZoom: Double, maxZoom: Double): Double =
    (currentZoom + 2.0).coerceAtMost(maxZoom)

internal fun applyDiscoveryColor(
    style: Style,
    capturedSpecies: Set<Int>,
    capturedRemarquables: Set<Long>,
) {
    val color = PropertyFactory.circleColor(buildDiscoveryExpression(capturedSpecies, capturedRemarquables))
    for (set in PinLayers.entries) {
        (style.getLayer(set.pointsId) as? CircleLayer)?.setProperties(color)
    }
}

/**
 * `case(remarquable, match-id, match-sk)` :
 *   - pour un pin remarquable capturé, orange ssi son `id` est dans le set ;
 *   - pour un pin normal capturé, vert ssi son `sk` est dans le set ;
 *   - défaut = gris.
 *
 * L'ordre des args du `match` est `[input, label1, out1, …, default]` — default
 * en DERNIER (cf. spec MapLibre style). Ne pas inverser : un default placé en
 * 2e position serait pris pour un label string et l'expression silencieusement
 * ignorée (les pins resteraient à leur couleur initiale).
 *
 * Quand le set est vide, `match` ne tolère pas zéro stop : on retombe sur un
 * `literal(grey)` direct.
 */
private fun buildDiscoveryExpression(
    capturedSpecies: Set<Int>,
    capturedRemarquables: Set<Long>,
): Expression {
    val speciesExpr = if (capturedSpecies.isEmpty()) {
        literal(PIN_GREY)
    } else {
        val stops = mutableListOf<Expression>()
        for (sk in capturedSpecies) {
            stops += literal(sk)
            stops += literal(PIN_GREEN)
        }
        stops += literal(PIN_GREY)
        match(get("sk"), *stops.toTypedArray())
    }
    val remarquableExpr = if (capturedRemarquables.isEmpty()) {
        literal(PIN_GREY)
    } else {
        val stops = mutableListOf<Expression>()
        for (id in capturedRemarquables) {
            // Cast Int : tous les `idbase` parisiens tiennent dans 32 bits,
            // évite les quirks de boxing Long de l'API Java MapLibre.
            stops += literal(id.toInt())
            stops += literal(PIN_ORANGE)
        }
        stops += literal(PIN_GREY)
        match(get("id"), *stops.toTypedArray())
    }
    return switchCase(
        eq(get("remarquable"), literal(true)),
        remarquableExpr,
        speciesExpr,
    )
}

/**
 * Halo "pulse" autour d'un arbre cible, déclenché après un fly-to depuis la
 * fiche-remarquable ou la `PhotoLightbox`. On pose une source GeoJSON à 1
 * feature centrée sur l'arbre, puis
 * une `CircleLayer` au-dessus des pins (anneau visible par-dessus
 * le pin). L'animation `circleRadius` + `circleOpacity` est portée par un
 * `ValueAnimator` JVM standard, repeats configurable.
 *
 * Approche layer plutôt que Compose overlay : le halo suit naturellement la
 * caméra si l'utilisateur dezoome/pan pendant l'animation — pas de listener
 * `OnCameraMove` à câbler. Coût négligeable (1 feature, ~120 ticks JVM sur 2 s).
 */
internal fun addOrUpdatePulseSource(style: Style, lat: Double, lon: Double) {
    val featureJson = """{"type":"FeatureCollection","features":[""" +
        """{"type":"Feature","geometry":{"type":"Point","coordinates":[$lon,$lat]},"properties":{}}""" +
        """]}"""
    val existing = style.getSourceAs<GeoJsonSource>(PULSE_SOURCE_ID)
    if (existing != null) {
        existing.setGeoJson(featureJson)
    } else {
        style.addSource(GeoJsonSource(PULSE_SOURCE_ID, featureJson))
    }
    if (style.getLayer(PULSE_LAYER_ID) == null) {
        val layer = CircleLayer(PULSE_LAYER_ID, PULSE_SOURCE_ID).withProperties(
            PropertyFactory.circleColor("#FFFFFF"),
            PropertyFactory.circleRadius(6f),
            PropertyFactory.circleOpacity(0.0f),
            PropertyFactory.circleStrokeColor("#FFFFFF"),
            PropertyFactory.circleStrokeWidth(2f),
            PropertyFactory.circleStrokeOpacity(0.0f),
        )
        // Au-dessus de la layer pins pour que l'anneau soit visible par-dessus
        // le cercle plein du pin (et au-dessus des clusters s'il y en a).
        style.addLayerAbove(layer, PinLayers.CORPUS.pointsId)
    }
}

/**
 * Animate radius 6→32 et opacity 0.6→0 sur la layer pulse. `repeats = 1` →
 * 2 itérations totales (~2 s avec `durationMs = 1000`). Au terme, retire la
 * layer + source via `removePulseLayer` pour ne pas polluer le style.
 */
internal fun animatePulse(
    style: Style,
    durationMs: Long = 1000L,
    repeats: Int = 1,
    onEnd: () -> Unit = {},
): ValueAnimator {
    val animator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = durationMs
        repeatCount = repeats
        addUpdateListener { ev ->
            // Style remplacé pendant le halo : y toucher lèverait une exception.
            if (!style.isFullyLoaded) return@addUpdateListener
            val t = ev.animatedFraction
            val radius = 6f + 26f * t
            val opacity = 0.6f * (1f - t)
            val layer = style.getLayer(PULSE_LAYER_ID) as? CircleLayer ?: return@addUpdateListener
            layer.setProperties(
                PropertyFactory.circleRadius(radius),
                PropertyFactory.circleOpacity(opacity),
                PropertyFactory.circleStrokeOpacity(opacity),
            )
        }
        addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                removePulseLayer(style)
                onEnd()
            }
        })
    }
    animator.start()
    return animator
}

internal fun removePulseLayer(style: Style) {
    if (!style.isFullyLoaded) return
    style.getLayer(PULSE_LAYER_ID)?.let { style.removeLayer(it) }
    style.getSourceAs<GeoJsonSource>(PULSE_SOURCE_ID)?.let { style.removeSource(it) }
}
