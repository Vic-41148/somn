package dev.vic41148.somn.core.audio

import dev.vic41148.somn.core.domain.model.AudioEventType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure JVM tests - no TFLite, no device - for the label list and class-name mapping. */
class YamnetLabelsTest {

    @Test
    fun `class list has exactly 521 AudioSet classes`() {
        assertEquals(521, YamnetLabels.CLASS_NAMES.size)
    }

    @Test
    fun `class list is index-aligned with the bundled model's known classes`() {
        // Spot-check a handful of fixed indices against the label file embedded in
        // yamnet.tflite's own metadata - if these drift, the bundled model was swapped
        // for a different version and the mapping below is no longer valid.
        assertEquals("Speech", YamnetLabels.CLASS_NAMES[0])
        assertEquals("Snoring", YamnetLabels.CLASS_NAMES[38])
        assertEquals("Cough", YamnetLabels.CLASS_NAMES[42])
        assertEquals("Breathing", YamnetLabels.CLASS_NAMES[36])
    }

    @Test
    fun `snoring and snort map to SNORE`() {
        assertEquals(AudioEventType.SNORE, YamnetLabels.classNameToAudioEventType("Snoring"))
        assertEquals(AudioEventType.SNORE, YamnetLabels.classNameToAudioEventType("Snort"))
    }

    @Test
    fun `cough and throat clearing map to COUGH`() {
        assertEquals(AudioEventType.COUGH, YamnetLabels.classNameToAudioEventType("Cough"))
        assertEquals(AudioEventType.COUGH, YamnetLabels.classNameToAudioEventType("Throat clearing"))
    }

    @Test
    fun `speech-family classes map to TALK`() {
        assertEquals(AudioEventType.TALK, YamnetLabels.classNameToAudioEventType("Speech"))
        assertEquals(AudioEventType.TALK, YamnetLabels.classNameToAudioEventType("Conversation"))
        assertEquals(AudioEventType.TALK, YamnetLabels.classNameToAudioEventType("Whispering"))
        assertEquals(AudioEventType.TALK, YamnetLabels.classNameToAudioEventType("Child speech, kid speaking"))
    }

    @Test
    fun `gasp and wheeze map to ANOMALY rather than being dropped`() {
        assertEquals(AudioEventType.ANOMALY, YamnetLabels.classNameToAudioEventType("Gasp"))
        assertEquals(AudioEventType.ANOMALY, YamnetLabels.classNameToAudioEventType("Wheeze"))
    }

    @Test
    fun `sneeze breathing movement ambient and device noise map to their 9-class types`() {
        assertEquals(AudioEventType.SNEEZE, YamnetLabels.classNameToAudioEventType("Sneeze"))

        assertEquals(AudioEventType.BREATHING, YamnetLabels.classNameToAudioEventType("Breathing"))
        assertEquals(AudioEventType.BREATHING, YamnetLabels.classNameToAudioEventType("Pant"))
        assertEquals(AudioEventType.BREATHING, YamnetLabels.classNameToAudioEventType("Sigh"))

        assertEquals(AudioEventType.MOVEMENT, YamnetLabels.classNameToAudioEventType("Walk, footsteps"))
        assertEquals(AudioEventType.MOVEMENT, YamnetLabels.classNameToAudioEventType("Rustle"))

        assertEquals(AudioEventType.AMBIENT, YamnetLabels.classNameToAudioEventType("Music"))
        assertEquals(AudioEventType.AMBIENT, YamnetLabels.classNameToAudioEventType("Rain"))
        assertEquals(AudioEventType.AMBIENT, YamnetLabels.classNameToAudioEventType("Dog"))

        assertEquals(AudioEventType.DEVICE_NOISE, YamnetLabels.classNameToAudioEventType("Mechanical fan"))
        assertEquals(AudioEventType.DEVICE_NOISE, YamnetLabels.classNameToAudioEventType("Air conditioning"))
        assertEquals(AudioEventType.DEVICE_NOISE, YamnetLabels.classNameToAudioEventType("White noise"))
        assertEquals(AudioEventType.DEVICE_NOISE, YamnetLabels.classNameToAudioEventType("Hum"))
    }

    @Test
    fun `unrelated classes return null rather than a guessed type`() {
        assertNull(YamnetLabels.classNameToAudioEventType("Guitar"))
        assertNull(YamnetLabels.classNameToAudioEventType("Silence"))
    }

    @Test
    fun `aggregateWindowScores returns null on empty input`() {
        assertNull(YamnetLabels.aggregateWindowScores(emptyList()))
    }

