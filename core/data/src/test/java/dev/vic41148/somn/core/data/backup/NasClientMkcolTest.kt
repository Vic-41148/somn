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

@RunWith(RobolectricTestRunner::class)
class NasClientMkcolTest {

    private lateinit var server: HttpServer
    private lateinit var client: NasClientImpl
    private val collections = LinkedHashSet<String>()
    private val uploadedBodies = LinkedHashMap<String, ByteArray>()
    private val recordedMethods = CopyOnWriteArrayList<String>()

    @Before
    fun setUp() {
        collections.clear()
        collections.add("/somn")
        uploadedBodies.clear()
        recordedMethods.clear()

        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = Executors.newSingleThreadExecutor()
        server.createContext("/") { exchange ->
            val path = exchange.requestURI.path.trimEnd('/').ifEmpty { "/" }
            val method = exchange.requestMethod
            recordedMethods.add("$method $path")
            when (method) {
                "OPTIONS" -> {
                    exchange.sendResponseHeaders(200, -1)
                }
                "MKCOL" -> {
                    val parent = path.substringBeforeLast('/').ifEmpty { "/" }
                    when {
                        path in collections -> exchange.sendResponseHeaders(405, -1)
                        parent != "/" && parent !in collections -> exchange.sendResponseHeaders(409, -1)
                        path.startsWith("/forbidden") -> exchange.sendResponseHeaders(403, -1)
                        else -> {
                            collections.add(path)
                            exchange.sendResponseHeaders(201, -1)
                        }
                    }
                }
                "PUT" -> {
                    val parent = path.substringBeforeLast('/').ifEmpty { "/" }
                    val body = exchange.requestBody.readBytes()
                    if (parent != "/" && parent !in collections) {
                        exchange.sendResponseHeaders(409, -1)
                    } else {
                        uploadedBodies[path] = body
                        exchange.sendResponseHeaders(201, -1)
                    }
                }
                "PROPFIND" -> {
                    val xml = """
                        <?xml version="1.0" encoding="utf-8"?>
                        <D:multistatus xmlns:D="DAV:">
                          <D:response><D:href>/somn/db/snap%201.db.enc</D:href></D:response>
                          <D:response><D:href>/somn/db/snap-2.db.enc</D:href></D:response>
                        </D:multistatus>
                    """.trimIndent().toByteArray(Charsets.UTF_8)
                    exchange.sendResponseHeaders(207, xml.size.toLong())
                    exchange.responseBody.use { it.write(xml) }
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

    @Test
    fun `upload creates missing parent collections with MKCOL before PUT`(): Unit = runBlocking {
        val payload = "encrypted-clip-bytes".toByteArray()
        val ok = client.upload(
            localConfig(),
            "clips/42/snore.wav.enc",
            ByteArrayInputStream(payload),
            payload.size.toLong()
        )

        assertThat(ok).isTrue()
        assertThat(recordedMethods).containsExactly(
            "MKCOL /somn/clips",
            "MKCOL /somn/clips/42",
            "PUT /somn/clips/42/snore.wav.enc",
            // P1-3: post-PUT HEAD size verification (405 here = unverifiable, accepted).
            "HEAD /somn/clips/42/snore.wav.enc"
        ).inOrder()
        assertThat(uploadedBodies["/somn/clips/42/snore.wav.enc"]).isEqualTo(payload)
    }

    @Test
    fun `upload treats MKCOL 405 already-exists as ready and proceeds with PUT`(): Unit = runBlocking {
        val first = "one".toByteArray()
        val second = "two".toByteArray()
        assertThat(
            client.upload(localConfig(), "db/snap1.db.enc", ByteArrayInputStream(first), first.size.toLong())
        ).isTrue()
        recordedMethods.clear()

        val ok = client.upload(
            localConfig(),
            "db/snap2.db.enc",
            ByteArrayInputStream(second),
            second.size.toLong()
        )

        assertThat(ok).isTrue()
        assertThat(recordedMethods).containsExactly(
            "MKCOL /somn/db",
            "PUT /somn/db/snap2.db.enc",
            "HEAD /somn/db/snap2.db.enc"
        ).inOrder()
    }

    @Test
    fun `upload creates missing configured base folder if MKCOL hits 409`(): Unit = runBlocking {
        collections.clear() // Even /nested/somn does not exist yet
        val payload = "backup".toByteArray()

        val ok = client.upload(
            localConfig(path = "/nested/somn/"),
            "db/snap.db.enc",
            ByteArrayInputStream(payload),
            payload.size.toLong()
        )

        assertThat(ok).isTrue()
        assertThat(uploadedBodies["/nested/somn/db/snap.db.enc"]).isEqualTo(payload)
    }

    @Test
    fun `upload aborts without PUT when MKCOL is forbidden`(): Unit = runBlocking {
        collections.add("/forbidden")
        val payload = "blocked".toByteArray()

        val ok = client.upload(
            localConfig(path = "forbidden"),
            "db/snap.db.enc",
            ByteArrayInputStream(payload),
            payload.size.toLong()
        )

        assertThat(ok).isFalse()
        assertThat(recordedMethods.none { it.startsWith("PUT ") }).isTrue()
    }

    @Test
    fun `listFiles issues PROPFIND over socket and decodes entries`(): Unit = runBlocking {
        val files = client.listFiles(localConfig(), "db")
        assertThat(files).containsExactly("snap 1.db.enc", "snap-2.db.enc")
    }
}
