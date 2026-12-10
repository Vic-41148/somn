package dev.vic41148.somn.core.ui.localization

import android.content.Context
import android.content.res.Configuration
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.ContextCompat

/**
 * Gives background work, notifications and widgets resources in the user's app language.
 *
 * AppCompatActivity applies the selected locale automatically. Components built from a plain
 * application context need this explicit configuration on Android 12L and earlier.
 */
fun Context.withAppLocale(): Context {
    val locale = AppCompatDelegate.getApplicationLocales()[0] ?: return ContextCompat.getContextForLanguage(this)
    val configuration = Configuration(resources.configuration).apply { setLocale(locale) }
    return createConfigurationContext(configuration)
}
