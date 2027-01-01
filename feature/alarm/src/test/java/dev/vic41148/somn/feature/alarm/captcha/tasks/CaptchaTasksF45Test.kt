package dev.vic41148.somn.feature.alarm.captcha.tasks

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptchaTasksF45Test {

    @Test
    fun evaluateMathInput_acceptsWhitespaceTrimmedAnswersAndRejectsInvalid() {
        assertTrue(MathCaptchaTask.evaluateMathInput("42", 42))
        assertTrue(MathCaptchaTask.evaluateMathInput("  42 \n", 42))
        assertFalse(MathCaptchaTask.evaluateMathInput("41", 42))
        assertFalse(MathCaptchaTask.evaluateMathInput("", 42))
    }
}
