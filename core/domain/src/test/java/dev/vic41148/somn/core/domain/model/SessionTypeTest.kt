package dev.vic41148.somn.core.domain.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class SessionTypeTest {

    @Test
    fun sleepKinds_containsSelectableKindsInOrderAndExcludesCommuteAndDiary() {
        assertThat(SessionType.sleepKinds).containsExactly(
            SessionType.MAIN_SLEEP,
            SessionType.NAP,
            SessionType.SHIFT
        ).inOrder()
        assertThat(SessionType.sleepKinds).doesNotContain(SessionType.DIARY)
        assertThat(SessionType.sleepKinds).doesNotContain(SessionType.COMMUTE)
    }

    @Test
    fun entries_retainsCommuteAndDiaryForBackwardsCompatibilityAndHistoryFiltering() {
        assertThat(SessionType.entries).containsAtLeast(SessionType.DIARY, SessionType.COMMUTE)
    }

    @Test
    fun isOvernightScored_excludesNapAndCommuteOnly() {
        assertThat(SessionType.MAIN_SLEEP.isOvernightScored()).isTrue()
        assertThat(SessionType.SHIFT.isOvernightScored()).isTrue()
        assertThat(SessionType.DIARY.isOvernightScored()).isTrue()
        assertThat(SessionType.NAP.isOvernightScored()).isFalse()
        assertThat(SessionType.COMMUTE.isOvernightScored()).isFalse()
    }
}
