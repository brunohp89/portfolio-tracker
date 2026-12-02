package io.github.brunohp89.portfolio.notify

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import io.github.brunohp89.portfolio.MainActivity
import io.github.brunohp89.portfolio.R
import io.github.brunohp89.portfolio.app

/** One Android channel per alert type, so each can be silenced from the system settings too. */
object Notifier {
    const val EXTRA_TAB = "tab"

    private fun channelId(type: AlertType) = "alerts." + type.name.lowercase()

    fun createChannels(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java)
        val channels = listOf(
            NotificationChannel(channelId(AlertType.TRANSACTION), "Movimenti", NotificationManager.IMPORTANCE_DEFAULT)
                .apply { description = "Nuovi movimenti sui conti" },
            NotificationChannel(channelId(AlertType.CONNECTOR), "Connettori", NotificationManager.IMPORTANCE_HIGH)
                .apply { description = "Banche da ricollegare, Wallet non sincronizzato" },
            NotificationChannel(channelId(AlertType.BRIEF), "Brief", NotificationManager.IMPORTANCE_LOW)
                .apply { description = "Brief giornaliero pronto" },
            NotificationChannel(channelId(AlertType.UPDATE), "Aggiornamenti", NotificationManager.IMPORTANCE_LOW)
                .apply { description = "Nuova versione dell'app" },
            NotificationChannel(channelId(AlertType.VALUE), "Valore giornaliero", NotificationManager.IMPORTANCE_LOW)
                .apply { description = "Valore del portafoglio dopo la chiusura di Wall Street" },
        )
        nm.createNotificationChannels(channels)
    }

    fun canPost(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    /** Logs the alert and, when allowed, shows it. [publicText] replaces the body on the lock screen. */
    fun post(context: Context, alert: Alert, tab: String, publicText: String?) {
        context.app.alerts.add(alert)
        if (!canPost(context)) return
        val open = PendingIntent.getActivity(
            context,
            alert.id.hashCode(),
            Intent(context, MainActivity::class.java).putExtra(EXTRA_TAB, tab).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val builder = NotificationCompat.Builder(context, channelId(alert.type))
            .setSmallIcon(R.drawable.ic_stat_portfolio)
            .setContentTitle(alert.title)
            .setContentText(alert.body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(alert.body))
            .setWhen(alert.at)
            .setShowWhen(true)
            .setAutoCancel(true)
            .setContentIntent(open)
            .setCategory(if (alert.type == AlertType.CONNECTOR) NotificationCompat.CATEGORY_ERROR else NotificationCompat.CATEGORY_STATUS)
        if (publicText != null) {
            builder.setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            builder.setPublicVersion(
                NotificationCompat.Builder(context, channelId(alert.type))
                    .setSmallIcon(R.drawable.ic_stat_portfolio)
                    .setContentTitle("Portfolio")
                    .setContentText(publicText)
                    .build(),
            )
        }
        try {
            NotificationManagerCompat.from(context).notify(alert.id.hashCode(), builder.build())
        } catch (_: SecurityException) {
            // Permission withdrawn between the check and the call: the alert is still in the log.
        }
    }
}
