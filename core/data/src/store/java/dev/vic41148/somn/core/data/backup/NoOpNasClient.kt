package dev.vic41148.somn.core.data.backup

import dev.vic41148.somn.core.domain.model.NasConfig
import java.io.InputStream

/**
 * Offline [NasClient] bound in the store flavor so zero network code paths are
 * reachable when INTERNET is stripped from the merged manifest.
 */
class NoOpNasClient : NasClient {

    override suspend fun testConnection(config: NasConfig): NasTestResult =
        NasTestResult.Failure(NasTestResult.Stage.CONNECTION)

    override suspend fun uploadDetailed(
        config: NasConfig,
        remotePath: String,
        data: InputStream,
        length: Long
    ): NasUploadResult = NasUploadResult.Failure(NasTestResult.Stage.CONNECTION)

    override suspend fun listFiles(config: NasConfig, remotePath: String): List<String> =
        emptyList()

    override suspend fun delete(config: NasConfig, remotePath: String): Boolean = false
}
