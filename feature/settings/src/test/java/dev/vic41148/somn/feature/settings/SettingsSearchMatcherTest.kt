package dev.vic41148.somn.feature.settings

import com.google.common.truth.Truth.assertThat
import dev.vic41148.somn.feature.settings.ui.settingsKeywordMatches
import org.junit.Test

class SettingsSearchMatcherTest {

    @Test
    fun `query longer than keyword still matches`() {
        assertThat(settingsKeywordMatches("license", "licenses")).isTrue()
        assertThat(settingsKeywordMatches("streak", "streaks")).isTrue()
    }

    @Test
    fun `query shorter than keyword matches`() {
        assertThat(settingsKeywordMatches("license", "lic")).isTrue()
        assertThat(settingsKeywordMatches("license", "license")).isTrue()
    }

    @Test
    fun `blank query matches everything`() {
        assertThat(settingsKeywordMatches("license", "")).isTrue()
        assertThat(settingsKeywordMatches("license", "   ")).isTrue()
    }

    @Test
    fun `unrelated query does not match`() {
        assertThat(settingsKeywordMatches("license", "weather")).isFalse()
        assertThat(settingsKeywordMatches("", "license")).isFalse()
    }

    @Test
    fun `russian keyword matches longer russian query`() {
        assertThat(settingsKeywordMatches("лицензия", "лицензия бесплатно")).isTrue()
        assertThat(settingsKeywordMatches("лицензия", "лицензи")).isTrue()
    }
}
