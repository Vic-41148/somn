package dev.vic41148.somn.core.data.backup

import java.io.InputStream
import java.io.OutputStream
import java.security.Key
import java.security.KeyStore
import java.security.KeyStoreSpi
import java.security.Provider
import java.security.SecureRandom
import java.security.Security
import java.security.cert.Certificate
import java.util.Collections
import java.util.Date
import java.util.Enumeration
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec

/**
 * In-memory AndroidKeyStore stand-in for Robolectric unit tests exercising
 * [EncryptionUtils]-sealed DataStore preferences.
 */
internal object TestAndroidKeyStore {

    private const val PROVIDER_NAME = "AndroidKeyStore"

    class FakeKeyStoreSpi : KeyStoreSpi() {
        override fun engineGetKey(alias: String, password: CharArray?): Key? = keys[alias]
        override fun engineGetEntry(
            alias: String,
            password: KeyStore.ProtectionParameter?
        ): KeyStore.Entry? = keys[alias]?.let { KeyStore.SecretKeyEntry(it) }

        override fun engineSetKeyEntry(
            alias: String,
            key: Key?,
            password: CharArray?,
            chain: Array<out Certificate>?
        ) {
            if (key is SecretKey) keys[alias] = key
        }

        override fun engineSetKeyEntry(
            alias: String,
            key: ByteArray?,
            chain: Array<out Certificate>?
        ) = Unit

        override fun engineSetCertificateEntry(alias: String, cert: Certificate?) = Unit
        override fun engineDeleteEntry(alias: String) {
            keys.remove(alias)
        }

        override fun engineAliases(): Enumeration<String> = Collections.enumeration(keys.keys)
        override fun engineContainsAlias(alias: String): Boolean = keys.containsKey(alias)
        override fun engineSize(): Int = keys.size
        override fun engineIsKeyEntry(alias: String): Boolean = keys.containsKey(alias)
        override fun engineIsCertificateEntry(alias: String): Boolean = false
        override fun engineGetCertificateAlias(cert: Certificate?): String? = null
        override fun engineGetCreationDate(alias: String): Date = Date()
        override fun engineGetCertificate(alias: String): Certificate? = null
        override fun engineGetCertificateChain(alias: String): Array<Certificate>? = null
        override fun engineLoad(stream: InputStream?, password: CharArray?) = Unit
        override fun engineStore(stream: OutputStream?, password: CharArray?) = Unit

        companion object {
            val keys: MutableMap<String, SecretKey> = mutableMapOf<String, SecretKey>().apply {
                val bytes = ByteArray(32)
                SecureRandom().nextBytes(bytes)
                put("somn_backup_key", SecretKeySpec(bytes, "AES"))
            }
        }
    }

    private class FakeProvider : Provider(PROVIDER_NAME, 1.0, "in-memory test provider") {
        init {
            putService(
                Service(
                    this,
                    "KeyStore",
                    PROVIDER_NAME,
                    FakeKeyStoreSpi::class.java.name,
                    null,
                    null
                )
            )
        }
    }

    fun install() {
        if (Security.getProvider(PROVIDER_NAME) == null) {
            Security.addProvider(FakeProvider())
        }
    }

    fun uninstall() {
        Security.removeProvider(PROVIDER_NAME)
    }
}
