package dev.vic41148.somn.core.data.release

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.io.File

/**
 * F-S6: a tagged release must run the unit suites and the backup/restore
 * instrumented suite before anything is signed or published. The test job holds
 * no signing secrets; the release job (keystore, signing, publishing) is gated
 * on it with `needs`.
 */
class ReleaseWorkflowGateTest {

    private fun releaseYaml(): String {
        var dir: File? = File(System.getProperty("user.dir"))
        while (dir != null) {
            val candidate = File(dir, ".github/workflows/release.yml")
            if (candidate.exists()) return candidate.readText()
            dir = dir.parentFile
        }
        throw AssertionError("release.yml not found walking up from ${System.getProperty("user.dir")}")
    }

    @Test
    fun releaseJobIsGatedOnTheTestJob() {
        val yaml = releaseYaml()

        assertThat(yaml).contains("\n  test:\n")
        assertThat(yaml).contains("    needs: test")
    }

    @Test
    fun testJobRunsUnitAndBackupInstrumentedSuitesWithoutSigningSecrets() {
        val yaml = releaseYaml()
        val testJob = yaml.substringAfter("\n  test:\n").substringBefore("\n  release:")

        assertThat(testJob).contains("testStandaloneDebugUnitTest")
        assertThat(testJob).contains("testDebugUnitTest")
        assertThat(testJob).contains(":core:data:connectedStandaloneDebugAndroidTest")
        assertThat(testJob).contains(":app:connectedStandaloneDebugAndroidTest")
        assertThat(testJob).doesNotContain("SIGNING_KEY")
    }
}
