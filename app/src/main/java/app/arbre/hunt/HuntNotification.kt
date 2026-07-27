package app.arbre.hunt

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.compose.ui.graphics.toArgb
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import app.arbre.MainActivity
import app.arbre.R
import app.arbre.ui.theme.RemarquableOrange

/**
 * Notification persistante du [HuntAudioService]. Channel `IMPORTANCE_LOW` :
 * pas de son ni de heads-up — c'est la voix (item 2) qui parle, la notification
 * n'est que la surface de contrôle (état + bouton stop), lisible sur l'écran
 * de verrouillage. Le channel est créé par le service à son `onCreate`, pas
 * par `ArbresApp` : il n'apparaît dans les réglages système qu'une fois la
 * chasse audio réellement utilisée.
 */
internal object HuntNotification {

    const val NOTIFICATION_ID = 1
    private const val CHANNEL_ID = "hunt_audio"

    fun ensureChannel(context: Context) {
        val channel = NotificationChannelCompat.Builder(
            CHANNEL_ID,
            NotificationManagerCompat.IMPORTANCE_LOW,
        )
            .setName("Chasse audio")
            .setDescription("Guidage vocal vers les arbres remarquables")
            .setShowBadge(false)
            .setVibrationEnabled(false)
            .build()
        NotificationManagerCompat.from(context).createNotificationChannel(channel)
    }

    fun build(context: Context, statusText: String): Notification {
        // Tap → retour sur la carte ; le panneau chasse se rouvre tout seul
        // (huntActive dérivé de HuntSession.active côté MapScreen).
        val contentIntent = PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java).addFlags(
                Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP,
            ),
            PendingIntent.FLAG_IMMUTABLE,
        )
        // getForegroundService (pas getService) : le stop part souvent d'un
        // téléphone en poche, app en arrière-plan — un getService y serait
        // soumis aux restrictions de démarrage background.
        val stopIntent = PendingIntent.getForegroundService(
            context,
            0,
            Intent(context, HuntAudioService::class.java)
                .setAction(HuntAudioService.ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_arbre_canonical)
            .setColor(RemarquableOrange.toArgb())
            .setContentTitle("Chasse aux remarquables")
            .setContentText(statusText)
            .setContentIntent(contentIntent)
            .setOngoing(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .addAction(0, "Arrêter", stopIntent)
            .build()
    }
}
