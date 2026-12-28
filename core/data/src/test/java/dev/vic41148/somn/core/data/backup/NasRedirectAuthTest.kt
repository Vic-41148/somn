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
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/**
 * P1-8: a WebDAV redirect must never carry the Basic credentials to a different
 * origin. Cross-host/cross-port redirects are refused before any request is sent
 * there; same-origin redirects (trailing-slash shapes) keep working with auth.
 */
@RunWith(RobolectricTestRunner::class)
class NasRedirectAuthTest {

    private lateinit var serverA: HttpServer
    private lateinit var serverB: HttpServer
    private lateinit var client: NasClientImpl
    private val authSeenByB = CopyOnWriteArrayList<String?>()
    private val authSeenByA = CopyOnWriteArrayList<String?>()

    private var redirectMode: RedirectMode = RedirectMode.CROSS_PORT

    private enum class RedirectMode { CROSS_PORT, SAME_ORIGIN }

    @Before
    fun setUp() {
        authSeenByA.clear()
        authSeenByB.clear()
        redirectMode = RedirectMode.CROSS_PORT

        serverB = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        serverB.executor = Executors.newSingleThreadExecutor()
        serverB.createContext("/") { exchange ->
            authSeenByB.add(exchange.requestHeaders.getFirst("Authorization"))
            when (exchange.requestMethod) {
                "MKCOL" -> exchange.sendResponseHeaders(201, -1)
                "PUT" -> {
                    exchange.requestBody.readBytes()
                    exchange.sendResponseHeaders(201, -1)
                }
                "HEAD" -> exchange.sendResponseHeaders(405, -1)
                else -> exchange.sendResponseHeaders(405, -1)
            }
            exchange.close()
        }
        serverB.start()

        serverA = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        serverA.executor = Executors.newSingleThreadExecutor()
        serverA.createContext("/") { exchange ->
            authSeenByA.add(exchange.requestHeaders.getFirst("Authorization"))
            val path = exchange.requestURI.path
            when (exchange.requestMethod) {
                "MKCOL" -> {
                    if (path.endsWith("/redirected")) {
                        exchange.sendResponseHeaders(201, -1)
                    } else if (redirectMode == RedirectMode.CROSS_PORT) {
                        exchange.responseHeaders.set(
                            "Location",
                            "http://127.0.0.1:${serverB.address.port}/pwned"
                        )
                        exchange.sendResponseHeaders(307, -1)
                    } else {
                        exchange.responseHeaders.set("Location", "$path/redirected")
                        exchange.sendResponseHeaders(307, -1)
                    }
                }
                "PUT" -> {
                    exchange.requestBody.readBytes()
                    exchange.sendResponseHeaders(201, -1)
                }
                "HEAD" -> exchange.sendResponseHeaders(405, -1)
                else -> exchange.sendResponseHeaders(405, -1)
            }
            exchange.close()
        }
        serverA.start()

        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = SomnPreferencesRepository(context, EncryptionUtils())
        // No stored password: the AndroidKeyStore is unavailable under Robolectric,
        // and a blank username-side password still yields a Basic header ("user:"),
        // which is all the redirect assertions need.
        client = NasClientImpl(prefs)
    }

    @After
    fun tearDown() {
        serverA.stop(0)
        serverB.stop(0)
    }

    private fun configOn(server: HttpServer) = NasConfig(
        host = "127.0.0.1",
        port = server.address.port,
        path = "somn",
        username = "user",
        useHttps = false,
        isEnabled = true
    )

    private val payload = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)

    @Test
    fun crossPortRedirectIsRefusedAndCredentialsNeverReachTheOtherServer(): Unit = runBlocking {
        val result = client.uploadDetailed(
            configOn(serverA), "clips/1/clip.wav.enc",
            ByteArrayInputStream(payload), payload.size.toLong()
        )

        assertThat(result).isEqualTo(
            NasUploadResult.Failure(NasTestResult.Stage.CONNECTION, null)
        )
        // The other origin saw nothing at all — least of all the Authorization header.
        assertThat(authSeenByB).isEmpty()
        // The first server did receive our own authenticated request.
        assertThat(authSeenByA.firstOrNull()).startsWith("Basic ")
        Unit
    }

    @Test
    fun sameOriginRedirectKeepsAuthAndCompletes(): Unit = runBlocking {
        redirectMode = RedirectMode.SAME_ORIGIN

        val result = client.uploadDetailed(
            configOn(serverA), "clips/1/clip.wav.enc",
            ByteArrayInputStream(payload), payload.size.toLong()
        )

        assertThat(result).isEqualTo(NasUploadResult.Success)
        // Both the original and the redirected MKCOL carried the credentials.
        assertThat(authSeenByA.count { it != null }).isAtLeast(2)
        Unit
    }
}
