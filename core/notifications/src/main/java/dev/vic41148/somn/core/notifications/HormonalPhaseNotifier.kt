package dev.vic41148.somn.core.notifications

import dev.vic41148.somn.core.domain.model.MenstrualCyclePhase
import dev.vic41148.somn.core.domain.model.UserProfile
import javax.inject.Inject

class HormonalPhaseNotifier @Inject constructor(
    private val notificationEngine: NotificationEngine
) {

    fun checkAndNotify(profile: UserProfile, phase: MenstrualCyclePhase) {
        if (phase == MenstrualCyclePhase.LUTEAL) {
            notificationEngine.showNotification(
                id = 1003,
                channelId = NotificationEngine.CHANNEL_REPORTS,
                title = notificationEngine.text(R.string.notification_luteal_title),
                content = notificationEngine.text(R.string.notification_luteal_content)
            )
        }
    }
}
