package dev.vic41148.somn.core.data.backup

import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 4.11: confirms the standalone channel keeps network features enabled while
 * store overrides [ChannelNetworkPolicy] to false and binds NoOpNasClient.
 */
class ChannelNetworkPolicyStandaloneTest {

    @Test
    fun standaloneEnablesNetworkFeatures() {
        assertTrue(ChannelNetworkPolicy.NETWORK_ENABLED)
    }
}
