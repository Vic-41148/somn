package dev.vic41148.somn.core.domain.model

/**
 * User clock-format preference. SYSTEM follows the legacy rule (24-hour for
 * Russian, otherwise the OS 12/24-hour setting); the other two pin the format.
 * Stored alarm values always remain 24-hour integers - this is presentation only.
 */
enum class TimeFormatPreference {
    SYSTEM,
    TWELVE_HOUR,
    TWENTY_FOUR_HOUR
}
