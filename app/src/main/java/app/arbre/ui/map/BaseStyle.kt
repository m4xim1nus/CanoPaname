package app.arbre.ui.map

import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style

private const val TAG = "BaseStyle"
private const val STYLE_TIMEOUT_MS = 10_000L
private const val STYLE_POLL_MS = 100L

// Fond uni, sans source ni police : rien à télécharger, les arbres (locaux)
// restent utilisables.
private const val FALLBACK_STYLE_JSON =
    """{"version":8,"name":"repli","sources":{},"layers":[
       {"id":"fond","type":"background","paint":{"background-color":"#F2EFE9"}}]}"""

internal class LoadedStyle(val style: Style, val isFallback: Boolean)

/**
 * Charge le style en ligne, ou un fond uni embarqué s'il est injoignable
 * (1er lancement hors ligne, réseau refusé à l'app, OpenFreeMap en panne) —
 * `setStyle` ne rappelle jamais en cas d'échec, l'app resterait sous le splash.
 * Les lancements suivants passent en général par le cache de MapLibre.
 *
 * Le délai ne court que si [isRendering] : le callback de `setStyle` est gelé
 * tant que la view est en pause (onboarding, nav pendant le cold start), une
 * attente qui courrait là basculerait en repli sans que le réseau soit en cause.
 *
 * Main thread. Pas de retour au style en ligne en cours de session : il
 * faudrait reposer sources, layers et puck. Le `MapHost` vit avec l'Activity :
 * il faut fermer l'app (récents) puis la relancer.
 */
internal suspend fun loadStyleOrFallback(
    map: MapLibreMap,
    url: String,
    isRendering: () -> Boolean,
): LoadedStyle {
    val online = CompletableDeferred<Style>()
    map.setStyle(url)
    // `getStyle` et pas le callback de `setStyle` : MapLibre jette ce dernier au
    // premier échec réseau, alors qu'il continue de réessayer (1 s, 2 s, 4 s…).
    map.getStyle { online.complete(it) }
    var waitedMs = 0L
    while (waitedMs < STYLE_TIMEOUT_MS) {
        val tickStart = SystemClock.elapsedRealtime()
        val style = withTimeoutOrNull(STYLE_POLL_MS) { online.await() }
        if (style != null) return LoadedStyle(style, isFallback = false)
        // Temps réel, pas STYLE_POLL_MS : le splash charge le main thread, un
        // tour dure couramment le double.
        if (isRendering()) waitedMs += SystemClock.elapsedRealtime() - tickStart
    }
    Log.w(TAG, "Style injoignable après $STYLE_TIMEOUT_MS ms — fond de repli")
    val fallback = CompletableDeferred<Style>()
    map.setStyle(Style.Builder().fromJson(FALLBACK_STYLE_JSON)) { fallback.complete(it) }
    return LoadedStyle(fallback.await(), isFallback = true)
}
