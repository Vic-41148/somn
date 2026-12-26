package dev.vic41148.somn.feature.alarm.receiver

/**
 * Which system broadcasts must recompute enabled alarm triggers.
 *
 * One-shot AlarmManager triggers are absolute epoch millis computed from the device
 * timezone at schedule time, so a clock/timezone/date change (or an app update, which
 * can clear them) leaves alarms firing at the wrong local time — or not at all — unless
 * they are recomputed. [BootReceiver] handles exactly this set; the manifest must declare
 * the same actions (locked in by AlarmManifestTest).
 *
 * Pure object on purpose: the decision is unit-testable on the JVM without Android types
 * (the receiver passes `intent.action` strings through [shouldReschedule]).
 */
object AlarmReschedulePolicy {

    val actions: Set<String> = setOf(
        "android.intent.action.LOCKED_BOOT_COMPLETED",
        "android.intent.action.BOOT_COMPLETED",
        // Intent.ACTION_TIME_CHANGED's wire value is ACTION_TIME_SET.
        "android.intent.action.TIME_SET",
        "android.intent.action.TIMEZONE_CHANGED",
        "android.intent.action.MY_PACKAGE_REPLACED",
        "android.intent.action.DATE_CHANGED"
    )

    fun shouldReschedule(action: String?): Boolean = action != null && action in actions
}
