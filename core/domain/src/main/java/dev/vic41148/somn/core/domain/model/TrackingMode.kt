package dev.vic41148.somn.core.domain.model

/**
 * F-30 / 3.3: Sonar stays hidden until overnight hardware calibration is done.
 * While this is false, every entry point (preference read/write, service start)
 * forces [TrackingMode.ACCELEROMETER], so the app can never secretly run Sonar
 * behind a Settings screen that says "Accelerometer". Flip to true only together
 * with restoring the Settings picker.
 */
const val SONAR_FEATURE_ENABLED: Boolean = false

/**
 * Determines which movement sensor is used as primary input for sleep stage classification.
 */
enum class TrackingMode {
    /** Phone accelerometer, requires phone on bed. Low battery usage. */
    ACCELEROMETER,
    /** Ultrasonic sonar, contactless, phone on nightstand. Higher battery usage. Beta. */
    SONAR
}
