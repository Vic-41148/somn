package dev.vic41148.somn.core.data.backup

import java.io.File
import java.io.IOException

/**
 * File rules for the mandatory pre-update snapshot (a real portable database copy,
 * restorable through [dev.vic41148.somn.core.data.repository.BackupRepository.restoreDatabase]).
 *
 * Snapshot files are timestamped (`somn-preupdate-<yyyyMMdd-HHmmss>.db`), so the
 * newest is also the lexicographically greatest name, and a new snapshot is
 * installed only after verification — the previous snapshot is pruned afterwards,
 * never deleted first.
 */
object PreUpdateBackupFiles {

    const val SNAPSHOT_PREFIX = "somn-preupdate-"

    private val SQLITE_HEADER =
        "SQLite format 3".toByteArray(Charsets.US_ASCII) + 0x00.toByte()

    fun isSnapshotName(name: String): Boolean =
        name.startsWith(SNAPSHOT_PREFIX) && (name.endsWith(".db") || name.endsWith(".db.enc"))

    /** The newest snapshot by timestamped name, or null when there is none. */
    fun latestSnapshotName(names: Collection<String>): String? =
        names.filter { isSnapshotName(it) }.maxOrNull()

    /** The backup file may be deleted only after a verified successful restore. */
    fun shouldDeleteAfterRestore(restored: Boolean): Boolean = restored

    /** True when [file] is a non-empty plaintext SQLite database. */
    fun isValidPlaintextSnapshot(file: File): Boolean {
        if (!file.exists() || file.length() == 0L) return false
        return file.inputStream().use { input ->
            val buffer = ByteArray(SQLITE_HEADER.size)
            var offset = 0
            while (offset < buffer.size) {
                val read = input.read(buffer, offset, buffer.size - offset)
                if (read <= 0) break
                offset += read
            }
            offset == buffer.size && buffer.contentEquals(SQLITE_HEADER)
        }
    }

    /**
     * Copies [source] into [dir] as [finalName] and only then prunes older snapshots.
     * Throws [IOException] — leaving any previous snapshot untouched — when the copied
     * file does not verify as a plaintext snapshot.
     */
    fun installVerifiedSnapshot(dir: File, source: File, finalName: String): File {
        dir.mkdirs()
        val staged = File(dir, "$finalName.copying")
        source.copyTo(staged, overwrite = true)
        if (!isValidPlaintextSnapshot(staged)) {
            staged.delete()
            throw IOException("Pre-update backup failed verification; previous backup kept.")
        }
        val dest = File(dir, finalName)
        if (!staged.renameTo(dest)) {
            source.copyTo(dest, overwrite = true)
            staged.delete()
            if (!isValidPlaintextSnapshot(dest)) {
                throw IOException("Pre-update backup failed verification; previous backup kept.")
            }
        }
        dir.listFiles()?.forEach { file ->
            if (file.name != finalName && isSnapshotName(file.name)) file.delete()
        }
        return dest
    }
}
