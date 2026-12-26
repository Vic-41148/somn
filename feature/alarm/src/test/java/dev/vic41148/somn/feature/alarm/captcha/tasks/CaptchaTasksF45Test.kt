package dev.vic41148.somn.feature.alarm.captcha.tasks

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class CaptchaTasksF45Test {

    private fun alarmRoot(): File {
        var dir: File? = File(System.getProperty("user.dir"))
        while (dir != null) {
            if (File(dir, "feature/alarm/src/main").exists()) return dir
            dir = dir.parentFile
        }
        error("Could not locate repo root from ${System.getProperty("user.dir")}")
    }

    @Test
    fun evaluateMathInput_acceptsWhitespaceTrimmedAnswersAndRejectsInvalid() {
        assertTrue(MathCaptchaTask.evaluateMathInput("42", 42))
        assertTrue(MathCaptchaTask.evaluateMathInput("  42 \n", 42))
        assertFalse(MathCaptchaTask.evaluateMathInput("41", 42))
        assertFalse(MathCaptchaTask.evaluateMathInput("", 42))
    }

    @Test
    fun mathIsSingleLineAndQrPreviewHasBoundedHeightSoDismissRemainsVisible() {
        val root = alarmRoot()
        val mathSrc = File(
            root,
            "feature/alarm/src/main/java/dev/vic41148/somn/feature/alarm/captcha/tasks/MathCaptchaTask.kt"
        ).readText()
        assertTrue("MathCaptchaTask OutlinedTextField must set singleLine = true", mathSrc.contains("singleLine = true"))

        val qrSrc = File(
            root,
            "feature/alarm/src/main/java/dev/vic41148/somn/feature/alarm/captcha/tasks/QRCodeCaptchaTask.kt"
        ).readText()
        assertTrue("QRCodeCaptchaTask preview Box must have bounded heightIn", qrSrc.contains("heightIn(max = 260.dp)"))
        assertTrue("QRCodeCaptchaTask must marshal completion to mainExecutor", qrSrc.contains("mainExecutor.execute"))
        val topBoxSegment = qrSrc.substringAfter("val cameraProviderRef").substringBefore("AndroidView")
        assertFalse("QRCodeCaptchaTask container Box must not use unconstrained fillMaxSize()", topBoxSegment.contains("fillMaxSize()"))
    }
}
