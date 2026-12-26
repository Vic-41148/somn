package dev.vic41148.somn.core.domain.model

/**
 * Where the phone rests during overnight tracking. Adjusts accelerometer
 * movement scaling for damped surfaces without touching stored raw values.
 */
enum class PhonePlacement(val restFloorScale: Float) {
    MATTRESS(1.0f),
    ON_PILLOW(0.65f),
    UNDER_PILLOW(0.55f),
    NIGHTSTAND(1.0f);

    companion object {
        fun valueOfSafe(name: String?): PhonePlacement =
            entries.firstOrNull { it.name == name } ?: MATTRESS
    }
}
