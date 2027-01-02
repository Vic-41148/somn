package dev.vic41148.somn.core.domain.model

/**
 * What kind of sleep/rest session was tracked.
 *
 * Primary nights ([MAIN_SLEEP], [DIARY] and [SHIFT]) feed nightly consistency,
 * streak, debt and weekly aggregates; naps and commute sleep are tracked and
 * scored individually but excluded from those aggregates so they do not dilute
 * or distort them.
 */
enum class SessionType(val displayName: String) {
    MAIN_SLEEP("Main Sleep"),
    NAP("Nap"),
    COMMUTE("Commute"),
    SHIFT("Shift Work"),

    /** 4.8: user-tapped diary block with a morning form - no epochs, no audio. */
    DIARY("Diary");

    companion object {
        /** Sleep kinds selectable for tracked or manual sleep sessions (excludes [COMMUTE] and [DIARY]). */
        val sleepKinds: List<SessionType> = listOf(MAIN_SLEEP, NAP, SHIFT)
    }

    /** True when this session type uses overnight scoring (excludes short rest like NAP/COMMUTE). */
    fun isOvernightScored(): Boolean = this != NAP && this != COMMUTE
}
