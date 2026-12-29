package dev.vic41148.somn.core.data.backup

import com.google.common.truth.Truth.assertThat
import dev.vic41148.somn.core.domain.model.NasConfig
import org.junit.Assert.fail
import org.junit.Test

/**
 * Regression cover for the WebDAV credential leak: the scheme used to be inferred from the port,
 * so any NAS not on 443 was contacted over plain HTTP and its Basic-auth header went out in the
 * clear. The scheme must now follow [NasConfig.useHttps] and nothing else.
 */
class NasBaseUrlTest {

    private fun config(
        port: Int,
        useHttps: Boolean,
        host: String = "nas.local",
        path: String = "somn"
    ) = NasConfig(host = host, path = path, port = port, useHttps = useHttps)

    @Test
    fun `a non-standard port stays on https`() {
        // The exact case that used to leak: 8443 is not 443, so the old code fell back to http.
        val url = NasClientImpl.buildBaseUrl(config(port = 8443, useHttps = true))

        assertThat(url).isEqualTo("https://nas.local:8443/somn")
    }

    @Test
    fun `port 5005 stays on https`() {
        assertThat(NasClientImpl.buildBaseUrl(config(port = 5005, useHttps = true)))
            .startsWith("https://")
    }

    @Test
    fun `https on its default port omits the port suffix`() {
        assertThat(NasClientImpl.buildBaseUrl(config(port = 443, useHttps = true)))
            .isEqualTo("https://nas.local/somn")
    }

    @Test
    fun `http on its default port omits the port suffix`() {
        assertThat(NasClientImpl.buildBaseUrl(config(port = 80, useHttps = false)))
            .isEqualTo("http://nas.local/somn")
    }

    @Test
    fun `plain http is only ever used when the user explicitly asked for it`() {
        assertThat(NasClientImpl.buildBaseUrl(config(port = 8080, useHttps = false)))
            .isEqualTo("http://nas.local:8080/somn")
    }

    @Test
    fun `port 443 with https disabled is still http`() {
        // Symmetry check: the port must not override the explicit choice in either direction.
        assertThat(NasClientImpl.buildBaseUrl(config(port = 443, useHttps = false)))
            .startsWith("http://")
    }

    @Test
    fun `a leading slash on the path does not produce a double slash`() {
        assertThat(NasClientImpl.buildBaseUrl(config(port = 443, useHttps = true, path = "/somn")))
            .isEqualTo("https://nas.local/somn")
    }

    @Test
    fun `a fresh config defaults to https`() {
        // The default matters as much as the logic: an unconfigured NAS must not start out
        // unencrypted just because the user never opened the toggle.
        assertThat(NasConfig().useHttps).isTrue()
        assertThat(NasClientImpl.buildBaseUrl(NasConfig(host = "nas.local", path = "somn")))
            .startsWith("https://")
    }

    @Test
    fun `trailing slashes and spaces are normalized and encoded without double slashes`() {
        val cfg = config(port = 443, useHttps = true, path = "/my backups/somn/")
        assertThat(NasClientImpl.buildBaseUrl(cfg))
            .isEqualTo("https://nas.local/my%20backups/somn")
        assertThat(NasClientImpl.buildTargetUrl(cfg, "/db/snap 1.db.enc"))
            .isEqualTo("https://nas.local/my%20backups/somn/db/snap%201.db.enc")
        assertThat(NasClientImpl.buildTargetUrl(config(port = 443, useHttps = true, path = "/"), "db/snap.enc"))
            .isEqualTo("https://nas.local/db/snap.enc")
    }

    // -- E1 validation hardening -------------------------------------------

    private fun assertInvalid(block: () -> Unit) {
        try {
            block()
            fail("expected IllegalArgumentException")
        } catch (_: IllegalArgumentException) {
            // Expected: validation refused the config before any URL was built.
        }
    }

