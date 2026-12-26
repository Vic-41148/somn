package dev.vic41148.somn.core.audio

import dev.vic41148.somn.core.domain.model.AudioEventType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
}
