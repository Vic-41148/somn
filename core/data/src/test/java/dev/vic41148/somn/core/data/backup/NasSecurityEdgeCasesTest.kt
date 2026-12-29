package dev.vic41148.somn.core.data.backup

import com.google.common.truth.Truth.assertThat
import dev.vic41148.somn.core.data.repository.SomnPreferencesRepository
import dev.vic41148.somn.core.domain.model.NasConfig
import dev.vic41148.somn.core.domain.model.NasProtocol
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import androidx.test.core.app.ApplicationProvider
import java.io.BufferedReader
import java.io.File
import java.io.IOException
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URL
import java.nio.file.Files
import java.security.KeyStore
import java.security.SecureRandom
import java.security.cert.X509Certificate
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager
import org.junit.After
import kotlin.concurrent.thread

/**
 * 5.3: security & edge-case coverage for WebDAV URL construction, IPv6 literals,
 * percent-encoding against query/fragment injection, scheme pinning, and bounded
 * PROPFIND listing handling against hostile or malformed server responses.
 */
@RunWith(RobolectricTestRunner::class)
class NasSecurityEdgeCasesTest {

    private val tempFiles = mutableListOf<File>()

    @After
    fun tearDown() {
        tempFiles.forEach { it.deleteRecursively() }
        tempFiles.clear()
    }

    @Test
    fun ipv6LiteralsAreBracketedWithoutDoubleBracketing() {
        val loopback = NasConfig(host = "::1", path = "somn", port = 8443, useHttps = true)
        val linkLocal = NasConfig(host = "fe80::1", path = "somn", port = 443, useHttps = true)
        val bracketed = NasConfig(host = "[2001:db8::1]", path = "somn", port = 443, useHttps = true)

        assertThat(NasClientImpl.buildBaseUrl(loopback)).isEqualTo("https://[::1]:8443/somn")
        assertThat(NasClientImpl.buildBaseUrl(linkLocal)).isEqualTo("https://[fe80::1]/somn")
        assertThat(NasClientImpl.buildBaseUrl(bracketed)).isEqualTo("https://[2001:db8::1]/somn")
    }

    @Test
    fun specialCharactersAndUnicodeInPathsArePercentEncoded() {
        val cfg = NasConfig(
            host = "nas.example.com",
            path = "/backups/user#1?admin=true/100%/сон/",
            port = 443,
            useHttps = true
        )
        val url = NasClientImpl.buildTargetUrl(cfg, "db/snap #2?x=1.enc")

        // No raw query/fragment delimiters inside encoded path segments.
        assertThat(url).startsWith("https://nas.example.com/")
        assertThat(url).doesNotContain("?")
        assertThat(url).doesNotContain("#")
        assertThat(url).contains("%23")
        assertThat(url).contains("%3F")
        assertThat(url).contains("%25")
        assertThat(url).contains("%20")
        assertThat(url).doesNotContain("//db")
    }

    @Test
    fun httpsSchemeIsNeverDowngradedRegardlessOfPort() {
        listOf(80, 5005, 8080, 8443, 443).forEach { port ->
            val url = NasClientImpl.buildBaseUrl(
                NasConfig(host = "nas.local", path = "somn", port = port, useHttps = true)
            )
            assertThat(url).startsWith("https://")
        }
        assertThat(NasConfig().useHttps).isTrue()
    }

