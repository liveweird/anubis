package ch.nokillswit.anubis.server

import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.security.GeneralSecurityException
import java.security.KeyStore

/** The key the https connector serves: a loaded PKCS#12 [keyStore] and the [alias] of its first key entry. */
class TlsIdentity(val keyStore: KeyStore, val alias: String)

/** Loads the https connector's keystore. Every refusal is one line that names the variable or file at fault, never the password. */
object Tls {
    /** The protocols the connector offers: TLS 1.2 and 1.3, nothing older. */
    val PROTOCOLS = listOf("TLSv1.3", "TLSv1.2")

    /**
     * The first key entry of the PKCS#12 file [config] names (so the alias, which mkcert and keytool pick differently, does not
     * matter). The private key must open with the same password, as PKCS#12 stores have it.
     */
    fun load(config: TlsConfig): TlsIdentity {
        val password = config.keystorePassword.toCharArray()
        val keyStore = open(config, password)
        val alias = keyStore.aliases().asSequence().firstOrNull { keyStore.isKeyEntry(it) }
            ?: throw ConfigException("${AppConfig.TLS_KEYSTORE}: ${config.keystore} holds no private key")
        try {
            keyStore.getKey(alias, password)
        } catch (_: GeneralSecurityException) {
            throw ConfigException(
                "${AppConfig.TLS_KEYSTORE}: the private key in ${config.keystore} does not open with ${AppConfig.TLS_KEYSTORE_PASSWORD}",
            )
        }
        return TlsIdentity(keyStore, alias)
    }

    private fun open(config: TlsConfig, password: CharArray): KeyStore {
        // runCatching on purpose: a keystore file is untrusted input, and whatever the JDK's parser throws on it (an IOException for a
        // wrong password or a damaged file, a security exception for a bad certificate, a runtime one for a malformed structure) is
        // the same refusal.
        return runCatching {
            KeyStore.getInstance("PKCS12").also { store -> Files.newInputStream(config.keystore).use { store.load(it, password) } }
        }.getOrElse { failure ->
            throw ConfigException(
                if (failure is NoSuchFileException) {
                    "${AppConfig.TLS_KEYSTORE}: no such file (${config.keystore})"
                } else {
                    "${AppConfig.TLS_KEYSTORE}: ${config.keystore} cannot be read as a PKCS#12 keystore " +
                        "(wrong ${AppConfig.TLS_KEYSTORE_PASSWORD}, or not one)"
                },
            )
        }
    }
}
