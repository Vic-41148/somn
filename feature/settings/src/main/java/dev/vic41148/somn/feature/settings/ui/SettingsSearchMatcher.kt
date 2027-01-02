package dev.vic41148.somn.feature.settings.ui

import androidx.compose.runtime.Composable

/**
 * Bidirectional settings-search match: a keyword matches when it contains the
 * query ("lic" finds "license") or when the query contains the keyword
 * ("licenses" finds "license", "streaks" finds "streak"). The one-direction
 * version silently failed every natural query longer than its keyword.
 */
internal fun settingsKeywordMatches(keyword: String, query: String): Boolean {
    val needle = query.trim()
    if (needle.isEmpty()) return true
    if (keyword.isEmpty()) return false
    return keyword.contains(needle, ignoreCase = true) ||
        needle.contains(keyword, ignoreCase = true)
}

internal enum class SettingsCategoryId {
    PROFILE,
    SLEEP,
    TRACKING,
    ALARM,
    APPEARANCE,
    HEALTH,
    DATA,
    ABOUT;

    fun matches(
        query: String,
        isStandalone: Boolean,
        sectionVisible: (SettingsSectionId) -> Boolean = { true }
    ): Boolean = SettingsSectionId.entries.any { section ->
        section.category == this &&
            (!section.standaloneOnly || isStandalone) &&
            sectionVisible(section) &&
            section.matches(query)
    }
}

/**
 * Single typed registry for every Settings section across both `standalone` and
 * `store` flavors. Every `SettingSection` / dedicated `*Section` rendered in
 * `SettingsScreen.kt` must be wrapped in [SearchableSection] with an entry
 * here — enforced in CI by `SettingsSearchCoverageTest`.
 */
