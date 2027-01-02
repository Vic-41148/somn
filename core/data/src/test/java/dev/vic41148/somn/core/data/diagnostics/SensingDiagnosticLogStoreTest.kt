package dev.vic41148.somn.core.data.diagnostics

import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class SensingDiagnosticLogStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `append, readAll, and deleteAll persist escaped JSONL and redact paths`() {
        val dir = File(tempFolder.root, "diag")
        assertThat(SensingDiagnosticLogStore.hasLogsInDir(dir)).isFalse()
        assertThat(SensingDiagnosticLogStore.readAllFromDir(dir)).isNull()

        SensingDiagnosticLogStore.appendToDir(
            dir = dir,
            sessionId = 42L,
            eventType = "session_start",
            fields = mapOf(
                "audio_source" to "UNPROCESSED",
                "ratio" to 10.63f,
                "nan_val" to Float.NaN,
                "path" to "/data/user/0/dev.vic41148.somn/files/clip.wav",
                "note" to "line1\n\"quoted\"",
                "buckets" to listOf(10, 2, 0)
            ),
            nowMillis = 1_700_000_000_000L
        )
        assertThat(SensingDiagnosticLogStore.hasLogsInDir(dir)).isTrue()
        val content = SensingDiagnosticLogStore.readAllFromDir(dir)!!
        assertThat(content).contains("\"session_id\":42")
        assertThat(content).contains("\"event\":\"session_start\"")
        assertThat(content).contains("\"audio_source\":\"UNPROCESSED\"")
        assertThat(content).contains("\"nan_val\":null")
        assertThat(content).contains("\"/data/<app>\"")
        assertThat(content).doesNotContain("clip.wav")
        assertThat(content).contains("\\\"quoted\\\"")
        assertThat(content).contains("\"buckets\":[10,2,0]")

        assertThat(SensingDiagnosticLogStore.deleteAllInDir(dir)).isTrue()
        assertThat(SensingDiagnosticLogStore.hasLogsInDir(dir)).isFalse()
        assertThat(SensingDiagnosticLogStore.readAllFromDir(dir)).isNull()
    }

    @Test
    fun `old files are pruned past MAX_FILES`() {
        val dir = File(tempFolder.root, "diag-rotate")
        val dayMs = 86_400_000L
        repeat(SensingDiagnosticLogStore.MAX_FILES + 4) { dayIdx ->
            SensingDiagnosticLogStore.appendToDir(
                dir = dir,
                sessionId = dayIdx.toLong(),
                eventType = "shadow_final",
                fields = mapOf("day" to dayIdx),
                nowMillis = 1_700_000_000_000L + dayIdx * dayMs
            )
        }
        val remaining = dir.listFiles()?.filter { it.name.endsWith(".jsonl") } ?: emptyList()
        assertThat(remaining.size).isAtMost(SensingDiagnosticLogStore.MAX_FILES)
    }
}
