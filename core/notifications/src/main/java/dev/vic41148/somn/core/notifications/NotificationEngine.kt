package dev.vic41148.somn.core.notifications

import dev.vic41148.somn.core.ui.localization.withAppLocale
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.annotation.StringRes
import androidx.core.app.NotificationCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class NotificationEngine @Inject constructor(
    @ApplicationContext private val context: Context
) {

    private val notificationManager = 
        context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    init {
        createChannels()
    }

    private fun createChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val alertsChannel = NotificationChannel(
                CHANNEL_ALERTS,
                context.withAppLocale().getString(R.string.channel_alerts_name),
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = context.withAppLocale().getString(R.string.channel_alerts_description)
            }

            val reportsChannel = NotificationChannel(
                CHANNEL_REPORTS,
                context.withAppLocale().getString(R.string.channel_reports_name),
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = context.withAppLocale().getString(R.string.channel_reports_description)
            }

            val remindersChannel = NotificationChannel(
                CHANNEL_REMINDERS,
                context.withAppLocale().getString(R.string.channel_reminders_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = context.withAppLocale().getString(R.string.channel_reminders_description)
            }

            notificationManager.createNotificationChannels(
                listOf(alertsChannel, reportsChannel, remindersChannel)
            )
        }
    }

    fun showNotification(
        id: Int,
        channelId: String,
        title: String,
        content: String,
        intent: Intent? = null
    ) {
        val builder = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(dev.vic41148.somn.core.ui.R.drawable.ic_somn_notification)
            .setContentTitle(title)
            .setContentText(content)
            .setStyle(NotificationCompat.BigTextStyle().bigText(content))
            .setPriority(
                when (channelId) {
                    CHANNEL_ALERTS -> NotificationCompat.PRIORITY_HIGH
                    CHANNEL_REMINDERS -> NotificationCompat.PRIORITY_LOW
                    else -> NotificationCompat.PRIORITY_DEFAULT
                }
            )
            .setAutoCancel(true)

        intent?.let {
            val pendingIntent = PendingIntent.getActivity(
                context,
                id,
                it,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            builder.setContentIntent(pendingIntent)
        }

        notificationManager.notify(id, builder.build())
    }

    fun text(@StringRes resourceId: Int, vararg formatArgs: Any): String =
        context.withAppLocale().getString(resourceId, *formatArgs)

    companion object {
        const val CHANNEL_ALERTS = "somn_alerts_channel"
        const val CHANNEL_REPORTS = "somn_reports_channel"
        const val CHANNEL_REMINDERS = "somn_reminders_channel"

        // Notification tap-through destination extras, consumed by the app NavGraph.
        // Defined here because the senders live in this module and cannot import app classes.
        const val EXTRA_OPEN_WIND_DOWN = "dev.vic41148.somn.extra.OPEN_WIND_DOWN"
        const val EXTRA_OPEN_DATA_EXPORT = "dev.vic41148.somn.extra.OPEN_DATA_EXPORT"
    }
}
