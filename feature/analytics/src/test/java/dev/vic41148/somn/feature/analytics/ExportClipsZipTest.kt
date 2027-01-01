package dev.vic41148.somn.feature.analytics

import com.google.common.truth.Truth.assertThat
import dev.vic41148.somn.core.domain.model.AudioEvent
import dev.vic41148.somn.core.domain.model.AudioEventType
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream

class ExportClipsZipTest {

    @Test
    fun writeClipsZip_writesChronologicalWavsAndManifest() {
        val late = AudioEvent(
            id = 2L,
            sessionId = 1L,
            timestampMillis = 2_000L,
            durationSeconds = 4,
            type = AudioEventType.BREATHING,
            intensityDecibels = 42,
            clipPath = "/clips/late.wav.enc",
            excludedFromStats = true,
            rawLabel = "Narration, monologue",
            confidence = 0.725f,
            snoreProbability = 0.125f
        )
        val early = AudioEvent(
            id = 1L,
            sessionId = 1L,
            timestampMillis = 1_000L,
            durationSeconds = 7,
            type = AudioEventType.SNORE,
            intensityDecibels = 58,
            clipPath = "/clips/early.wav.enc",
            excludedFromStats = false
        )
        val noClip = AudioEvent(
            id = 3L,
            sessionId = 1L,
            timestampMillis = 1_500L,
            durationSeconds = 2,
            type = AudioEventType.AMBIENT,
            intensityDecibels = 35,
            clipPath = null
        )
        val data = mapOf(
            "/clips/early.wav.enc" to byteArrayOf(1, 2, 3),
            "/clips/late.wav.enc" to byteArrayOf(4, 5, 6, 7)
        )
        val out = ByteArrayOutputStream()
        val count = writeClipsZip(listOf(late, noClip, early), { data.getValue(it) }, out)

        assertThat(count).isEqualTo(2)
        val entries = linkedMapOf<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(out.toByteArray())).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                entries[entry.name] = zip.readBytes()
                zip.closeEntry()
            }
        }
        assertThat(entries.keys).containsExactly(
            "001_snore_1000_7s_58dB.wav",
            "002_breathing_2000_4s_42dB.wav",
            "manifest.csv"
        ).inOrder()
        assertThat(entries["001_snore_1000_7s_58dB.wav"]).isEqualTo(byteArrayOf(1, 2, 3))
        assertThat(entries["002_breathing_2000_4s_42dB.wav"]).isEqualTo(byteArrayOf(4, 5, 6, 7))
        val manifest = entries.getValue("manifest.csv").toString(Charsets.UTF_8)
        assertThat(manifest).contains(
            "filename,event_id,type,timestamp_ms,duration_s,intensity_db,excluded_from_stats," +
                "raw_label,confidence,snore_probability"
        )
        assertThat(manifest).contains("001_snore_1000_7s_58dB.wav,1,SNORE,1000,7,58,false,,,")
        assertThat(manifest).contains(
            "002_breathing_2000_4s_42dB.wav,2,BREATHING,2000,4,42,true,\"Narration, monologue\",0.7250,0.1250"
        )
    }

    @Test
    fun writeClipsZip_skipsUnreadableClipsAndReturnsZeroWhenNoneReadable() {
        val e1 = AudioEvent(
            id = 10L,
            sessionId = 1L,
            timestampMillis = 100L,
            durationSeconds = 3,
            type = AudioEventType.SNORE,
            intensityDecibels = 50,
            clipPath = "/bad.wav.enc"
        )
        val e2 = AudioEvent(
            id = 11L,
            sessionId = 1L,
            timestampMillis = 200L,
            durationSeconds = 5,
            type = AudioEventType.TALK,
            intensityDecibels = 55,
            clipPath = "/good.wav.enc"
        )

        val partialOut = ByteArrayOutputStream()
        val partialCount = writeClipsZip(
            listOf(e1, e2),
            { path -> if (path == "/bad.wav.enc") error("corrupt") else byteArrayOf(9, 9) },
            partialOut
        )
        assertThat(partialCount).isEqualTo(1)

        val noneOut = ByteArrayOutputStream()
        val noneCount = writeClipsZip(listOf(e1), { error("corrupt") }, noneOut)
        assertThat(noneCount).isEqualTo(0)
    }
}
