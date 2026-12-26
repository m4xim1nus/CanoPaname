package app.arbre.ui.map

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.os.SystemClock
import android.util.Log
import app.arbre.R
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import java.net.HttpURLConnection
import java.net.URL

private const val TAG = "BaseStyle"
private const val STYLE_TIMEOUT_MS = 10_000L
private const val STYLE_POLL_MS = 100L
private const val REACHABLE_RETRY_MS = 30_000L
private const val REACHABLE_TIMEOUT_MS = 5_000

// Fond uni, sans source ni police : rien à télécharger, les arbres (locaux)
// restent utilisables.
private const val FALLBACK_STYLE_JSON =
    """{"version":8,"name":"repli","sources":{},"layers":[
       {"id":"fond","type":"background","paint":{"background-color":"#F2EFE9"}}]}"""

private class LoadedStyle(val style: Style, val isFallback: Boolean)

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
 * Les layers d'arbres [pins] arrivent avec le style (cf. [withPins]).
 * Main thread.
 */
private suspend fun loadStyleOrFallback(
    map: MapLibreMap,
    url: String,
    pins: List<PinLayers>,
    isRendering: () -> Boolean,
): LoadedStyle {
    val online = CompletableDeferred<Style>()
    map.setStyle(Style.Builder().fromUri(url).withPins(pins, withLabels = true))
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
    map.setStyle(Style.Builder().fromJson(FALLBACK_STYLE_JSON).withPins(pins, withLabels = false)) { fallback.complete(it) }
    return LoadedStyle(fallback.await(), isFallback = true)
}

/**
 * Tient un style chargé dans [slot] et y fait vivre [content] (arbres, observers).
 * Ne rend jamais la main. Sur le fond de repli, revient seul au style en ligne
 * dès qu'il redevient joignable : [content] est annulé puis relancé sur le
 * nouveau style, l'ancien n'étant plus utilisable.
 */
internal suspend fun runWithStyle(
    context: Context,
    slot: MapSlot,
    map: MapLibreMap,
    pins: List<PinLayers>,
    content: suspend CoroutineScope.(Style) -> Unit,
) {
    val url = context.getString(R.string.map_style_url)
    var announced = false
    while (true) {
        slot.style = null
        val loaded = loadStyleOrFallback(map, url, pins) { slot.rendering.value }
        slot.style = loaded.style
        slot.baseMapMissing = loaded.isFallback && !announced
        announced = true
        coroutineScope {
            val job = launch { content(loaded.style) }
            if (loaded.isFallback) {
                awaitStyleReachable(context, slot, url)
                Log.i(TAG, "Style de nouveau joignable")
                job.cancelAndJoin()
            }
        }
        if (!loaded.isFallback) return
    }
}

/**
 * Suspend jusqu'à ce que le style réponde vraiment. Vérifié par une requête avant
 * de lâcher le repli : le réseau peut être là sans qu'OpenFreeMap réponde, et un
 * `setStyle` en échec figerait la carte 10 s. Rien ne tourne en arrière-plan.
 */
private suspend fun awaitStyleReachable(context: Context, slot: MapSlot, url: String) {
    while (true) {
        slot.rendering.first { it }
        awaitNetwork(context)
        if (withContext(Dispatchers.IO) { isReachable(url) }) {
            slot.rendering.first { it }
            return
        }
        delay(REACHABLE_RETRY_MS)
    }
}

private suspend fun awaitNetwork(context: Context) {
    val manager = context.getSystemService(ConnectivityManager::class.java) ?: return
    callbackFlow {
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                trySend(Unit)
            }
        }
        manager.registerDefaultNetworkCallback(callback)
        awaitClose { manager.unregisterNetworkCallback(callback) }
    }.first()
}

private fun isReachable(url: String): Boolean = runCatching {
    val connection = URL(url).openConnection() as HttpURLConnection
    connection.connectTimeout = REACHABLE_TIMEOUT_MS
    connection.readTimeout = REACHABLE_TIMEOUT_MS
    try {
        connection.responseCode == HttpURLConnection.HTTP_OK
    } finally {
        connection.disconnect()
    }
}.getOrDefault(false)
