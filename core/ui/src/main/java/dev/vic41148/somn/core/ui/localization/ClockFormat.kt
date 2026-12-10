package dev.vic41148.somn.core.ui.localization

import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Formats a clock time using the app language. Stored alarm values remain 24-hour integers. */
fun formatClock(hour: Int, minute: Int, locale: Locale): String {
    val pattern = if (locale.language == "ru") "HH:mm" else "h:mm a"
    return LocalTime.of(hour, minute).format(DateTimeFormatter.ofPattern(pattern, locale))
}
