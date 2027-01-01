package dev.vic41148.somn.core.data.backup

import android.security.NetworkSecurityPolicy
import android.util.Log
import dev.vic41148.somn.core.data.repository.SomnPreferencesRepository
import dev.vic41148.somn.core.domain.model.NasConfig
import dev.vic41148.somn.core.domain.model.NasProtocol
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import javax.inject.Inject
import javax.inject.Singleton
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/** WebDAV NasClient implementation, the only transport [NasProtocol] currently offers. */
@Singleton
class NasClientImpl private constructor(
    private val passwordProvider: suspend () -> String?
) : NasClient {

    @Inject
    constructor(preferencesRepository: SomnPreferencesRepository) : this(
        passwordProvider = { preferencesRepository.getNasPassword() }
    )

    internal constructor(password: String? = null) : this(
        passwordProvider = { password }
    )

    companion object {
        private const val TAG = "NasClientImpl"
        private const val CONNECT_TIMEOUT = 10_000
        private const val READ_TIMEOUT = 30_000
        /**
         * PROPFIND listings are small XML, anything past this from a NAS is a
         * misconfiguration or a hostile box, never a directory listing.
         */
        internal const val MAX_LISTING_BYTES = 2L * 1024 * 1024

        /** The probe payload is a few dozen bytes; a read-back past this is not ours. */
        private const val PROBE_MAX_BYTES = 1024L * 1024

        /**
         * Pure so the scheme decision can be tested directly, this is the line that used to leak
         * WebDAV credentials. The scheme follows the user's explicit [NasConfig.useHttps] choice,
         * never the port number: inferring it from the port meant a NAS on, say, 8443 silently got
         * plain HTTP and sent its Basic-auth header in the clear.
         */
        internal fun buildBaseUrl(config: NasConfig): String {
            validateConfig(config)
            val scheme = if (config.useHttps) "https" else "http"
            val defaultPort = if (config.useHttps) 443 else 80
            val portSuffix = if (config.port == defaultPort) "" else ":${config.port}"
            val host = if (config.host.contains(':') && !config.host.startsWith("[")) {
                "[${config.host}]"
            } else {
                config.host
            }
            val segments = pathSegments(config.path).map(::encodePathSegment)
            val pathSuffix = if (segments.isEmpty()) "" else "/${segments.joinToString("/")}"
            return "$scheme://$host$portSuffix$pathSuffix"
        }

        internal fun buildTargetUrl(config: NasConfig, remotePath: String): String {
            validatePath(remotePath, "Remote path")
            val base = buildBaseUrl(config).trimEnd('/')
            val encodedRemote = pathSegments(remotePath).joinToString("/", transform = ::encodePathSegment)
            return if (encodedRemote.isEmpty()) base else "$base/$encodedRemote"
        }

        /**
         * Rejects a [NasConfig] whose host, port, or base path could change the
         * meaning of the built URL: blank/whitespace/control hosts, an embedded
         * scheme, userinfo (`@`), query/fragment (`?`/`#`), path (`/`/`\`)
         * injection in the host field, a `host:port` smuggled into the host, or
         * a port outside 1..65535. IPv6 literals (bracketed or not), LAN IPv4,
         * and plain hostnames keep working. Messages never echo the host or
         * path back, matching [logWebDavFailure]'s no-URL-in-logs rule.
         */
        internal fun validateConfig(config: NasConfig) {
            require(config.port in 1..65535) { "NAS port must be in 1..65535" }
            validateHost(config.host)
            validatePath(config.path, "NAS path")
        }

        private fun validateHost(host: String) {
            require(host.isNotBlank()) { "NAS host must not be blank" }
            require(host.none { it.isWhitespace() || it.isISOControl() }) {
                "NAS host must not contain whitespace or control characters"
            }
            require(!host.contains("://")) { "NAS host must not contain a scheme" }
            require(!host.contains('@')) { "NAS host must not contain userinfo" }
            require(!host.contains('?') && !host.contains('#')) {
                "NAS host must not contain a query or fragment"
            }
            require(!host.contains('/') && !host.contains('\\')) {
                "NAS host must not contain a path separator"
            }
            if (host.startsWith("[") || host.endsWith("]")) {
                require(host.startsWith("[") && host.endsWith("]") && host.length > 2) {
                    "Bracketed NAS host must be a bracketed IPv6 literal"
                }
                validateIpv6Literal(host.substring(1, host.length - 1))
                return
            }
            if (host.contains(':')) {
                // Two or more colons can only be an IPv6 literal here; a single
                // colon is a smuggled host:port (or scheme) and is refused in
                // validateIpv6Literal's character check as well.
                require(host.count { it == ':' } >= 2) {
                    "NAS host must not contain a port; use the port field"
                }
                validateIpv6Literal(host)
                return
            }
            validateDnsOrIpv4Host(host)
        }

        private fun validateIpv6Literal(literal: String) {
            val address = literal.substringBefore('%')
            val zoneId = literal.substringAfter('%', "")
            require(literal.count { it == '%' } <= 1) { "Invalid IPv6 zone identifier" }
            require(!literal.contains('%') || zoneId.isNotEmpty()) { "Invalid IPv6 zone identifier" }
            require(zoneId.isEmpty() || zoneId.all { it.isLetterOrDigit() || it == '.' || it == '_' || it == '-' }) {
                "Invalid IPv6 zone identifier"
            }
            require(':' in address) { "Bracketed NAS host must be an IPv6 literal" }
            require(address.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' || it == ':' || it == '.' }) {
                "Invalid IPv6 NAS host"
            }
        }

        private fun validateDnsOrIpv4Host(host: String) {
            require(host.length <= 253) { "NAS host is too long" }
            // One trailing dot is a legal FQDN root marker; anything else empty
            // (leading dot, double dot, doubled trailing dot) is not a host.
            val labels = host.removeSuffix(".").split('.')
            require(labels.all { it.isNotEmpty() }) { "Invalid NAS host" }
            require(labels.all { label ->
                label.length in 1..63 &&
                    label.all { it.isLetterOrDigit() || it == '-' || it == '_' } &&
                    !label.startsWith("-") && !label.endsWith("-")
            }) { "Invalid NAS host" }
            // An all-numeric four-label host is meant as IPv4: refuse octets
            // past 255 instead of handing URL a host nothing can resolve.
            if (labels.size == 4 && labels.all { it.all(Char::isDigit) }) {
                require(labels.all { (it.toIntOrNull() ?: 256) in 0..255 }) { "Invalid IPv4 NAS host" }
            }
        }

        private fun validatePath(path: String, label: String) {
            require(path.none { it.code < 0x20 || it.code == 0x7F }) {
                "$label must not contain control characters"
            }
            require(!path.contains('\\')) { "$label must not contain a backslash" }
            require(path.split('/').none { segment ->
                val decoded = segment.replace(Regex("(?i)%2e"), ".")
                segment == ".." || segment == "." || decoded == ".." || decoded == "."
            }) { "$label must not contain traversal segments" }
        }

        private fun pathSegments(path: String): List<String> =
            path.trim('/').split('/').filter { it.isNotEmpty() }

        private fun encodePathSegment(segment: String): String =
            URLEncoder.encode(segment, Charsets.UTF_8.name())
                .replace("+", "%20")
                .replace("*", "%2A")
    }

    override suspend fun testConnection(config: NasConfig): NasTestResult =
        withContext(Dispatchers.IO) {
            when (config.protocol) {
                NasProtocol.WEBDAV -> testWebDav(config)
            }
        }

    override suspend fun uploadDetailed(
        config: NasConfig,
        remotePath: String,
        data: InputStream,
        length: Long
    ): NasUploadResult = withContext(Dispatchers.IO) {
        when (config.protocol) {
            NasProtocol.WEBDAV -> uploadWebDav(config, remotePath, data, length)
        }
    }

    override suspend fun listFiles(config: NasConfig, remotePath: String): List<String> =
        withContext(Dispatchers.IO) {
            when (config.protocol) {
                NasProtocol.WEBDAV -> listWebDav(config, remotePath)
            }
        }

    override suspend fun delete(config: NasConfig, remotePath: String): Boolean =
        withContext(Dispatchers.IO) {
            when (config.protocol) {
                NasProtocol.WEBDAV -> deleteWebDav(config, remotePath)
            }
        }

    // ── WebDAV ───────────────────────────────────────────────────────────

    private fun buildBaseUrl(config: NasConfig): String = Companion.buildBaseUrl(config)

    /**
     * Android blocks cleartext HTTP by default at this targetSdk, so a plain-HTTP NAS fails with a
     * generic-looking IOException that reads like an unreachable host. Name the real cause instead
     * of letting users chase a network problem they do not have.
     *
     * Release builds keep Log.e but strip everything below it, so failure details here carry the
     * exception class only, never the host, remote path, or the throwable itself, whose message
     * routinely embeds the request URL.
     */
    private fun logWebDavFailure(message: String, config: NasConfig, e: Exception) {
        if (!config.useHttps && e.message?.contains("Cleartext", ignoreCase = true) == true) {
            Log.e(
                TAG,
                "$message: Android blocked a cleartext HTTP request. " +
                    "Enable HTTPS on the NAS connection. Somn does not permit unencrypted traffic."
            )
        } else {
            Log.e(TAG, "$message (${e.javaClass.simpleName})")
        }
    }

    /** Explicit port when present, else the scheme default — for origin comparison. */
    private fun effectivePort(url: URL): Int =
        if (url.port != -1) url.port else url.defaultPort

    internal var cleartextPolicyCheck: (String) -> Boolean = { host ->
        NetworkSecurityPolicy.getInstance()?.isCleartextTrafficPermitted(host) ?: false
    }

    internal var sslSocketFactoryProvider: () -> SSLSocketFactory = {
        SSLSocketFactory.getDefault() as SSLSocketFactory
    }

    internal fun isCleartextAllowed(url: URL): Boolean {
        val host = url.host
        if (host == "localhost" || host == "127.0.0.1" || host == "::1") return true
        // Fail closed (P2-18): an unreadable platform policy must never silently
        // permit unencrypted credential-bearing traffic.
        return try {
            cleartextPolicyCheck(host)
        } catch (_: Throwable) {
            false
        }
    }

    private suspend fun basicAuthHeader(config: NasConfig): String? {
        if (config.username.isBlank()) return null
        val password = passwordProvider() ?: ""
        val credentialsBytes = "${config.username}:$password".toByteArray(Charsets.UTF_8)
        val encoded = java.util.Base64.getEncoder().encodeToString(credentialsBytes)
        return "Basic $encoded"
    }

    private suspend fun openConnection(url: String, method: String, config: NasConfig): HttpURLConnection {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.requestMethod = method
        conn.connectTimeout = CONNECT_TIMEOUT
        conn.readTimeout = READ_TIMEOUT

        basicAuthHeader(config)?.let { auth ->
            conn.setRequestProperty("Authorization", auth)
        }
        return conn
    }

    internal data class WebDavResponse(val code: Int, val headers: Map<String, String>, val body: ByteArray)

    /**
     * Java and Android [HttpURLConnection] reject WebDAV methods (`MKCOL`, `PROPFIND`) in
     * `setRequestMethod` with `ProtocolException`. Issuing those short control requests directly
     * over a socket/SSLSocket keeps HTTPS certificate + hostname verification intact while working
     * on both Android and JVM tests.
     */
    internal suspend fun executeWebDavMethod(
        urlString: String,
        method: String,
        config: NasConfig,
        extraHeaders: Map<String, String> = emptyMap(),
        maxBodyBytes: Long = 64L * 1024,
        redirectsRemaining: Int = 2
    ): WebDavResponse {
        val url = URL(urlString)
        val isHttps = url.protocol.equals("https", ignoreCase = true)
        if (!isHttps && !isCleartextAllowed(url)) {
            throw IOException("Cleartext HTTP traffic to ${url.host} not permitted")
        }
        val port = if (url.port != -1) url.port else url.defaultPort
        val hostHeader = if (url.port != -1 && url.port != url.defaultPort) {
            "${url.host}:$port"
        } else {
            url.host
        }
        val rawPath = url.path.ifEmpty { "/" }
        val requestTarget = if (url.query.isNullOrEmpty()) rawPath else "$rawPath?${url.query}"

        val socket: Socket = if (isHttps) {
            val sslSocket = sslSocketFactoryProvider()
                .createSocket() as SSLSocket
            try {
                sslSocket.connect(InetSocketAddress(url.host, port), CONNECT_TIMEOUT)
                sslSocket.soTimeout = READ_TIMEOUT
                sslSocket.startHandshake()
                val verified = HttpsURLConnection.getDefaultHostnameVerifier()
                    .verify(url.host, sslSocket.session)
                if (!verified) {
                    throw javax.net.ssl.SSLPeerUnverifiedException(
                        "Hostname ${url.host} not verified"
                    )
                }
            } catch (t: Throwable) {
                try {
                    sslSocket.close()
                } catch (_: Throwable) {
                }
                throw t
            }
            sslSocket
        } else {
            Socket().apply {
                connect(InetSocketAddress(url.host, port), CONNECT_TIMEOUT)
                soTimeout = READ_TIMEOUT
            }
        }

        val response = socket.use { sock ->
            val out = BufferedOutputStream(sock.getOutputStream())
            val req = StringBuilder().apply {
                append("$method $requestTarget HTTP/1.1\r\n")
                append("Host: $hostHeader\r\n")
                basicAuthHeader(config)?.let { append("Authorization: $it\r\n") }
                for ((k, v) in extraHeaders) {
                    append("$k: $v\r\n")
                }
                append("Content-Length: 0\r\n")
                append("Connection: close\r\n\r\n")
            }
            out.write(req.toString().toByteArray(Charsets.ISO_8859_1))
            out.flush()

            val input = BufferedInputStream(sock.getInputStream())
            val statusLine = readAsciiLine(input) ?: throw EOFException("Empty HTTP response")
            val code = statusLine.split(' ').getOrNull(1)?.toIntOrNull()
                ?: throw IOException("Malformed HTTP status line: $statusLine")

            val headers = linkedMapOf<String, String>()
            while (true) {
                val line = readAsciiLine(input) ?: break
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon > 0) {
                    headers[line.substring(0, colon).trim().lowercase()] =
                        line.substring(colon + 1).trim()
                }
            }

            val body = readHttpBody(input, method, code, headers, maxBodyBytes)
            WebDavResponse(code, headers, body)
        }

        if (response.code in listOf(301, 302, 307, 308) && redirectsRemaining > 0) {
            val location = response.headers["location"]
            if (!location.isNullOrBlank()) {
                val resolved = URL(url, location)
                // Never downgrade HTTPS redirects to plain HTTP.
                if (isHttps && !resolved.protocol.equals("https", ignoreCase = true)) {
                    return response
                }
                // P1-8: never carry Basic credentials to a different origin. A
                // cross-host/cross-port redirect is refused outright; same-origin
                // redirects (the common trailing-slash/colleciton shape) keep auth.
                val sameOrigin =
                    resolved.protocol.equals(url.protocol, ignoreCase = true) &&
                        resolved.host.equals(url.host, ignoreCase = true) &&
                        effectivePort(resolved) == effectivePort(url)
                if (!sameOrigin) {
                    throw IOException(
                        "Refusing cross-origin WebDAV redirect from ${url.host} to ${resolved.host}"
                    )
                }
                return executeWebDavMethod(
                    resolved.toString(),
                    method,
                    config,
                    extraHeaders,
                    maxBodyBytes,
                    redirectsRemaining - 1
                )
            }
        }
        return response
    }

    private fun readAsciiLine(input: InputStream): String? {
        val bytes = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b == -1) {
                return if (bytes.size() == 0) null else bytes.toString(Charsets.ISO_8859_1.name())
            }
            if (b == '\n'.code) {
                val raw = bytes.toByteArray()
                val len = if (raw.isNotEmpty() && raw.last() == '\r'.code.toByte()) raw.size - 1 else raw.size
                return String(raw, 0, len, Charsets.ISO_8859_1)
            }
            bytes.write(b)
        }
    }

    private fun readHttpBody(
        input: InputStream,
        method: String,
        code: Int,
        headers: Map<String, String>,
        maxBytes: Long
    ): ByteArray {
        if (method == "HEAD" || code == 204 || code == 304 || code in 100..199) {
            return ByteArray(0)
        }
        val transferEncoding = headers["transfer-encoding"]?.lowercase()
        val out = ByteArrayOutputStream()
        if (transferEncoding?.contains("chunked") == true) {
            while (true) {
                val sizeLine = readAsciiLine(input) ?: break
                val chunkSize = sizeLine.substringBefore(';').trim().toIntOrNull(16) ?: break
                if (chunkSize == 0) break
                val remainingAllowed = (maxBytes - out.size()).coerceAtLeast(0L)
                val toRead = minOf(chunkSize.toLong(), remainingAllowed).toInt()
                if (toRead > 0) {
                    val buf = ByteArray(toRead)
                    var readTotal = 0
                    while (readTotal < toRead) {
                        val n = input.read(buf, readTotal, toRead - readTotal)
                        if (n <= 0) break
                        readTotal += n
                    }
                    out.write(buf, 0, readTotal)
                }
                if (chunkSize > toRead) {
                    var skipLeft = (chunkSize - toRead).toLong()
                    val skipBuf = ByteArray(1024)
                    while (skipLeft > 0) {
                        val n = input.read(skipBuf, 0, minOf(skipLeft, skipBuf.size.toLong()).toInt())
                        if (n <= 0) break
                        skipLeft -= n
                    }
                }
                readAsciiLine(input) // Trailing CRLF after chunk.
            }
            return out.toByteArray()
        }

        val contentLength = headers["content-length"]?.toLongOrNull()
        val limit = if (contentLength != null && contentLength >= 0) minOf(contentLength, maxBytes) else maxBytes
        val buf = ByteArray(4096)
        var total = 0L
        while (total < limit) {
            val n = input.read(buf, 0, minOf(buf.size.toLong(), limit - total).toInt())
            if (n <= 0) break
            out.write(buf, 0, n)
            total += n
        }
        return out.toByteArray()
    }

    private suspend fun ensureCollectionPath(
        url: String,
        config: NasConfig
    ): Int = executeWebDavMethod(url, "MKCOL", config).code

    /**
     * WebDAV `PUT` does not implicitly create parent directories (`db/`, `clips/<sessionId>/`)
     * and standard RFC 4918 servers reject it with `409 Conflict` until every ancestor
     * collection exists via `MKCOL` (`201 Created` / `405 Method Not Allowed` = already exists).
     */
    private suspend fun ensureBasePathCollections(config: NasConfig): Boolean =
        ensureBasePathCollectionsCode(config) == null

    /**
     * The HTTP code that refused a base-path MKCOL, or null when every collection
     * exists. The connection probe reports this code instead of a bare failure.
     */
    private suspend fun ensureBasePathCollectionsCode(config: NasConfig): Int? {
        val baseSegments = pathSegments(config.path)
        if (baseSegments.isEmpty()) return null
        val rootConfig = config.copy(path = "")
        var currentUrl = buildBaseUrl(rootConfig).trimEnd('/')
        for (segment in baseSegments) {
            currentUrl = "$currentUrl/${encodePathSegment(segment)}"
            val code = ensureCollectionPath(currentUrl, config)
            if (code !in 200..299 && code != 405) {
                return code
            }
        }
        return null
    }

    /**
     * Real writability probe (1.11/F-B6): OPTIONS alone passed strict WebDAV servers
     * that then refused the PUTs backups depend on. After OPTIONS succeeds this
     * creates the configured base collections, PUTs a small random probe file under
     * the base path, GETs it back byte-for-byte, and DELETEs it (cleanup always runs
     * once the PUT succeeded). Each stage failure is reported with its HTTP code.
     */
    private suspend fun testWebDav(config: NasConfig): NasTestResult {
        // disconnect() used to only run on the success path, an exception from
        // conn.responseCode (network failure, the exact scenario a NAS sync worker frequently
        // hits) left the underlying socket connection leaked instead of released.
        var conn: HttpURLConnection? = null
        val optionsCode = try {
            val url = buildBaseUrl(config).let {
                if (pathSegments(config.path).isEmpty()) "$it/" else it
            }
            conn = openConnection(url, "OPTIONS", config)
            conn.responseCode
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) {
            logWebDavFailure("WebDAV test failed", config, e)
            return NasTestResult.Failure(NasTestResult.Stage.CONNECTION)
        } finally {
            conn?.disconnect()
        }
        if (optionsCode !in 200..299) {
            return NasTestResult.Failure(
                if (optionsCode == 401 || optionsCode == 403) {
                    NasTestResult.Stage.AUTH
                } else {
                    NasTestResult.Stage.CONNECTION
                },
                optionsCode
            )
        }

        val mkcolCode = try {
            ensureBasePathCollectionsCode(config)
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) {
            logWebDavFailure("WebDAV test folder creation failed", config, e)
            return NasTestResult.Failure(NasTestResult.Stage.CONNECTION)
        }
        if (mkcolCode != null) {
            return NasTestResult.Failure(NasTestResult.Stage.MKCOL, mkcolCode)
        }

        val probeName = ".somn-probe-${java.util.UUID.randomUUID()}"
        val payload = "somn-connection-probe-${java.util.UUID.randomUUID()}"
            .toByteArray(Charsets.UTF_8)
        val putCode = try {
            putWebDav(config, probeName, ByteArrayInputStream(payload), payload.size.toLong())
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) {
            logWebDavFailure("WebDAV test upload failed", config, e)
            return NasTestResult.Failure(NasTestResult.Stage.CONNECTION)
        }
        if (putCode !in 200..299) {
            return NasTestResult.Failure(NasTestResult.Stage.PUT, putCode)
        }

        var result: NasTestResult = NasTestResult.Success
        try {
            val (getCode, body) = getWebDav(config, probeName)
            result = when {
                getCode in 200..299 && body.contentEquals(payload) -> NasTestResult.Success
                getCode in 200..299 -> NasTestResult.Failure(NasTestResult.Stage.VERIFY)
                else -> NasTestResult.Failure(NasTestResult.Stage.GET, getCode)
            }
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) {
            logWebDavFailure("WebDAV test read-back failed", config, e)
            result = NasTestResult.Failure(NasTestResult.Stage.CONNECTION)
        }

        // Cleanup always runs once the probe exists, whatever the read-back said.
        try {
            val deleteCode = deleteWebDavCode(config, probeName)
            if (result == NasTestResult.Success && deleteCode !in 200..299) {
                result = NasTestResult.Failure(NasTestResult.Stage.DELETE, deleteCode)
            }
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) {
            logWebDavFailure("WebDAV test cleanup failed", config, e)
            if (result == NasTestResult.Success) {
                result = NasTestResult.Failure(NasTestResult.Stage.DELETE)
            }
        }
        return result
    }

    /** One PUT round-trip returning the HTTP code; shared by uploads and the probe. */
    private suspend fun putWebDav(
        config: NasConfig,
        remotePath: String,
        data: InputStream,
        length: Long
    ): Int {
        var conn: HttpURLConnection? = null
        return try {
            val url = buildTargetUrl(config, remotePath)
            conn = openConnection(url, "PUT", config)
            conn.doOutput = true
            if (length > 0) conn.setFixedLengthStreamingMode(length)
            conn.setRequestProperty("Content-Type", "application/octet-stream")

            BufferedOutputStream(conn.outputStream).use { out ->
                data.copyTo(out, bufferSize = 8192)
                out.flush()
            }

            conn.responseCode
        } finally {
            conn?.disconnect()
        }
    }

    /** One GET round-trip returning the HTTP code and a bounded body. */
    private suspend fun getWebDav(config: NasConfig, remotePath: String): Pair<Int, ByteArray> {
        var conn: HttpURLConnection? = null
        return try {
            val url = buildTargetUrl(config, remotePath)
            conn = openConnection(url, "GET", config)
            val code = conn.responseCode
            val body = if (code in 200..299) {
                BoundedInputStream(conn.inputStream, PROBE_MAX_BYTES).readBytes()
            } else {
                ByteArray(0)
            }
            code to body
        } finally {
            conn?.disconnect()
        }
    }

    private suspend fun uploadWebDav(
        config: NasConfig,
        remotePath: String,
        data: InputStream,
        length: Long
    ): NasUploadResult {
        try {
            ensureWebDavCollectionsDetailed(config, remotePath)?.let { return it }
            val code = putWebDav(config, remotePath, data, length)
            if (code !in 200..299) {
                Log.e(TAG, "WebDAV upload rejected (HTTP $code)")
                return NasUploadResult.Failure(NasTestResult.Stage.PUT, code)
            }
            // P1-3: a 2xx PUT alone does not prove the server stored every byte.
            // When the server answers HEAD with a Content-Length, an explicit
            // mismatch is a failed upload — never mark it synced on faith.
            val (headCode, headLength) = headWebDav(config, remotePath)
            if (headCode in 200..299 && headLength >= 0 && headLength != length) {
                Log.e(TAG, "WebDAV upload size mismatch: sent $length, server holds $headLength")
                return NasUploadResult.Failure(NasTestResult.Stage.VERIFY, headCode)
            }
            return NasUploadResult.Success
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            logWebDavFailure("WebDAV upload failed", config, e)
            return NasUploadResult.Failure(NasTestResult.Stage.CONNECTION)
        }
    }

    /**
     * One HEAD round-trip: HTTP code plus the advertised Content-Length (-1 when absent).
     * Goes through the raw-socket path like MKCOL/PROPFIND: header parsing is ours,
     * so the length is read exactly as sent.
     */
    private suspend fun headWebDav(config: NasConfig, remotePath: String): Pair<Int, Long> {
        val url = buildTargetUrl(config, remotePath)
        val response = executeWebDavMethod(url, "HEAD", config)
        val length = response.headers["content-length"]?.toLongOrNull() ?: -1L
        return response.code to length
    }

    /**
     * Collection-ensuring variant of [ensureWebDavCollections] that reports the
     * refusing HTTP code instead of a bare boolean (P1-9).
     */
    private suspend fun ensureWebDavCollectionsDetailed(
        config: NasConfig,
        remotePath: String
    ): NasUploadResult.Failure? {
        val parentSegments = pathSegments(remotePath).dropLast(1)
        if (parentSegments.isEmpty()) return null

        var currentUrl = buildBaseUrl(config).trimEnd('/')
        var ensuredBase = false
        for (segment in parentSegments) {
            currentUrl = "$currentUrl/${encodePathSegment(segment)}"
            var code = ensureCollectionPath(currentUrl, config)
            if (code == 409 && !ensuredBase && pathSegments(config.path).isNotEmpty()) {
                ensuredBase = true
                if (ensureBasePathCollections(config)) {
                    code = ensureCollectionPath(currentUrl, config)
                }
            }
            if (code !in 200..299 && code != 405) {
                Log.e(TAG, "WebDAV MKCOL rejected (HTTP $code)")
                return NasUploadResult.Failure(NasTestResult.Stage.MKCOL, code)
            }
        }
        return null
    }

    private suspend fun listWebDav(config: NasConfig, remotePath: String): List<String> {
        return try {
            val url = buildTargetUrl(config, remotePath)
            val response = executeWebDavMethod(
                urlString = url,
                method = "PROPFIND",
                config = config,
                extraHeaders = mapOf(
                    "Depth" to "1",
                    "Content-Type" to "application/xml"
                ),
                maxBodyBytes = MAX_LISTING_BYTES
            )
            if (response.code !in 200..299) {
                return emptyList()
            }

            val body = String(response.body, Charsets.UTF_8)

            val hrefRegex = Regex("<(?:D:)?href>(.*?)</(?:D:)?href>", RegexOption.IGNORE_CASE)
            hrefRegex.findAll(body)
                .map {
                    val segment = it.groupValues[1].trimEnd('/').substringAfterLast('/')
                    URLDecoder.decode(segment.replace("+", "%2B"), Charsets.UTF_8.name())
                }
                .filter { it.isNotBlank() }
                .toList()
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) {
            logWebDavFailure("WebDAV list failed", config, e)
            emptyList()
        }
    }

    private suspend fun deleteWebDav(config: NasConfig, remotePath: String): Boolean {
        return try {
            deleteWebDavCode(config, remotePath) in 200..299
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) {
            logWebDavFailure("WebDAV delete failed", config, e)
            false
        }
    }

    /** One DELETE round-trip returning the HTTP code; shared by deletes and the probe. */
    private suspend fun deleteWebDavCode(config: NasConfig, remotePath: String): Int {
        var conn: HttpURLConnection? = null
        return try {
            val url = buildTargetUrl(config, remotePath)
            conn = openConnection(url, "DELETE", config)
            conn.responseCode
        } finally {
            conn?.disconnect()
        }
    }
}
