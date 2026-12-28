package dev.vic41148.somn.core.notifications

import android.content.Context
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.vic41148.somn.core.data.backup.BackupFailureNotifier
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 1.12 (F-B5): posts the local notification when automatic backups have failed
 * three times in a row. Rate limiting lives in core:data's status transition;
 * this only renders. Tapping opens Data Export & Backup directly, and names
 * the count so the message carries facts.
 */
@Singleton
class BackupFailureAlertNotifier @Inject constructor(
    @ApplicationContext private val context: Context,
    private val notificationEngine: NotificationEngine
) : BackupFailureNotifier {

    override fun onRepeatedBackupFailures(consecutiveFailures: Int) {
        // Tap-through: land directly on Data Export & Backup where the failure is explained.
        val launchIntent = context.packageManager.getLaunchIntentForPackage(context.packageName)?.apply {
            putExtra(NotificationEngine.EXTRA_OPEN_DATA_EXPORT, true)
        }
        notificationEngine.showNotification(
            id = NOTIFICATION_ID,
            channelId = NotificationEngine.CHANNEL_REPORTS,
            title = notificationEngine.text(R.string.notification_backup_failure_title),
            content = notificationEngine.text(
                R.string.notification_backup_failure_content,
                consecutiveFailures
            ),
            intent = launchIntent
        )
    }

    companion object {
        const val NOTIFICATION_ID = 4401
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class BackupFailureNotifierModule {

    @Binds
    abstract fun bindBackupFailureNotifier(
        notifier: BackupFailureAlertNotifier
    ): BackupFailureNotifier
}