internal enum class SettingsSectionId(
    val category: SettingsCategoryId,
    val keywords: List<String>,
    val standaloneOnly: Boolean = false
) {
    PROFILE(
        category = SettingsCategoryId.PROFILE,
        keywords = listOf(
            "Profile", "personal profile", "profile", "date of birth", "birth date", "age",
            "biological sex", "sex", "life stage", "pregnant", "pregnancy", "menopause", "cycle",
            "ADHD", "ASD", "autism", "sensory-sensitive", "neurodivergent",
            "профиль", "дата рождения", "пол", "возраст", "стадия жизни",
            "беременность", "менопауза", "цикл", "СДВГ", "аутизм"
        )
    ),
    SLEEP_TARGET(
        category = SettingsCategoryId.SLEEP,
        keywords = listOf("Sleep Target", "target", "goal", "hours", "bedtime")
    ),
    OVERSLEEP(
        category = SettingsCategoryId.SLEEP,
        keywords = listOf("Oversleep Threshold", "oversleep", "target", "late", "past")
    ),
    SEASONAL(
        category = SettingsCategoryId.SLEEP,
        keywords = listOf("Seasonal Analysis", "seasonal", "season", "timezone", "hemisphere", "winter", "summer")
    ),
    WIND_DOWN(
        category = SettingsCategoryId.SLEEP,
        keywords = listOf(
            "Wind-Down Toolkit", "wind down", "wind-down", "toolkit",
            "breathing", "relax", "cognitive", "ADHD", "cooldown"
        )
    ),
    SENSOR_MODE(
        category = SettingsCategoryId.TRACKING,
        keywords = listOf(
            "Sensor Mode", "sensor", "sensor test", "test sensors",
            "accelerometer", "sonar", "tracking mode", "contactless", "pets"
        )
    ),
    PHONE_PLACEMENT(
        category = SettingsCategoryId.TRACKING,
        keywords = listOf(
            "Phone placement", "placement", "mattress", "pillow", "on pillow", "under pillow",
            "nightstand", "bed", "where", "location",
            "расположение", "матрас", "подушка", "тумбочка"
        )
    ),
    RECOVERY(
        category = SettingsCategoryId.TRACKING,
        keywords = listOf(
            "Recovery", "rest mode", "sick", "injured", "streak", "streaks", "scores",
            "show streaks and scores", "wind-down reminder", "reminder", "baseline", "gamification"
        )
    ),
    SNORE(
        category = SettingsCategoryId.TRACKING,
        keywords = listOf("Anti-Snore Nudge", "snore", "snoring", "vibrate on snoring", "nudge", "vibrate")
    ),
    SLEEP_TALK(
        category = SettingsCategoryId.TRACKING,
        keywords = listOf(
            "Sleep-Talk Recordings", "sleep talk", "recording", "recordings", "microphone", "mic",
            "audio", "sound", "sound clips", "save sound clips", "talk", "anomaly", "clip", "clips",
            "sensitivity", "dB", "retention", "delete"
        )
    ),
    CAPTCHA(
        category = SettingsCategoryId.ALARM,
        keywords = listOf("Alarm CAPTCHA", "captcha", "alarm", "dismiss", "task", "QR", "math", "camera")
    ),
    WAKE_VERIFY(
        category = SettingsCategoryId.ALARM,
        keywords = listOf("Wake-Up Verification", "wake", "verification", "awake", "confirm", "confirm you are awake", "alarm")
    ),
    SMART_WAKE(
        category = SettingsCategoryId.ALARM,
        keywords = listOf(
            "Smart Wake Sensitivity", "smart wake", "wake gently early", "sensitivity",
            "shake", "movement", "movement test", "rolling", "early wake", "gently",
            "умный будильник", "чувствительность"
        )
    ),
    APPEARANCE(
        category = SettingsCategoryId.APPEARANCE,
        keywords = listOf(
            "Appearance", "appearance", "interface", "theme", "dark", "light",
            "wallpaper", "match my wallpaper", "dynamic color", "home cards",
            "morning ready", "today", "this week", "weekly rhythm", "sleep debt",
            "wind down", "wind-down", "smart alarm", "diary", "diary mode",
            "эта неделя", "ритм недели", "дефицит сна", "подготовка ко сну", "умный будильник",
            "language", "english", "russian", "русский",
            "dock", "bubble", "navigation", "nav bar", "glide", "док", "пузырь", "навигация",
            "time format", "time", "clock", "format", "12-hour", "24-hour", "12h", "24h", "время", "формат"
        )
    ),
    HAPTICS(
        category = SettingsCategoryId.APPEARANCE,
        keywords = listOf("Haptics", "haptic", "haptic feedback", "vibration", "vibrate", "feedback", "intensity", "tap")
    ),
    HEALTH_CONNECT(
        category = SettingsCategoryId.HEALTH,
        keywords = listOf(
            "Health Connect", "health", "connect", "sync", "share",
            "free-running", "free running", "drift", "non-24",
            "caffeine", "nicotine", "smoker", "smoke", "contraception", "hormonal"
        )
    ),
    CYCLE(
        category = SettingsCategoryId.HEALTH,
        keywords = listOf("Cycle & hormones", "cycle", "hormone", "hormones", "menopause", "period", "check-in", "symptom")
    ),
    PRIVACY(
        category = SettingsCategoryId.DATA,
        keywords = listOf(
            "Privacy", "privacy", "screenshot", "screenshots", "screen capture",
            "sleep detail", "allow screenshots", "приватность", "снимки экрана", "скриншот"
        )
    ),
    EXPORT(
        category = SettingsCategoryId.DATA,
        keywords = listOf("Data Export & Backup", "export", "backup", "restore", "import", "CSV", "JSON", "recovery key")
    ),
    NAS(
        category = SettingsCategoryId.DATA,
        keywords = listOf("NAS Sync", "NAS", "enable NAS sync", "sync", "WebDAV", "server", "host", "self-hosted", "upload", "HTTPS", "password"),
        standaloneOnly = true
    ),
    DELETE_DATA(
        category = SettingsCategoryId.DATA,
        keywords = listOf("Delete Data", "delete", "erase", "wipe", "purge", "reset", "remove")
    ),
    ABOUT(
        category = SettingsCategoryId.ABOUT,
        keywords = listOf(
            "About", "about", "app lock", "lock", "lock somn on start", "biometric", "PIN",
            "license", "open source", "version", "crash", "crash log",
            "diagnostic", "diagnostics", "shadow", "log"
        )
    ),
    EXPERIMENTAL(
        category = SettingsCategoryId.ABOUT,
        keywords = listOf(
            "Experimental", "experimental", "beta", "YAMNet", "ML", "ML audio classification",
            "model", "audio classification", "download"
        ),
        standaloneOnly = true
    ),
    UPDATES(
        category = SettingsCategoryId.ABOUT,
        keywords = listOf("Updates", "update", "upgrade", "OTA", "new version", "download", "check"),
        standaloneOnly = true
    );

    fun matches(query: String): Boolean {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return true
        return keywords.any { keyword ->
            settingsKeywordMatches(keyword, trimmed) ||
                settingsKeywordMatches(russianSettingsText(keyword), trimmed)
        }
    }
}

internal fun anySettingsSectionMatches(
    query: String,
    isStandalone: Boolean,
    sectionVisible: (SettingsSectionId) -> Boolean = { true }
): Boolean = SettingsSectionId.entries.any { section ->
    (!section.standaloneOnly || isStandalone) &&
        sectionVisible(section) &&
        section.matches(query)
}

@Composable
internal fun SearchableSection(
    id: SettingsSectionId,
    query: String,
    extraCondition: Boolean = true,
    content: @Composable () -> Unit
) {
    if (extraCondition && id.matches(query)) {
        content()
    }
}
