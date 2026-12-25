package dev.vic41148.somn.feature.alarm.service

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * F-S1: on dismiss, stopAlarm/stopForeground/enqueue run first with no suspension
 * before them, the history record is handed off asynchronously, and stopSelf() is
 * last — so a second alarm firing during the history write can never be stopped
 * by this dismiss path.
 */
class AlarmDismissSequenceTest {

    @Test
    fun stopsRunBeforeRecordAndStopSelfIsLast() {
        val calls = mutableListOf<String>()

        AlarmDismissSequence.run(
            stopAlarm = { calls.add("stopAlarm") },
            stopForeground = { calls.add("stopForeground") },
            enqueueDismissBackup = { calls.add("enqueueBackup") },
            recordEventAsync = { calls.add("recordEventAsync") },
            stopSelf = { calls.add("stopSelf") }
        )

        assertEquals(
            listOf("stopAlarm", "stopForeground", "enqueueBackup", "recordEventAsync", "stopSelf"),
            calls
        )
    }
}
