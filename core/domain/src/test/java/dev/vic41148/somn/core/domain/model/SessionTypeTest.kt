package dev.vic41148.somn.core.domain.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class SessionTypeTest {

    @Test
    fun sleepKinds_containsTrackedAndManualKindsInOrderAndExcludesDiary() {
        assertThat(SessionType.sleepKinds).containsExactly(
            SessionType.MAIN_SLEEP,
            SessionType.NAP,
            SessionType.COMMUTE,
            SessionType.SHIFT
        ).inOrder()
        assertThat(SessionType.sleepKinds).doesNotContain(SessionType.DIARY)
    }

    @Test
    fun entries_retainsDiaryForBackwardsCompatibilityAndHistoryFiltering() {
        assertThat(SessionType.entries).contains(SessionType.DIARY)
    }
}