    @Test
    fun `lan ipv4 handles and single label hosts stay valid`() {
        assertThat(NasClientImpl.buildBaseUrl(config(port = 5005, useHttps = true, host = "192.168.1.20")))
            .isEqualTo("https://192.168.1.20:5005/somn")
        assertThat(NasClientImpl.buildBaseUrl(config(port = 443, useHttps = true, host = "nas")))
            .isEqualTo("https://nas/somn")
        assertThat(NasClientImpl.buildBaseUrl(config(port = 443, useHttps = true, host = "nas.local.")))
            .isEqualTo("https://nas.local./somn")
        assertThat(NasClientImpl.buildBaseUrl(config(port = 1, useHttps = true)))
            .isEqualTo("https://nas.local:1/somn")
        assertThat(NasClientImpl.buildBaseUrl(config(port = 65535, useHttps = true)))
            .isEqualTo("https://nas.local:65535/somn")
        NasClientImpl.validateConfig(config(port = 443, useHttps = true, host = "[fe80::1%25en0]"))
    }

    @Test
    fun `blank and whitespace or control bearing hosts are rejected`() {
        assertInvalid { NasClientImpl.buildBaseUrl(config(port = 443, useHttps = true, host = "")) }
        assertInvalid { NasClientImpl.buildBaseUrl(config(port = 443, useHttps = true, host = "   ")) }
        assertInvalid { NasClientImpl.buildBaseUrl(config(port = 443, useHttps = true, host = " nas.local")) }
        assertInvalid { NasClientImpl.buildBaseUrl(config(port = 443, useHttps = true, host = "nas.local ")) }
        assertInvalid { NasClientImpl.buildBaseUrl(config(port = 443, useHttps = true, host = "nas .local")) }
        assertInvalid { NasClientImpl.buildBaseUrl(config(port = 443, useHttps = true, host = "nas\tlocal")) }
        assertInvalid { NasClientImpl.buildBaseUrl(config(port = 443, useHttps = true, host = "nas\u0001local")) }
        assertInvalid { NasClientImpl.buildBaseUrl(config(port = 443, useHttps = true, host = "nas\u0000local")) }
    }

    @Test
    fun `scheme userinfo query fragment and path injection in the host are rejected`() {
        assertInvalid { NasClientImpl.buildBaseUrl(config(port = 443, useHttps = true, host = "https://nas.local")) }
        assertInvalid { NasClientImpl.buildBaseUrl(config(port = 443, useHttps = true, host = "http://nas.local")) }
        assertInvalid { NasClientImpl.buildBaseUrl(config(port = 443, useHttps = true, host = "user@nas.local")) }
        assertInvalid { NasClientImpl.buildBaseUrl(config(port = 443, useHttps = true, host = "user:pass@nas.local")) }
        assertInvalid { NasClientImpl.buildBaseUrl(config(port = 443, useHttps = true, host = "nas.local?admin=true")) }
        assertInvalid { NasClientImpl.buildBaseUrl(config(port = 443, useHttps = true, host = "nas.local#frag")) }
        assertInvalid { NasClientImpl.buildBaseUrl(config(port = 443, useHttps = true, host = "nas.local/somn")) }
        assertInvalid { NasClientImpl.buildBaseUrl(config(port = 443, useHttps = true, host = "/nas.local")) }
        assertInvalid { NasClientImpl.buildBaseUrl(config(port = 443, useHttps = true, host = "nas\\local")) }
    }

    @Test
    fun `smuggled ports and malformed bracketed hosts are rejected`() {
        assertInvalid { NasClientImpl.buildBaseUrl(config(port = 443, useHttps = true, host = "nas.local:8443")) }
        assertInvalid { NasClientImpl.buildBaseUrl(config(port = 443, useHttps = true, host = "[nas.local:8443]")) }
        assertInvalid { NasClientImpl.buildBaseUrl(config(port = 443, useHttps = true, host = "[nas.local]")) }
        assertInvalid { NasClientImpl.buildBaseUrl(config(port = 443, useHttps = true, host = "[::1")) }
        assertInvalid { NasClientImpl.buildBaseUrl(config(port = 443, useHttps = true, host = "::1]")) }
        assertInvalid { NasClientImpl.buildBaseUrl(config(port = 443, useHttps = true, host = "[]")) }
        assertInvalid { NasClientImpl.buildBaseUrl(config(port = 443, useHttps = true, host = "gg::1")) }
    }

