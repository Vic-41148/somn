package dev.vic41148.somn.core.data.backup

/**
 * Channel-level network policy: store builds are strictly offline (no INTERNET
 * permission, no NAS sync, no runtime model downloads).
 */
object ChannelNetworkPolicy {
    const val NETWORK_ENABLED: Boolean = false
}