    @Test
    fun `aggregateWindowScores picks highest mean-of-max without summing sigmoids`() {
        val snoreIdx = YamnetLabels.CLASS_NAMES.indexOf("Snoring")
        val coughIdx = YamnetLabels.CLASS_NAMES.indexOf("Cough")

        val w1 = FloatArray(YamnetLabels.CLASS_NAMES.size).apply {
            this[snoreIdx] = 0.8f
            this[coughIdx] = 0.2f
        }
        val w2 = FloatArray(YamnetLabels.CLASS_NAMES.size).apply {
            this[snoreIdx] = 0.6f
            this[coughIdx] = 0.9f
        }
        // Snoring: mean=0.7, max=0.8 -> combined=0.75
        // Cough:   mean=0.55, max=0.9 -> combined=0.725
        val result = YamnetLabels.aggregateWindowScores(listOf(w1, w2))!!
        assertEquals(AudioEventType.SNORE, result.type)
        assertEquals("Snoring", result.rawLabel)
        assertEquals(0.8f, result.confidence, 0.0001f)
        assertEquals(0.8f, result.snoreProbability, 0.0001f)
    }

    private fun windowScores(vararg entries: Pair<String, Float>): FloatArray {
        val scores = FloatArray(YamnetLabels.CLASS_NAMES.size)
        entries.forEach { (name, value) -> scores[YamnetLabels.CLASS_NAMES.indexOf(name)] = value }
        return scores
    }

    @Test
    fun `one speech window inside a snore dominated event sets the speech veto`() {
        // ~10s event: nine snore windows and one ~1s speech burst. Snore wins the
        // top label, but the direct speech score must still veto the clip.
        val snoreWindow = windowScores("Snoring" to 0.9f, "Speech" to 0.05f)
        val speechWindow = windowScores("Snoring" to 0.1f, "Speech" to 0.95f)
        val windows = List(9) { snoreWindow } + speechWindow

        val result = YamnetLabels.aggregateWindowScores(windows)!!

        assertEquals(AudioEventType.SNORE, result.type)
        assertEquals("Snoring", result.rawLabel)
        assertEquals(0.9f, result.snoreProbability, 0.0001f)
        assertEquals(0.95f, result.maxSpeechFamilyProbability, 0.0001f)
        assertTrue(result.hasSpeechVeto)
    }

    @Test
    fun `one speech window inside an ambient dominated event sets the speech veto`() {
        val ambientWindow = windowScores("Music" to 0.9f, "Speech" to 0.05f)
        val speechWindow = windowScores("Music" to 0.1f, "Conversation" to 0.9f)
        val windows = List(9) { ambientWindow } + speechWindow

        val result = YamnetLabels.aggregateWindowScores(windows)!!

        assertEquals(AudioEventType.AMBIENT, result.type)
        assertEquals(0.9f, result.maxSpeechFamilyProbability, 0.0001f)
        assertTrue(result.hasSpeechVeto)
    }

    @Test
    fun `every speech family class drives the max speech probability`() {
        val speechClasses = listOf(
            "Speech", "Conversation", "Narration, monologue",
            "Child speech, kid speaking", "Whispering", "Babbling"
        )
        speechClasses.forEach { className ->
            val result = YamnetLabels.aggregateWindowScores(
                listOf(windowScores(className to 0.85f))
            )!!
            assertEquals("$className must drive the speech veto", 0.85f, result.maxSpeechFamilyProbability, 0.0001f)
            assertTrue("$className must trigger the veto", result.hasSpeechVeto)
        }
    }

    @Test
    fun `speech veto threshold is 0_70 and the boundary is inclusive`() {
        assertEquals(0.70f, YamnetLabels.SPEECH_VETO_THRESHOLD, 0.0f)
        assertEquals(
            YamnetLabels.SPEECH_VETO_THRESHOLD,
            AudioEventClassifier.SPEECH_VETO_THRESHOLD,
            0.0f
        )

        val atThreshold = YamnetLabels.aggregateWindowScores(
            listOf(windowScores("Speech" to YamnetLabels.SPEECH_VETO_THRESHOLD))
        )!!
        assertTrue(atThreshold.hasSpeechVeto)

        val belowThreshold = YamnetLabels.aggregateWindowScores(
            listOf(windowScores("Speech" to 0.69f))
        )!!
        assertEquals(0.69f, belowThreshold.maxSpeechFamilyProbability, 0.0001f)
        assertFalse(belowThreshold.hasSpeechVeto)
    }

    @Test
    fun `speech free windows leave the max speech probability at zero`() {
        val result = YamnetLabels.aggregateWindowScores(
            listOf(windowScores("Snoring" to 0.9f), windowScores("Snoring" to 0.8f))
        )!!

        assertEquals(0f, result.maxSpeechFamilyProbability, 0.0001f)
        assertFalse(result.hasSpeechVeto)
    }

    @Test
    fun `all 31 windows of a 30 second event contribute to the speech maximum`() {
        // Speech only in the final window: an aggregate that never saw the tail of
        // the event would report a speech probability of zero.
        val windows = List(31) { index ->
            if (index == 30) {
                windowScores("Snoring" to 0.1f, "Speech" to 0.88f)
            } else {
                windowScores("Snoring" to 0.9f, "Speech" to 0.05f)
            }
        }

        val result = YamnetLabels.aggregateWindowScores(windows)!!

        assertEquals(31, windows.size)
        assertEquals(0.88f, result.maxSpeechFamilyProbability, 0.0001f)
        assertTrue(result.hasSpeechVeto)
    }
}