    @Test
    fun `malformed dns names and ipv4 octets past 255 are rejected`() {
        assertInvalid { NasClientImpl.buildBaseUrl(config(port = 443, useHttps = true, host = ".nas.local")) }
        assertInvalid { NasClientImpl.buildBaseUrl(config(port = 443, useHttps = true, host = "nas..local")) }
        assertInvalid { NasClientImpl.buildBaseUrl(config(port = 443, useHttps = true, host = "nas.local..")) }
        assertInvalid { NasClientImpl.buildBaseUrl(config(port = 443, useHttps = true, host = "-nas.local")) }
        assertInvalid { NasClientImpl.buildBaseUrl(config(port = 443, useHttps = true, host = "nas-.local")) }
        assertInvalid { NasClientImpl.buildBaseUrl(config(port = 443, useHttps = true, host = "999.1.1.1")) }
        assertInvalid { NasClientImpl.buildBaseUrl(config(port = 443, useHttps = true, host = "192.168.1.256")) }
        assertInvalid {
            NasClientImpl.buildBaseUrl(
                config(port = 443, useHttps = true, host = "a".repeat(64) + ".local")
            )
        }
    }

    @Test
    fun `ports outside 1 to 65535 are rejected`() {
        assertInvalid { NasClientImpl.buildBaseUrl(config(port = 0, useHttps = true)) }
        assertInvalid { NasClientImpl.buildBaseUrl(config(port = -1, useHttps = true)) }
        assertInvalid { NasClientImpl.buildBaseUrl(config(port = 65536, useHttps = true)) }
        assertInvalid { NasClientImpl.buildBaseUrl(config(port = 70000, useHttps = true)) }
        assertInvalid { NasClientImpl.validateConfig(NasConfig(host = "nas.local", path = "somn", port = 0)) }
    }

    @Test
    fun `traversal and control characters in base and remote paths are rejected`() {
        assertInvalid { NasClientImpl.buildBaseUrl(config(port = 443, useHttps = true, path = "../somn")) }
        assertInvalid { NasClientImpl.buildBaseUrl(config(port = 443, useHttps = true, path = "somn/../etc")) }
        assertInvalid { NasClientImpl.buildBaseUrl(config(port = 443, useHttps = true, path = "..")) }
        assertInvalid { NasClientImpl.buildBaseUrl(config(port = 443, useHttps = true, path = "somn/./backups")) }
        assertInvalid { NasClientImpl.buildBaseUrl(config(port = 443, useHttps = true, path = "somn/%2e%2e/etc")) }
        assertInvalid { NasClientImpl.buildBaseUrl(config(port = 443, useHttps = true, path = "somn/%2E./etc")) }
        assertInvalid { NasClientImpl.buildBaseUrl(config(port = 443, useHttps = true, path = "somn\u0000backups")) }
        assertInvalid { NasClientImpl.buildBaseUrl(config(port = 443, useHttps = true, path = "somn\nbackups")) }
        assertInvalid {
            NasClientImpl.buildTargetUrl(config(port = 443, useHttps = true), "db/../../escape.enc")
        }
        assertInvalid {
            NasClientImpl.buildTargetUrl(config(port = 443, useHttps = true), "../escape.enc")
        }
        assertInvalid {
            NasClientImpl.buildTargetUrl(config(port = 443, useHttps = true), "db/%2e%2e/escape.enc")
        }
        assertInvalid {
            NasClientImpl.buildTargetUrl(config(port = 443, useHttps = true), "db/escape\u0000.enc")
        }
    }
}
