package app.arbre.hunt

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * État « chasse audio » partagé entre le [HuntAudioService] et l'UI, porté par
 * `ArbresApp` (eager, comme `seasonStore`). Writer unique : le service —
 * [active] bascule à `true` dans `onStartCommand` et revient à `false` dans
 * `onDestroy`, jamais depuis l'UI (pas de bascule optimiste : si le démarrage
 * du service échoue, le toggle reste éteint au lieu de mentir). Un kill de
 * process emporte le singleton avec le service : relance cohérente à `false`.
 *
 * [start]/[stop] encapsulent les `Intent` pour que l'UI n'importe jamais la
 * classe du service.
 */
class HuntSession {

    private val _active = MutableStateFlow(false)
    val active: StateFlow<Boolean> = _active.asStateFlow()

    internal fun setActive(value: Boolean) {
        _active.value = value
    }

    /**
     * Demande le démarrage de la chasse audio. Pré-requis côté appelant :
     * ACCESS_FINE_LOCATION accordée (et POST_NOTIFICATIONS sur API ≥ 33) —
     * cf. le séquencement du toggle casque dans `MapScreen`.
     */
    fun start(context: Context) {
        ContextCompat.startForegroundService(
            context,
            Intent(context, HuntAudioService::class.java),
        )
    }

    fun stop(context: Context) {
        context.stopService(Intent(context, HuntAudioService::class.java))
    }
}
