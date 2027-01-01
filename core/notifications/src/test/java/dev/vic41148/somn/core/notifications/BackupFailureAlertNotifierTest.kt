package dev.vic41148.somn.core.notifications

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BackupFailureAlertNotifierTest {

    @Test
    fun onRepeatedBackupFailures_postsOnReportsChannelWithFailureCount() {
        val context = RuntimeEnvironment.getApplication()
        val notifier = BackupFailureAlertNotifier(context, NotificationEngine(context))

        notifier.onRepeatedBackupFailures(consecutiveFailures = 3)

        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val posted = Shadows.shadowOf(nm).getNotification(BackupFailureAlertNotifier.NOTIFICATION_ID)
        assertThat(posted).isNotNull()
        assertThat(BackupFailureAlertNotifier.NOTIFICATION_ID).isEqualTo(4401)
        assertThat(posted.channelId).isEqualTo(NotificationEngine.CHANNEL_REPORTS)
        assertThat(posted.extras.getString(Notification.EXTRA_TITLE))
            .isEqualTo(context.getString(R.string.notification_backup_failure_title))
        assertThat(posted.extras.getString(Notification.EXTRA_TEXT))
            .isEqualTo(context.getString(R.string.notification_backup_failure_content, 3))
        assertThat(posted.flags and Notification.FLAG_AUTO_CANCEL).isNotEqualTo(0)
    }

    @Test
    fun subsequentFailureCount_updatesExistingNotificationInPlace() {
        val context = RuntimeEnvironment.getApplication()
        val notifier = BackupFailureAlertNotifier(context, NotificationEngine(context))

        notifier.onRepeatedBackupFailures(consecutiveFailures = 3)
        notifier.onRepeatedBackupFailures(consecutiveFailures = 5)

        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val all = Shadows.shadowOf(nm).allNotifications
        assertThat(all).hasSize(1)
        assertThat(all.single().extras.getString(Notification.EXTRA_TEXT))
            .isEqualTo(context.getString(R.string.notification_backup_failure_content, 5))
    }
}
