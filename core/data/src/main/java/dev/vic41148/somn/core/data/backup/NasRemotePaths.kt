package dev.vic41148.somn.core.data.backup

/** Remote object names for NAS uploads. */
internal object NasRemotePaths {

    /**
     * Clips are sealed at rest as `*.wav.enc`; the uploaded object is a fresh portable envelope,
     * so strip any at-rest suffix and add exactly one `.enc`.
     */
    fun clip(sessionId: Long, localName: String): String =
        "clips/$sessionId/${localName.removeSuffix(".enc")}.enc"
}
