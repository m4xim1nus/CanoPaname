package app.arbre.ui.map

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.snapshotFlow
import app.arbre.R
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import java.net.HttpURLConnection
import java.net.URL
import kotlin.coroutines.cancellation.CancellationException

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
 * Le délai ne court que si [isRendering] : app en arrière-plan, MapLibre suspend
 * ses requêtes, une attente qui courrait là basculerait en repli sans que le
 * réseau soit en cause.
 *
 * Les layers d'arbres [pins] arrivent avec le style (cf. [withPins]), le repère de l'arbre ouvert aussi.
 * Main thread.
 */
private suspend fun loadStyleOrFallback(
    context: Context,
    map: MapLibreMap,
    url: String,
    pins: List<PinLayers>,
    isRendering: () -> Boolean,
): LoadedStyle {
    val online = CompletableDeferred<Style>()
    map.setStyle(Style.Builder().fromUri(url).withPins(context, pins, withLabels = true).withRepere())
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
    val builder = Style.Builder().fromJson(FALLBACK_STYLE_JSON).withPins(context, pins, withLabels = false).withRepere()
    map.setStyle(builder) { fallback.complete(it) }
    return LoadedStyle(fallback.await(), isFallback = true)
}

/**
 * Tient un style chargé dans [slot] et y fait vivre [content] (arbres, observers).
 * Ne rend jamais la main sur le fond de repli : revient seul au style en ligne dès
 * qu'il redevient joignable. [content] est alors annulé puis relancé sur le nouveau
 * style, l'ancien n'étant plus utilisable. Un observer en échec n'emporte pas les autres.
 */
internal suspend fun runWithStyle(
    context: Context,
    slot: MapSlot,
    map: MapLibreMap,
    pins: List<PinLayers>,
    content: suspend CoroutineScope.(Style) -> Unit,
) {
    val url = context.getString(R.string.map_style_url)
    val logFailure = CoroutineExceptionHandler { _, e -> Log.e(TAG, "Contenu de la carte en échec", e) }
    var failedReturns = -1
    while (true) {
        slot.style = null
        val loaded = loadStyleOrFallback(context, map, url, pins) { slot.rendering.value }
        slot.style = loaded.style
        if (loaded.isFallback) failedReturns++
        slot.baseMapMissing = loaded.isFallback && failedReturns == 0
        supervisorScope {
            val job = launch(logFailure) { supervisorScope { content(loaded.style) } }
            if (loaded.isFallback) {
                // Jamais avant le premier rendu : l'annuler laisserait le splash levé.
                snapshotFlow { slot.pinsRendered }.first { it }
                // Chaque retour raté vide la carte ~10 s : on les espace.
                if (failedReturns > 0) delay(returnDelayMs(failedReturns))
                awaitStyleReachable(context, slot, url)
                Log.i(TAG, "Style de nouveau joignable")
                job.cancelAndJoin()
            }
        }
        if (!loaded.isFallback) return
    }
}

/** 1 min après un premier retour raté, puis le double à chaque fois, 16 min au plus. */
internal fun returnDelayMs(failedReturns: Int): Long =
    60_000L shl (failedReturns - 1).coerceIn(0, 4)

/**
 * Suspend jusqu'à ce que le style réponde vraiment. Vérifié par une requête avant
 * de lâcher le repli : le réseau peut être là sans qu'OpenFreeMap réponde, et un
 * `setStyle` en échec viderait la carte 10 s.
 */
private suspend fun awaitStyleReachable(context: Context, slot: MapSlot, url: String) {
    while (true) {
        slot.rendering.first { it }
        awaitNetwork(context)
        val reachable = withContext(Dispatchers.IO) { isReachable(url) }
        // Réponse arrivée app en poche : périmée au retour, on revérifiera.
        if (!slot.rendering.value) continue
        if (reachable) return
        delay(REACHABLE_RETRY_MS)
    }
}

private suspend fun awaitNetwork(context: Context) {
    val manager = context.getSystemService(ConnectivityManager::class.java) ?: return
    try {
        callbackFlow {
            val callback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    trySend(Unit)
                }
            }
            manager.registerDefaultNetworkCallback(callback)
            awaitClose { manager.unregisterNetworkCallback(callback) }
        }.first()
    } catch (e: CancellationException) {
        throw e
    } catch (e: RuntimeException) {
        // Refus du système (trop de callbacks, bug connu d'Android 11) : on s'en
        // passe, `isReachable` sera retenté à intervalle fixe.
        Log.w(TAG, "Surveillance du réseau impossible", e)
    }
}

/** Le style entier, lu assez vite pour que MapLibre tienne ensuite ses 10 s. */
private fun isReachable(url: String): Boolean = runCatching {
    val startedAtMs = SystemClock.elapsedRealtime()
    val connection = URL(url).openConnection() as HttpURLConnection
    connection.connectTimeout = REACHABLE_TIMEOUT_MS
    connection.readTimeout = REACHABLE_TIMEOUT_MS
    try {
        connection.responseCode == HttpURLConnection.HTTP_OK &&
            connection.inputStream.use { it.readBytes() }.isNotEmpty() &&
            SystemClock.elapsedRealtime() - startedAtMs < REACHABLE_TIMEOUT_MS
    } finally {
        connection.disconnect()
    }
}.getOrDefault(false)
