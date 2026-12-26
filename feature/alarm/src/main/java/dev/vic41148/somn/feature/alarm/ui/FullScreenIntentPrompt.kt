package dev.vic41148.somn.feature.alarm.ui

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings

/**
 * Pure policy check for Android 14+ (API 34+) full-screen intent permission.
 * Returns true when alarms may silently downgrade to heads-up notifications
 * unless the user grants full-screen intent access in system settings.
 */
internal fun needsFullScreenIntentPrompt(
    sdkInt: Int,
    canUseFullScreenIntent: Boolean
): Boolean = sdkInt >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && !canUseFullScreenIntent

internal fun canUseFullScreenIntentCompat(context: Context): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return true
    val nm = context.getSystemService(NotificationManager::class.java) ?: return true
    return nm.canUseFullScreenIntent()
}

internal fun fullScreenIntentSettingsIntent(context: Context): Intent {
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
        Intent(
            Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT,
            Uri.fromParts("package", context.packageName, null)
        )
    } else {
        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
            putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        }
    }
}
