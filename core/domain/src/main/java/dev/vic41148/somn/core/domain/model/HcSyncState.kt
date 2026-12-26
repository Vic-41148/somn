package dev.vic41148.somn.core.domain.model

/**
 * Per-session Health Connect export state (4.1 / 4.2, #114).
 * Stored as nullable TEXT in Room v16; legacy rows stay NULL until synced.
 */
enum class HcSyncState {
    PENDING,
    SYNCED,
    SKIPPED_OVERLAP,
    FAILED;

    companion object {
        fun valueOfSafe(name: String?): HcSyncState? =
            name?.let { value -> entries.firstOrNull { it.name == value } }
    }
}
