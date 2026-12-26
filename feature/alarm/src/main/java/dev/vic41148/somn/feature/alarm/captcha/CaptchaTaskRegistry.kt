package dev.vic41148.somn.feature.alarm.captcha

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.nfc.NfcAdapter
import androidx.core.content.ContextCompat
import dev.vic41148.somn.feature.alarm.captcha.tasks.*
import java.util.Locale

object CaptchaTaskRegistry {
    private val allTasks = mutableMapOf<String, CaptchaTask>()

    init {
        register(MathCaptchaTask())
        register(ShakeCaptchaTask())
        register(SequenceCaptchaTask())
        register(QRCodeCaptchaTask())
        // NFC captchas only make sense on devices that can read tags. The code
        // registers the task unconditionally. getAvailableTasks() filters it by
        // PackageManager.FEATURE_NFC and resolveTask() falls back to the global
        // preference (or math) when NFC is not usable (no hardware, or the radio
        // itself is off). A captcha the user can never solve must not lock them
        // out of dismissing their own alarm.
        register(NFCCaptchaTask())
    }

    private fun register(task: CaptchaTask) {
        allTasks[task.id] = task
    }

    fun getTask(id: String): CaptchaTask? = allTasks[id]

    /**
     * Resolves the captcha task that gates a firing alarm's dismissal.
     *
     * The per-alarm [CaptchaType] (received via [AlarmService.currentCaptchaType], from
     * `Alarm.captchaType`) wins when it names a real task. `NONE` (or an unmappable value) falls
     * back to the global Settings preference so both layers keep working together. A QR task is
     * swapped for math when no QR value has been configured, an unsettable captcha must never
     * lock the user out of dismissing their own alarm.
     *
     * Shared by [dev.vic41148.somn.feature.alarm.ui.AlarmActivity] and the in-app firing screen so
     * the two surfaces can never drift apart on which captcha applies.
     *
     * [nfcAvailable] is whether an NFC captcha can actually be solved right now: the
     * device has NFC hardware (`[PackageManager.FEATURE_NFC]`) AND the radio is on
     * (`NfcAdapter.isEnabled`). An NFC captcha on a device that cannot read tags — no
     * hardware, or hardware with NFC turned off — can never be solved, so it falls back
     * to the global preference (and to math if that is itself the NFC task).
     *
     * [qrCameraAvailable] is whether the camera permission is currently granted. A QR
     * captcha with no configured value, or with the permission denied, can never be
     * scanned and falls back to math.
     *
     * Both fallbacks are checked on the *final* task: the NFC fallback can land on a QR
     * task, and that QR task must still fall back to math when it is itself unsolvable.
     * An unsettable captcha must never lock the user out of dismissing their own alarm.
     */
    fun resolveTask(
        perAlarmType: String,
        globalTaskId: String,
        qrCodeValue: String?,
        nfcAvailable: Boolean = true,
        qrCameraAvailable: Boolean = true
    ): CaptchaTask? {
        val taskId = when (perAlarmType.uppercase(Locale.ROOT)) {
            "MATH" -> "math"
            "SHAKE" -> "shake"
            "QR_SCAN" -> "qrcode"
            "NFC" -> "nfc"
            else -> globalTaskId
        }
        var task = getTask(taskId)
        if (task?.id == "nfc" && !nfcAvailable) {
            task = if (globalTaskId != "nfc") getTask(globalTaskId) else getTask("math")
        }
        if (task?.id == "qrcode" && !qrUsable(qrCodeValue, qrCameraAvailable)) {
            task = getTask("math")
        }
        task?.reset()
        return task
    }

    /**
     * Whether an NFC captcha can be solved given the hardware feature and the radio
     * state. `FEATURE_NFC` alone is not enough: a phone with NFC hardware but the
     * radio turned off can never deliver a tag, so its NFC captcha is unsolvable.
     */
    fun nfcUsable(hasNfcFeature: Boolean, nfcEnabled: Boolean): Boolean =
        hasNfcFeature && nfcEnabled

    /** Whether an NFC captcha can be solved on this device right now. */
    fun isNfcUsable(context: Context): Boolean = nfcUsable(
        hasNfcFeature = context.packageManager.hasSystemFeature(PackageManager.FEATURE_NFC),
        nfcEnabled = NfcAdapter.getDefaultAdapter(context)?.isEnabled == true
    )

    /**
     * Whether a QR captcha can be solved: a value is configured to match, and the
     * camera permission is granted so the scanner can actually run.
     */
    fun qrUsable(qrCodeValue: String?, cameraPermissionGranted: Boolean): Boolean =
        qrCodeValue != null && cameraPermissionGranted

    /** How often the NFC task re-checks the radio while ringing (see below). */
    const val NFC_STATE_POLL_MS: Long = 1000L

    /**
     * While-ringing latch decision for the NFC task: with the radio off a tag
     * tap can never be delivered, so latch to math for this episode. Device
     * repro showed trusting the adapter-state broadcast receiver alone was not
     * enough (the prompt stayed locked with NFC off), so the NFC task also
     * polls this while ringing and re-checks the adapter directly.
     */
    fun nfcLatchToMathRequired(nfcEnabled: Boolean): Boolean = !nfcEnabled

    /** Whether the camera permission needed by a QR captcha is currently granted. */
    fun isQrCameraAvailable(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED

    /**
     * Returns list of available tasks for the current device.
     */
    fun getAvailableTasks(context: Context): List<CaptchaTask> {
        return allTasks.values.filter { task ->
            if (task.id == "nfc") {
                context.packageManager.hasSystemFeature(PackageManager.FEATURE_NFC)
            } else {
                true
            }
        }
    }
}
