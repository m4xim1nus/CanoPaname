package app.arbre.ui.common

import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Affiche [msg] pendant exactement [ms] ms via la durée Indefinite + timeout.
 * Material 3 ne propose que Short (4 s) / Long (10 s) / Indefinite, d'où ce
 * helper pour les valeurs intermédiaires (5 s par défaut). Cancellable : si le
 * caller (LaunchedEffect ou autre) est annulé, `showSnackbar` l'est aussi et
 * la snackbar disparaît. L'annulation par timeout retire **sa propre**
 * snackbar (finally interne de [SnackbarHostState.showSnackbar]) — jamais de
 * `currentSnackbarData?.dismiss()`, qui couperait une snackbar tierce entrée
 * entre-temps.
 */
suspend fun showSnackbarFor(
    host: SnackbarHostState,
    msg: String,
    ms: Long = 5000,
) {
    withTimeoutOrNull(ms) {
        host.showSnackbar(msg, duration = SnackbarDuration.Indefinite)
    }
}
