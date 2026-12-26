package dev.vic41148.somn.feature.settings.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings

/** Store page for the Health Connect provider app, so the user can update it in place. */
internal fun healthConnectUpdateIntent(): Intent =
    Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=com.google.android.apps.healthdata"))

/** Fallback when no store app handles the update intent, for example on F-Droid installs. */
internal fun healthConnectAppDetailsIntent(): Intent =
    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:com.google.android.apps.healthdata"))
