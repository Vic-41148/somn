package dev.vic41148.somn.core.data.backup

/**
 * Channel-level network policy: standalone builds allow opt-in NAS sync and
 * checksum-pinned runtime model downloads; store builds override this to false.
 */
object ChannelNetworkPolicy {
    const val NETWORK_ENABLED: Boolean = true
}
