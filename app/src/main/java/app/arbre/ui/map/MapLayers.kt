package app.arbre.ui.map

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import app.arbre.data.Variante
import app.arbre.ui.common.icone
import app.arbre.ui.theme.MapColors
import kotlin.coroutines.resume
import kotlin.math.roundToInt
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
private const val CREUX_FOND = MapColors.CREUX_FOND
private const val CREUX_TRAIT = MapColors.CREUX_TRAIT

/** Propriété écrite par `buildArbresGeoJson` : `Variante.bit` à montrer. */
internal const val VARIANTE = "v"
private const val VARIANTES_COUNT = "v_count"
private const val IMAGE_VARIANTE = "variante-"

/** Côté de l'icône au zoom 18 et plus. */
internal const val TAILLE_ICONE_DP = 33f

/** Ordre de placement des icônes quand elles se gênent. */
private val VARIANTES_PAR_RARETE = listOf(Variante.GEANT, Variante.BEBE) + Variante.SAISONS

private fun couleur(hex: String): Expression = Expression.color(Color.parseColor(hex))

/**
 * Une source d'arbres clusterisée et ses trois layers (pins, bulles, comptes).
 * Deux exemplaires sur la carte principale :
 *
 * - [CORPUS] : les 220 000 arbres, re-poussés seulement quand les captures
 *   changent.
 * - [FILTER] : le subset du filtre rapide. Filtrer remplit cette source et cache
 *   [CORPUS] ; défiltrer ne fait que le ré-afficher — rien à re-parser ni à
 *   regrouper. Ses layers sont SOUS celles du corpus : pendant la bascule, les
 *   deux sont visibles et le corpus masque le subset. En mode variantes (propriété
 *   `v`), pins et bulles y sont creux, avec l'icône de la variante là où elle tient.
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

    /** Icônes du mode variantes : [FILTER] seulement. */
    val variantesId = "$prefix-variantes"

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
            )
            .apply {
                if (this@PinLayers == FILTER) {
                    withClusterProperty(
                        VARIANTES_COUNT,
                        Expression.sum(Expression.accumulated(), Expression.toNumber(Expression.get(VARIANTES_COUNT))),
                        switchCase(has(VARIANTE), literal(1), literal(0)),
                    )
                }
            },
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
            PropertyFactory.circleStrokeColor(siVariante(couleur(CREUX_TRAIT), couleur("#FFFFFF"))),
            PropertyFactory.circleStrokeWidth(siVariante(literal(1.5f), literal(1f))),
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
                siGroupeDeVariantes(
                    couleur(CREUX_FOND),
                    Expression.switchCase(
                        Expression.eq(
                            Expression.toNumber(Expression.get("discovered_count")),
                            Expression.literal(0)
                        ),
                        couleur(PIN_GREY),
                        Expression.eq(
                            Expression.toNumber(Expression.get("discovered_count")),
                            Expression.toNumber(Expression.get("point_count"))
                        ),
                        couleur(PIN_GREEN),
                        couleur(CLUSTER_MIXED)
                    ),
                )
            ),
            // Ring orange ssi ≥1 remarquable a été capturé dans le cluster.
            // Empilé par-dessus le bucket gris/vert clair/vert foncé du cluster.
            // L'expression `switchCase` sur stroke n'est pas utilisée ailleurs dans
            // le projet — si MapLibre Native 11.11.0 venait à ne pas la supporter,
            // fallback double-layer (ring orange filtré dédié, sous la principale).
            PropertyFactory.circleStrokeColor(
                siGroupeDeVariantes(
                    couleur(CREUX_TRAIT),
                    Expression.switchCase(
                        Expression.gt(
                            Expression.toNumber(Expression.get("discovered_remarquable_count")),
                            Expression.literal(0)
                        ),
                        couleur(PIN_ORANGE),
                        couleur("#FFFFFF")
                    ),
                )
            ),
            PropertyFactory.circleStrokeWidth(
                siGroupeDeVariantes(
                    literal(2f),
                    Expression.switchCase(
                        Expression.gt(
                            Expression.toNumber(Expression.get("discovered_remarquable_count")),
                            Expression.literal(0)
                        ),
                        Expression.literal(3f),
                        Expression.literal(2f)
                    ),
                )
            ),
            PropertyFactory.circleOpacity(siGroupeDeVariantes(literal(0.95f), literal(0.85f))),
            PropertyFactory.circleRadius(20f),
        )
        clusters.setFilter(has("point_count"))

        // Compte du cluster, centré.
        // textFont DOIT pointer une fontstack que le style sert : OpenFreeMap
        // "liberty" sert "Noto Sans Regular". Une fontstack absente déclenche un
        // 404 sur /fonts/ qui invalide le rendu de toute la source côté natif.
        val count = SymbolLayer(countId, sourceId)
        if (withLabels) {
            count.setProperties(
                PropertyFactory.textField(Expression.toString(get("point_count"))),
                PropertyFactory.textFont(arrayOf("Noto Sans Regular")),
                PropertyFactory.textSize(12f),
                PropertyFactory.textColor(siGroupeDeVariantes(couleur(CREUX_TRAIT), couleur("#FFFFFF"))),
                PropertyFactory.textAllowOverlap(true),
                PropertyFactory.textIgnorePlacement(true),
            )
        }
        count.setFilter(has("point_count"))
        val visibility = if (this == CORPUS) Property.VISIBLE else Property.NONE
        return listOfNotNull(points, variantes(), clusters, count)
            .onEach { it.setProperties(PropertyFactory.visibility(visibility)) }
    }

    /**
     * Chaque icône évite les autres : dans un alignement serré, seules celles qui
     * tiennent s'affichent, les plus rares d'abord. Le pion creux reste dessous.
     */
    private fun variantes(): Layer? {
        if (this != FILTER) return null
        val rangs = VARIANTES_PAR_RARETE.withIndex().flatMap { (rang, v) -> listOf(literal(v.bit), literal(rang)) }
        return SymbolLayer(variantesId, sourceId).withProperties(
            PropertyFactory.iconImage(Expression.concat(literal(IMAGE_VARIANTE), Expression.toString(get(VARIANTE)))),
            // Pleine taille au zoom 18, où l'on marche vers l'arbre ; aux deux tiers de loin.
            PropertyFactory.iconSize(
                Expression.interpolate(
                    Expression.linear(),
                    Expression.zoom(),
                    Expression.stop(15, 0.667f),
                    Expression.stop(18, 1f),
                ),
            ),
            PropertyFactory.iconPadding(0f),
            PropertyFactory.symbolSortKey(match(get(VARIANTE), *rangs.toTypedArray(), literal(rangs.size))),
        ).apply { setFilter(has(VARIANTE)) }
    }

    /** Sur [FILTER], [creux] pour un arbre du mode variantes. Le corpus n'en a jamais. */
    private fun siVariante(creux: Expression, sinon: Expression): Expression =
        if (this == FILTER) switchCase(has(VARIANTE), creux, sinon) else sinon

    private fun siGroupeDeVariantes(creux: Expression, sinon: Expression): Expression =
        if (this == FILTER) {
            switchCase(Expression.gt(Expression.toNumber(get(VARIANTES_COUNT)), literal(0)), creux, sinon)
        } else {
            sinon
        }

    /** Couleur des pins isolés : la découverte, sauf en mode variantes où tout est acquis et reste à varier. */
    fun couleurDesPins(decouverte: Expression): Expression = siVariante(couleur(CREUX_FOND), decouverte)

    fun setVisible(style: Style, visible: Boolean) {
        val value = if (visible) Property.VISIBLE else Property.NONE
        for (id in listOf(pointsId, clustersId, countId)) {
            style.getLayer(id)?.setProperties(PropertyFactory.visibility(value))
        }
    }

    /** À part : plus larges qu'un pin, les icônes dépasseraient sous le corpus pendant une bascule. */
    fun setIconesVisibles(style: Style, visible: Boolean) {
        style.getLayer(variantesId)
            ?.setProperties(PropertyFactory.visibility(if (visible) Property.VISIBLE else Property.NONE))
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
     * timeout de sécurité.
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
internal fun Style.Builder.withPins(context: Context, sets: List<PinLayers>, withLabels: Boolean): Style.Builder = apply {
    if (PinLayers.FILTER in sets) {
        for (v in Variante.entries) withImage(IMAGE_VARIANTE + v.bit, pionCreux(context, v))
    }
    for (set in sets) {
        withSource(set.newSource())
        withLayers(*set.newLayers(withLabels).toTypedArray())
    }
}

/** Icône de [variante] dans un pion creux, à sa plus grande taille (cf. `iconSize`). */
private fun pionCreux(context: Context, variante: Variante): Bitmap {
    val dp = context.resources.displayMetrics.density
    val cote = (TAILLE_ICONE_DP * dp).roundToInt()
    val bitmap = Bitmap.createBitmap(context.resources.displayMetrics, cote, cote, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    val trait = 2.4f * dp
    val pinceau = Paint(Paint.ANTI_ALIAS_FLAG)
    val rayon = (cote - trait) / 2f
    pinceau.color = Color.parseColor(CREUX_FOND)
    canvas.drawCircle(cote / 2f, cote / 2f, rayon, pinceau)
    pinceau.color = Color.parseColor(CREUX_TRAIT)
    pinceau.style = Paint.Style.STROKE
    pinceau.strokeWidth = trait
    canvas.drawCircle(cote / 2f, cote / 2f, rayon, pinceau)
    val marge = (cote * 0.18f).roundToInt()
    checkNotNull(context.getDrawable(variante.icone)).mutate().run {
        setTint(Color.parseColor(CREUX_TRAIT))
        setBounds(marge, marge, cote - marge, cote - marge)
        draw(canvas)
    }
    return bitmap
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
    val decouverte = buildDiscoveryExpression(capturedSpecies, capturedRemarquables)
    for (set in PinLayers.entries) {
        val couleur = PropertyFactory.circleColor(set.couleurDesPins(decouverte))
        (style.getLayer(set.pointsId) as? CircleLayer)?.setProperties(couleur)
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
