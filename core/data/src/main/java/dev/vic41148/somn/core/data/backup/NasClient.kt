package dev.vic41148.somn.core.data.backup

import dev.vic41148.somn.core.domain.model.NasConfig
import java.io.InputStream

/**
 * Outcome of [NasClient.testConnection]. The probe is a real write/read/delete
 * round-trip (1.11/F-B6), so a failure names the stage that broke - and the HTTP
 * code when the server sent one - instead of a bare "failed".
 */
sealed interface NasTestResult {

    data object Success : NasTestResult

    enum class Stage {
        /** Reachability or transport failure before the server answered usefully. */
        CONNECTION,

        /** The server rejected the credentials (HTTP 401/403). */
        AUTH,

        /** Creating the backup folder hierarchy (MKCOL) was refused. */
        MKCOL,

        /** Writing the probe file (PUT) was refused. */
        PUT,

        /** Reading the probe file back (GET) failed. */
        GET,

        /** The read-back bytes differed from what was written. */
        VERIFY,

        /** Deleting the probe file (DELETE) failed. */
        DELETE
    }

    data class Failure(val stage: Stage, val httpCode: Int? = null) : NasTestResult
}

/**
 * Outcome of one upload. Unlike a bare boolean, a failure names the stage that
 * broke and the HTTP code when the server sent one, so sync reporting can tell a
 * truncated server-side object (VERIFY) from a refused write (PUT) from a dead
 * connection — and never conflate NAS failures with local backup failures.
 */
sealed interface NasUploadResult {

    data object Success : NasUploadResult

    data class Failure(val stage: NasTestResult.Stage, val httpCode: Int? = null) : NasUploadResult
}

/**
 * Abstraction over NAS protocol specifics, so backup code never has to know the transport.
 */
interface NasClient {

    /**
     * Test connectivity and writability: OPTIONS, then a PUT/GET/DELETE probe file
     * round-trip under the configured base path. Returns the stage that failed.
     */
    suspend fun testConnection(config: NasConfig): NasTestResult

    /** Upload [data] stream to [remotePath] on the configured NAS, with stage detail. */
    suspend fun uploadDetailed(
        config: NasConfig,
        remotePath: String,
        data: InputStream,
        length: Long
    ): NasUploadResult

    /** Convenience boolean wrapper kept for simple callers. */
    suspend fun upload(config: NasConfig, remotePath: String, data: InputStream, length: Long): Boolean =
        uploadDetailed(config, remotePath, data, length) == NasUploadResult.Success

    /** List files at [remotePath]. Returns filenames. */
    suspend fun listFiles(config: NasConfig, remotePath: String): List<String>

    /** Delete [remotePath] on NAS. */
    suspend fun delete(config: NasConfig, remotePath: String): Boolean
}
