package dev.vic41148.somn.core.data.backup

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class NasRemotePathsTest {

    @Test
    fun `sealed clip gets exactly one enc suffix`() {
        assertThat(NasRemotePaths.clip(7, "talk_7_123.wav.enc"))
            .isEqualTo("clips/7/talk_7_123.wav.enc")
    }

    @Test
    fun `unsealed clip gets an enc suffix`() {
        assertThat(NasRemotePaths.clip(7, "talk_7_123.wav"))
            .isEqualTo("clips/7/talk_7_123.wav.enc")
    }

    @Test
    fun `session id and file name are preserved`() {
        assertThat(NasRemotePaths.clip(42, "snore_42_999.wav.enc"))
            .isEqualTo("clips/42/snore_42_999.wav.enc")
    }
}
