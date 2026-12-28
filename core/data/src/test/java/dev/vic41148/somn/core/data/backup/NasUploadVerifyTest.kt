package dev.vic41148.somn.core.data.backup

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.sun.net.httpserver.HttpServer
import dev.vic41148.somn.core.data.repository.SomnPreferencesRepository
import dev.vic41148.somn.core.domain.model.NasConfig
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayInputStream
import java.net.InetSocketAddress
import java.util.concurrent.Executors

/**
 * P1-3: a 2xx PUT no longer counts as uploaded on faith. When the server answers
 * HEAD with a Content-Length, an explicit size mismatch fails the upload as
 * VERIFY; servers without HEAD (405) are accepted as unverifiable, not failed.
 */
@RunWith(RobolectricTestRunner::class)
class NasUploadVerifyTest {

    private lateinit var server: HttpServer
    private lateinit var client: NasClientImpl
    private val storedBodies = LinkedHashMap<String, ByteArray>()

    private var truncateStoredBody = false
    private var headSupported = true

    @Before
    fun setUp() {
        storedBodies.clear()
        truncateStoredBody = false
        headSupported = true

        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = Executors.newSingleThreadExecutor()
        server.createContext("/") { exchange ->
            val path = exchange.requestURI.path.trimEnd('/').ifEmpty { "/" }
            when (exchange.requestMethod) {
                "MKCOL" -> exchange.sendResponseHeaders(201, -1)
                "PUT" -> {
                    val body = exchange.requestBody.readBytes()
                    storedBodies[path] = if (truncateStoredBody) {
                        body.copyOf((body.size / 2).coerceAtLeast(1))
                    } else {
                        body
                    }
                    exchange.sendResponseHeaders(201, -1)
                }
                "HEAD" -> {
                    val body = storedBodies[path]
                    when {
                        !headSupported -> exchange.sendResponseHeaders(405, -1)
                        body == null -> exchange.sendResponseHeaders(404, -1)
                        else -> {
                            // The JDK server does not auto-send Content-Length for
                            // HEAD; real WebDAV servers do. Set it explicitly.
                            exchange.responseHeaders.set("Content-Length", body.size.toString())
                            exchange.sendResponseHeaders(200, -1)
                        }
                    }
                }
                else -> exchange.sendResponseHeaders(405, -1)
            }
            exchange.close()
        }
        server.start()

        val context = ApplicationProvider.getApplicationContext<Context>()
        client = NasClientImpl(SomnPreferencesRepository(context, EncryptionUtils()))
    }

    @After
    fun tearDown() {
        server.stop(0)
    }

    private fun localConfig() = NasConfig(
        host = "127.0.0.1",
        port = server.address.port,
        path = "somn",
        username = "",
        useHttps = false,
        isEnabled = true
    )

    private val payload = ByteArray(64) { (it + 1).toByte() }

    @Test
    fun uploadSucceedsWhenHeadConfirmsTheStoredLength(): Unit = runBlocking {
        val result = client.uploadDetailed(
            localConfig(), "clips/1/clip.wav.enc",
            ByteArrayInputStream(payload), payload.size.toLong()
        )
        assertThat(result).isEqualTo(NasUploadResult.Success)
        Unit
    }

    @Test
    fun uploadFailsVerifyWhenTheServerStoredATruncatedBody(): Unit = runBlocking {
        truncateStoredBody = true

        val result = client.uploadDetailed(
            localConfig(), "clips/1/clip.wav.enc",
            ByteArrayInputStream(payload), payload.size.toLong()
        )

        assertThat(result).isEqualTo(
            NasUploadResult.Failure(NasTestResult.Stage.VERIFY, 200)
        )
        Unit
    }

    @Test
    fun uploadIsAcceptedWhenTheServerDoesNotSupportHead(): Unit = runBlocking {
        headSupported = false

        val result = client.uploadDetailed(
            localConfig(), "clips/1/clip.wav.enc",
            ByteArrayInputStream(payload), payload.size.toLong()
        )

        assertThat(result).isEqualTo(NasUploadResult.Success)
        Unit
    }
}
