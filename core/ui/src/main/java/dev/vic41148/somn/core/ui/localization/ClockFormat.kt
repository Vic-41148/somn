package dev.vic41148.somn.core.ui.localization

import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Resolves the user's time-format preference to a concrete 24-hour decision.
 * SYSTEM keeps the legacy rule: Russian is always 24-hour, everything else
 * follows the OS 12/24-hour setting (the same rule the alarm picker used).
 */
fun resolve24h(
    pref: dev.vic41148.somn.core.domain.model.TimeFormatPreference,
    locale: Locale,
    systemIs24Hour: Boolean
): Boolean = when (pref) {
    dev.vic41148.somn.core.domain.model.TimeFormatPreference.TWELVE_HOUR -> false
    dev.vic41148.somn.core.domain.model.TimeFormatPreference.TWENTY_FOUR_HOUR -> true
    dev.vic41148.somn.core.domain.model.TimeFormatPreference.SYSTEM ->
        locale.language == "ru" || systemIs24Hour
}

/**
 * Formats a clock time using the app language. Stored alarm values remain 24-hour integers.
 * [use24h] null keeps the legacy locale rule (Russian 24-hour, others 12-hour);
 * pass a resolved value from [resolve24h] to honor the user's preference.
 */
fun formatClock(hour: Int, minute: Int, locale: Locale, use24h: Boolean? = null): String {
    val pattern = when (use24h) {
        true -> "HH:mm"
        false -> "h:mm a"
        null -> if (locale.language == "ru") "HH:mm" else "h:mm a"
    }
    return LocalTime.of(hour, minute).format(DateTimeFormatter.ofPattern(pattern, locale))
}
