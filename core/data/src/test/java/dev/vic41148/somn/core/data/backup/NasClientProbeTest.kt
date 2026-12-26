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
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/**
 * 1.11 (F-B6): the connection test must prove the server accepts a write, not just
 * that OPTIONS answers. The probe PUTs a random file under the configured base
 * path, GETs it back byte-for-byte, and DELETEs it - each stage reporting its own
 * structured failure so Settings can say what actually broke.
 */
@RunWith(RobolectricTestRunner::class)
class NasClientProbeTest {

    private lateinit var server: HttpServer
    private lateinit var client: NasClientImpl
    private val collections = LinkedHashSet<String>()
    private val storedBodies = LinkedHashMap<String, ByteArray>()
    private val recordedMethods = CopyOnWriteArrayList<String>()

    private var optionsCode = 200
    private var putForbidden = false
    private var getCode = 200
    private var corruptGet = false

    @Before
    fun setUp() {
        collections.clear()
        storedBodies.clear()
        recordedMethods.clear()
        optionsCode = 200
        putForbidden = false
        getCode = 200
        corruptGet = false

        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = Executors.newSingleThreadExecutor()
        server.createContext("/") { exchange ->
            val path = exchange.requestURI.path.trimEnd('/').ifEmpty { "/" }
            val method = exchange.requestMethod
            recordedMethods.add("$method $path")
            when (method) {
                "OPTIONS" -> exchange.sendResponseHeaders(optionsCode, -1)
                "MKCOL" -> {
                    when {
                        path.startsWith("/forbidden") -> exchange.sendResponseHeaders(403, -1)
                        path in collections -> exchange.sendResponseHeaders(405, -1)
                        else -> {
                            collections.add(path)
                            exchange.sendResponseHeaders(201, -1)
                        }
                    }
                }
                "PUT" -> {
                    val body = exchange.requestBody.readBytes()
                    if (putForbidden) {
                        exchange.sendResponseHeaders(403, -1)
                    } else {
                        storedBodies[path] = body
                        exchange.sendResponseHeaders(201, -1)
                    }
                }
                "GET" -> {
                    val body = storedBodies[path]
                    when {
                        getCode != 200 -> exchange.sendResponseHeaders(getCode, -1)
                        body == null -> exchange.sendResponseHeaders(404, -1)
                        else -> {
                            val served = if (corruptGet) {
                                body.copyOf(body.size).also { it[0] = (it[0] + 1).toByte() }
                            } else {
                                body
                            }
                            exchange.sendResponseHeaders(200, served.size.toLong())
                            exchange.responseBody.use { it.write(served) }
                        }
                    }
                }
                "DELETE" -> {
                    storedBodies.remove(path)
                    exchange.sendResponseHeaders(204, -1)
                }
                else -> exchange.sendResponseHeaders(405, -1)
            }
            exchange.close()
        }
        server.start()

        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = SomnPreferencesRepository(context, EncryptionUtils())
        client = NasClientImpl(prefs)
    }

    @After
    fun tearDown() {
        server.stop(0)
    }

    private fun localConfig(path: String = "somn"): NasConfig = NasConfig(
        host = "127.0.0.1",
        port = server.address.port,
        path = path,
        username = "",
        useHttps = false,
        isEnabled = true
    )

    private fun probePath(): String =
        recordedMethods.first { it.startsWith("PUT ") }.substringAfter(" ")

    @Test
    fun happyPathPutsGetsVerifiesAndDeletesTheProbe(): Unit = runBlocking {
        val result = client.testConnection(localConfig())

        assertThat(result).isEqualTo(NasTestResult.Success)
        val probe = probePath()
        assertThat(probe).startsWith("/somn/.somn-probe-")
        assertThat(recordedMethods).contains("GET $probe")
        assertThat(recordedMethods).contains("DELETE $probe")
        // Cleanup ran: no probe file is left on the server.
        assertThat(storedBodies.keys.none { it.contains(".somn-probe-") }).isTrue()
        Unit
    }

    @Test
    fun putForbiddenReportsPutStageAndSkipsGet(): Unit = runBlocking {
        putForbidden = true

        val result = client.testConnection(localConfig())

        assertThat(result).isEqualTo(
            NasTestResult.Failure(NasTestResult.Stage.PUT, 403)
        )
        assertThat(recordedMethods.none { it.startsWith("GET ") }).isTrue()
        Unit
    }

    @Test
    fun getMismatchReportsVerifyStageAndStillCleansUp(): Unit = runBlocking {
        corruptGet = true

        val result = client.testConnection(localConfig())

        assertThat(result).isEqualTo(
            NasTestResult.Failure(NasTestResult.Stage.VERIFY, null)
        )
        val probe = probePath()
        assertThat(recordedMethods).contains("DELETE $probe")
        assertThat(storedBodies).isEmpty()
        Unit
    }

    @Test
    fun mkcolForbiddenReportsMkcolStageAndSkipsPut(): Unit = runBlocking {
        val result = client.testConnection(localConfig(path = "forbidden"))

        assertThat(result).isEqualTo(
            NasTestResult.Failure(NasTestResult.Stage.MKCOL, 403)
        )
        assertThat(recordedMethods.none { it.startsWith("PUT ") }).isTrue()
        Unit
    }

    @Test
    fun getServerErrorReportsGetStageAndStillCleansUp(): Unit = runBlocking {
        getCode = 500

        val result = client.testConnection(localConfig())

        assertThat(result).isEqualTo(
            NasTestResult.Failure(NasTestResult.Stage.GET, 500)
        )
        val probe = probePath()
        assertThat(recordedMethods).contains("DELETE $probe")
        Unit
    }

    @Test
    fun optionsAuthFailureReportsAuthStageAndSkipsProbe(): Unit = runBlocking {
        optionsCode = 401

        val result = client.testConnection(localConfig())

        assertThat(result).isEqualTo(
            NasTestResult.Failure(NasTestResult.Stage.AUTH, 401)
        )
        assertThat(recordedMethods.none { it.startsWith("PUT ") }).isTrue()
        Unit
    }
}
