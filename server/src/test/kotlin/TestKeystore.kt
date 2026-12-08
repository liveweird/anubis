package ch.nokillswit.anubis.server

import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.security.KeyStore
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory

/**
 * A PKCS#12 keystore with one self-signed key for 127.0.0.1, made by the JDK's own `keytool` the first time a test asks and removed
 * when the JVM exits: no key is ever committed.
 */
object TestKeystore {
    const val PASSWORD = "changeit"
    const val ALIAS = "anubis-test"

    /** The generated keystore's file. */
    val file: Path by lazy { generate() }

    /** The keystore, loaded. */
    fun keyStore(): KeyStore = load(file, PASSWORD)

    fun load(path: Path, password: String): KeyStore =
        KeyStore.getInstance("PKCS12").also { store -> Files.newInputStream(path).use { store.load(it, password.toCharArray()) } }

    /** A TLS client context that trusts exactly the generated certificate, and nothing else. */
    fun trustingOnlyTheCertificate(): SSLContext {
        val trust = KeyStore.getInstance("PKCS12").apply {
            load(null, null)
            setCertificateEntry("only", keyStore().getCertificate(ALIAS) as X509Certificate)
        }
        val factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(trust) }
        return SSLContext.getInstance("TLS").apply { init(null, factory.trustManagers, null) }
    }

    private fun generate(): Path {
        val dir = Files.createTempDirectory("anubis-keystore").toFile().apply { deleteOnExit() }
        val target = File(dir, "app.p12").apply { deleteOnExit() }
        val keytool = Path.of(System.getProperty("java.home"), "bin", "keytool").toString()
        val process = ProcessBuilder(
            keytool, "-genkeypair", "-alias", ALIAS, "-keyalg", "EC", "-groupname", "secp256r1", "-validity", "2",
            "-dname", "CN=anubis.test", "-ext", "san=ip:127.0.0.1", "-storetype", "PKCS12",
            "-keystore", target.path, "-storepass", PASSWORD,
        ).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()
        check(process.waitFor() == 0) { "keytool failed: $output" }
        return target.toPath()
    }
}
