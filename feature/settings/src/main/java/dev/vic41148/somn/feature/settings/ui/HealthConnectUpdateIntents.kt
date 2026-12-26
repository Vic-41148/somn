package dev.vic41148.somn.feature.settings.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.health.connect.client.HealthConnectClient

/** Store page for the Health Connect provider app, so the user can update it in place. */
internal fun healthConnectUpdateIntent(): Intent =
    Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=com.google.android.apps.healthdata"))

/** Fallback when no store app handles the update intent, for example on F-Droid installs. */
internal fun healthConnectAppDetailsIntent(): Intent =
    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:com.google.android.apps.healthdata"))

/**
 * Health Connect's own settings screen (manage data / per-app permissions), where
 * grants can be reviewed or revoked outside Somn. Falls back to the provider
 * app's details page when the SDK intent is unavailable on this provider build.
 */
internal fun healthConnectSettingsIntent(context: Context): Intent =
    runCatching { HealthConnectClient.getHealthConnectManageDataIntent(context) }
        .getOrElse { healthConnectAppDetailsIntent() }