    @Test
    fun propfindListingCapsOversizedBodyAndReturnsEmptyOnError() = runTest {
        val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val port = server.localPort
        val worker = thread(start = true) {
            try {
                // Request 1: oversized PROPFIND response > MAX_LISTING_BYTES
                server.accept().use { sock ->
                    val reader = BufferedReader(InputStreamReader(sock.getInputStream()))
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isEmpty()) break
                    }
                    val padding = "A".repeat((NasClientImpl.MAX_LISTING_BYTES + 20_000).toInt())
                    val xml = "<D:multistatus><D:response><D:href>/db/before.enc</D:href></D:response>" +
                        "<D:comment>$padding</D:comment>" +
                        "<D:response><D:href>/db/after.enc</D:href></D:response></D:multistatus>"
                    val bytes = xml.toByteArray(Charsets.UTF_8)
                    val out = sock.getOutputStream()
                    out.write(
                        ("HTTP/1.1 207 Multi-Status\r\n" +
                            "Content-Type: application/xml\r\n" +
                            "Content-Length: ${bytes.size}\r\n" +
                            "Connection: close\r\n\r\n").toByteArray(Charsets.ISO_8859_1)
                    )
                    out.write(bytes)
                    out.flush()
                }
                // Request 2: malformed/error response
                server.accept().use { sock ->
                    val reader = BufferedReader(InputStreamReader(sock.getInputStream()))
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isEmpty()) break
                    }
                    val out = sock.getOutputStream()
                    out.write(
                        ("HTTP/1.1 500 Internal Server Error\r\n" +
                            "Content-Length: 0\r\n" +
                            "Connection: close\r\n\r\n").toByteArray(Charsets.ISO_8859_1)
                    )
                    out.flush()
                }
            } finally {
                server.close()
            }
        }

        val prefs = SomnPreferencesRepository(
            ApplicationProvider.getApplicationContext(),
            EncryptionUtils()
        )
        val client = NasClientImpl(prefs)
        val cfg = NasConfig(
            host = "127.0.0.1",
            path = "",
            port = port,
            protocol = NasProtocol.WEBDAV,
            isEnabled = true,
            useHttps = false
        )

        val entries = client.listFiles(cfg, "db")
        val onError = client.listFiles(cfg, "db")
        worker.join(5_000)

        // Tail entry past MAX_LISTING_BYTES must be truncated away.
        assertThat(entries).contains("before.enc")
        assertThat(entries).doesNotContain("after.enc")
        assertThat(onError).isEmpty()
    }

    @Test
    fun cleartextPolicyErrorFailsClosedAndBlocksWebDavRequest() = runTest {
        val prefs = SomnPreferencesRepository(
            ApplicationProvider.getApplicationContext(),
            EncryptionUtils()
        )
        val client = NasClientImpl(prefs)
        client.cleartextPolicyCheck = { throw SecurityException("policy unavailable") }

        assertThat(client.isCleartextAllowed(URL("http://nas.example.test/dav"))).isFalse()

        val cfg = NasConfig(
            host = "nas.example.test",
            path = "/dav",
            port = 8080,
            protocol = NasProtocol.WEBDAV,
            isEnabled = true,
            useHttps = false
        )
        var thrown: IOException? = null
        try {
            client.executeWebDavMethod("http://nas.example.test:8080/dav", "PROPFIND", cfg)
        } catch (e: IOException) {
            thrown = e
        }
        assertThat(thrown).isNotNull()
        assertThat(thrown!!.message).contains("Cleartext HTTP")
    }

    @Test
    fun webDavHttpsRejectsMismatchedCertificateHostname() = runTest {
        val keystoreFile = File(Files.createTempDirectory("nas-tls-test").toFile(), "wrong-host.p12").also {
            tempFiles += it.parentFile!!
        }
        val keytool = File(System.getProperty("java.home"), "bin/keytool").absolutePath
        val password = "changeit"
        val exitCode = ProcessBuilder(
            keytool,
            "-genkeypair",
            "-alias", "wrong",
            "-keyalg", "RSA",
            "-keysize", "2048",
            "-validity", "1",
            "-dname", "CN=wrong.example.test",
            "-storetype", "PKCS12",
            "-keystore", keystoreFile.absolutePath,
            "-storepass", password,
            "-keypass", password
        ).redirectErrorStream(true).start().waitFor()
        assertThat(exitCode).isEqualTo(0)

        val keyStore = KeyStore.getInstance("PKCS12").apply {
            keystoreFile.inputStream().use { load(it, password.toCharArray()) }
        }
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply {
            init(keyStore, password.toCharArray())
        }
        val serverSslContext = SSLContext.getInstance("TLS").apply {
            init(kmf.keyManagers, null, SecureRandom())
        }
        val trustAll = arrayOf<TrustManager>(object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = Unit
            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) = Unit
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        })
        val clientSslContext = SSLContext.getInstance("TLS").apply {
            init(null, trustAll, SecureRandom())
        }

        val server = serverSslContext.serverSocketFactory
            .createServerSocket(0, 1, InetAddress.getByName("127.0.0.1")) as SSLServerSocket
        val port = server.localPort
        val worker = thread(start = true) {
            try {
                server.accept().use { sock ->
                    runCatching {
                        val reader = BufferedReader(InputStreamReader(sock.getInputStream()))
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                        }
                        sock.getOutputStream().write(
                            ("HTTP/1.1 207 Multi-Status\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
                                .toByteArray(Charsets.ISO_8859_1)
                        )
                        sock.getOutputStream().flush()
                    }
                }
            } catch (_: Throwable) {
                // Client aborted during hostname verification as expected.
            } finally {
                server.close()
            }
        }

        try {
            val prefs = SomnPreferencesRepository(
                ApplicationProvider.getApplicationContext(),
                EncryptionUtils()
            )
            val client = NasClientImpl(prefs)
            client.sslSocketFactoryProvider = { clientSslContext.socketFactory }
            val httpsCfg = NasConfig(
                host = "127.0.0.1",
                path = "/dav",
                port = port,
                protocol = NasProtocol.WEBDAV,
                isEnabled = true,
                useHttps = true
            )

            var thrown: SSLPeerUnverifiedException? = null
            try {
                client.executeWebDavMethod("https://127.0.0.1:$port/dav", "PROPFIND", httpsCfg)
            } catch (e: SSLPeerUnverifiedException) {
                thrown = e
            }
            assertThat(thrown).isNotNull()
            assertThat(thrown!!.message).contains("127.0.0.1")
        } finally {
            runCatching { server.close() }
            worker.join(5_000)
        }
    }
}
