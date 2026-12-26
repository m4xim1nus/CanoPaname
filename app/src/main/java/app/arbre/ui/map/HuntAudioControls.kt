package app.arbre.ui.map

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import app.arbre.data.rememberHuntSession
import app.arbre.hunt.HuntSession
import app.arbre.hunt.VoiceStatus
import app.arbre.ui.common.showSnackbarFor
import app.arbre.util.LocationProvider
import kotlinx.coroutines.launch

// Chasse audio : la notification du service est SA surface de contrôle
// (bouton stop, téléphone en poche) — sans POST_NOTIFICATIONS on refuse
// de démarrer plutôt que de lancer un service GPS invisible et inarrêtable
// hors app.
/** Bascule de la chasse audio : permissions, puis démarrage ou arrêt du service. */
@Composable
internal fun rememberHuntAudioToggle(host: MapHost?, snackbar: SnackbarHostState, locationOwner: String): () -> Unit {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val huntAudioActive by rememberHuntSession().active.collectAsState()
    val notifPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            host?.startHuntAudio()
        } else {
            scope.launch {
                snackbar.showSnackbar("Autorise les notifications : c'est le bouton stop de la chasse")
            }
        }
    }

    // Étapes POST_NOTIFICATIONS → démarrage du séquencement casque. L'état
    // `active` ne bascule que quand le service a réellement démarré (cf.
    // HuntSession — pas d'optimisme UI).
    fun startHuntAudio() {
        val needsNotifPermission = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        if (needsNotifPermission) {
            notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            host?.startHuntAudio()
        }
    }

    // Launcher de localisation dédié au casque : sur grant, on reprend le
    // démarrage audio là où il s'était arrêté (pattern « rejouer après
    // grant » de CaptureLauncher). Réutiliser `permissionLauncher` jouerait
    // recentrage caméra + snackbar localisation — hors sujet pour un tap audio.
    val huntLocPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        if (LocationProvider.hasFineLocationPermission(ctx)) {
            LocationProvider.acquire(ctx, locationOwner)
            startHuntAudio()
        } else {
            scope.launch { showLocationRefused(ctx, snackbar) }
        }
    }

    return {
        when {
            host == null -> Unit // pas de panneau chasse en mode filtré
            huntAudioActive || host.huntAudioPending -> host.stopHuntAudio()
            !LocationProvider.hasFineLocationPermission(ctx) ->
                huntLocPermissionLauncher.launch(LocationProvider.LOCATION_PERMISSIONS)
            else -> startHuntAudio()
        }
    }
}

// Arrêt subi du guidage audio (kill système, erreurs répétées) : le
// service pose le flag sticky, on l'acquitte ici. `huntRequested = true` :
// le panneau reste ouvert — ou s'ouvre, si l'arrêt est survenu pendant
// qu'on était ailleurs et qu'on revient sur la carte — la chasse bascule
// en visuel plutôt que de disparaître sans un mot. Les arrêts volontaires
// (✕, toggle, stop notification) ne passent jamais par ce flag. Mode
// normal seulement, même argument que le hint voix ci-dessus.
@Composable
internal fun UnexpectedHuntStopEffect(huntSession: HuntSession, snackbar: SnackbarHostState, onStopped: () -> Unit) {
    LaunchedEffect(Unit) {
        huntSession.stoppedUnexpectedly.collect { stopped ->
            if (!stopped) return@collect
            onStopped()
            // showSnackbar nu (pas showSnackbarFor) : attend son tour sur
            // le mutex du host aussi longtemps qu'il faut — un timeout
            // expirerait sans rien montrer derrière une snackbar longue
            // (hint voix 10 s). Acquittement APRÈS l'affichage : si la
            // composition meurt pendant l'attente, le flag reste armé et
            // le message rejoue au prochain mount (at-least-once). Pas de
            // boucle : l'écriture false est ignorée par le return@collect.
            snackbar.showSnackbar("Guidage audio interrompu", duration = SnackbarDuration.Long)
            huntSession.acknowledgeUnexpectedStop()
        }
    }
}

// Hint d'installation d'un moteur vocal, réagissant au `voiceStatus` remonté
// par le HuntAudioService (le service tourne écran éteint : il ne peut pas
// afficher de snackbar lui-même, l'UI le fait quand elle est là). One-shot par
// session de chasse via `MapHost.voiceHintConsumed` (Activity-scopé — un flag
// local rejouerait la snackbar à chaque remount de MapScreen), volontairement
// non persisté : le rappel à chaque chasse est acceptable, et il disparaît de
// lui-même une fois un moteur installé. SherpaTTS en lien direct (voix Piper
// FR neurales, offline après téléchargement du modèle — RHVoice n'a PAS de
// français) ; eSpeak-NG marche aussi mais on ne propose qu'un chemin.
@Composable
internal fun HuntVoiceHint(host: MapHost, huntSession: HuntSession, snackbar: SnackbarHostState) {
    val ctx = LocalContext.current
    val voiceStatus by huntSession.voiceStatus.collectAsState()
    LaunchedEffect(voiceStatus) {
        when (voiceStatus) {
            null -> host.voiceHintConsumed = false // fin de chasse : réarme
            VoiceStatus.NoEngine -> {
                if (host.voiceHintConsumed) return@LaunchedEffect
                host.voiceHintConsumed = true
                val result = snackbar.showSnackbar(
                    "Pas de moteur vocal — la chasse bipera",
                    actionLabel = "Installer",
                    duration = SnackbarDuration.Long,
                )
                if (result == SnackbarResult.ActionPerformed) {
                    val launched = runCatching {
                        ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(SHERPATTS_FDROID_URL)))
                    }
                    // Pas de navigateur (GrapheneOS durci) : ne pas avaler le
                    // tap sans retour.
                    if (launched.isFailure) {
                        showSnackbarFor(snackbar, "Aucun navigateur — cherche SherpaTTS sur F-Droid")
                    }
                }
            }
            VoiceStatus.NoFrench -> {
                if (host.voiceHintConsumed) return@LaunchedEffect
                host.voiceHintConsumed = true
                showSnackbarFor(
                    snackbar,
                    "Le moteur vocal n'a pas de voix française — la chasse bipera",
                    ms = 6000,
                )
            }
            else -> Unit
        }
    }
}

private const val SHERPATTS_FDROID_URL =
    "https://f-droid.org/fr/packages/org.woheller69.ttsengine/"
