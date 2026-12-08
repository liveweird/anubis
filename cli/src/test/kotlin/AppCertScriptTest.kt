package ch.nokillswit.anubis.cli

import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.time.Duration
import java.util.concurrent.TimeUnit
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * `scripts/app.sh cert` (0.18.1): a self-signed certificate for anubis.localhost only, made with the JDK's keytool; no certificate
 * authority anywhere. A stub JDK (by JAVA_HOME) records keytool's arguments; one test runs the real keytool and reads what it made.
 * Every file the script touches, and HOME, point into a temporary directory; a stub `docker` first on PATH records any call.
 */
class AppCertScriptTest {
    private val repo = File(System.getProperty("repo.root"))
    private val tmp: Path = Files.createTempDirectory("anubis-app-cert")
    private val tlsDir = tmp.resolve("config/tls")
    private val keystore = tlsDir.resolve("anubis.localhost.p12")
    private val certificate = tlsDir.resolve("anubis.localhost.crt")
    private val keytoolCalls = tmp.resolve("keytool.calls")
    private val dockerCalls = tmp.resolve("docker.calls")

    @AfterTest
    fun `remove the temporary directory`() {
        tmp.toFile().deleteRecursively()
    }

    private data class Result(val code: Int, val out: String, val err: String)

    private fun cert(javaHome: String, path: String = "${stubBin()}:${System.getenv("PATH")}", exit: String? = null): Result {
        val out = tmp.resolve("out.txt").toFile()
        val err = tmp.resolve("err.txt").toFile()
        val process = ProcessBuilder("bash", "scripts/app.sh", "cert").directory(repo).redirectOutput(out).redirectError(err).apply {
            environment().apply {
                keys.filter { it.startsWith("ANUBIS_") || it.startsWith("STUB_") }.forEach { remove(it) }
                put("HOME", tmp.toString())
                put("PATH", path)
                put("JAVA_HOME", javaHome)
                put("ANUBIS_APP_TLS_DIR", tlsDir.toString())
                if (exit != null) put("STUB_KEYTOOL_EXIT", exit)
            }
        }.start()
        assertTrue(process.waitFor(60, TimeUnit.SECONDS), "app.sh cert did not finish")
        return Result(process.exitValue(), out.readText(), err.readText())
    }

    /** A directory with a `docker` that only records it was called: `cert` never needs docker. */
    private fun stubBin(): Path {
        val dir = tmp.resolve("stub-bin")
        val docker = dir.resolve("docker")
        if (!docker.exists()) {
            Files.createDirectories(dir)
            docker.writeText("#!/bin/bash\necho \"${'$'}*\" >> \"$dockerCalls\"\n")
            docker.toFile().setExecutable(true)
        }
        return dir
    }

    /** A JAVA_HOME whose `bin/keytool` records its arguments and umask, and makes the files it is asked for. */
    private fun stubJdk(): String {
        val home = tmp.resolve("stub-jdk")
        val keytool = home.resolve("bin/keytool")
        if (!keytool.exists()) {
            Files.createDirectories(keytool.parent)
            keytool.writeText(
                """
                #!/bin/bash
                echo "${'$'}* | umask $(umask)" >> "$keytoolCalls"
                [ -z "${'$'}{STUB_KEYTOOL_EXIT:-}" ] || { echo "stub keytool failed" >&2; exit "${'$'}STUB_KEYTOOL_EXIT"; }
                echo "stub keytool chatter" >&2
                while [ "${'$'}#" -gt 0 ]; do
                  case "${'$'}1" in
                    -exportcert) op=export ;;
                    -keystore) [ "${'$'}{op:-}" = export ] || echo "stub p12" > "${'$'}2" ;;
                    -file) echo "stub crt" > "${'$'}2" ;;
                  esac
                  shift
                done
                """.trimIndent() + "\n",
            )
            keytool.toFile().setExecutable(true)
        }
        return home.toString()
    }

    /** A PATH with `dirname` and `id` only: no keytool, no mise. */
    private fun bare(): String {
        val bare = Files.createDirectories(tmp.resolve("bare-bin"))
        listOf("dirname", "id").forEach { Files.createSymbolicLink(bare.resolve(it), Path.of("/usr/bin/$it")) }
        return bare.toString()
    }

    private fun mode(path: Path) = PosixFilePermissions.toString(Files.getPosixFilePermissions(path))

    @Test
    fun `cert makes a private self-signed anubis localhost keystore and certificate with keytool, and names the trust command`() {
        val result = cert(stubJdk())
        assertEquals(0, result.code, result.err)
        assertEquals("", result.err, "keytool's chatter is shown only when it fails")
        listOf(keystore, certificate).forEach { assertEquals("rw-------", mode(it), "$it") }
        assertEquals("rwx------", mode(tlsDir))
        assertEquals("rwx------", mode(tlsDir.parent), "the config directory the script made is private too")
        val (generate, export) = keytoolCalls.readText().lines().filter { it.isNotEmpty() }
        assertTrue(generate.startsWith("-genkeypair -alias anubis -keyalg EC -groupname secp256r1"), generate)
        listOf(
            "-storetype PKCS12 -keystore $keystore -storepass changeit -keypass changeit",
            "-ext SAN=dns:anubis.localhost -ext BC:c=ca:false -ext KU:c=digitalSignature -ext EKU=serverAuth",
            "| umask 0077",
        ).forEach { assertTrue(generate.contains(it), "$it in $generate") }
        assertTrue(export.startsWith("-exportcert -rfc -alias anubis -keystore $keystore -storepass changeit -file $certificate"), export)
        assertTrue(result.out.contains("app: made the keystore $keystore and its certificate $certificate"), result.out)
        val trust = "  security add-trusted-cert -r trustRoot -p ssl -s anubis.localhost " +
            "-k ~/Library/Keychains/login.keychain-db $certificate\n"
        assertTrue(result.out.contains(trust), "names the user's one trust command, scoped to https for anubis.localhost: ${result.out}")
        assertTrue(result.out.contains("security remove-trusted-cert $certificate"), "and how to undo it: ${result.out}")
        assertFalse(dockerCalls.exists(), "cert never needs docker")
    }

    @Test
    fun `cert keeps an existing keystore, so a trust already given stays valid`() {
        Files.createDirectories(tlsDir)
        keystore.writeText("existing p12")
        val result = cert(stubJdk())
        assertEquals(0, result.code, result.err)
        assertTrue(result.out.contains("app: the keystore $keystore exists; kept"), result.out)
        assertEquals("existing p12", keystore.readText())
        assertFalse(keytoolCalls.exists())
    }

    @Test
    fun `cert without a JDK says how to get one and makes nothing`() {
        val result = cert(javaHome = "", path = bare())
        assertEquals(1, result.code)
        assertEquals("app: cert needs a JDK's keytool: set JAVA_HOME, or run 'mise install' in the repo\n", result.err)
        assertFalse(tlsDir.exists())
    }

    @Test
    fun `a failing keytool fails cert, shows what it said and leaves no half-made file`() {
        val result = cert(stubJdk(), exit = "4")
        assertEquals(1, result.code)
        assertEquals("stub keytool failed\napp: keytool could not make $keystore\n", result.err)
        assertFalse(keystore.exists())
        assertFalse(certificate.exists())
    }

    @Test
    fun `the real keytool makes a leaf for anubis localhost only, for server authentication, its key in the keystore`() {
        val result = cert(System.getProperty("java.home"))
        assertEquals(0, result.code, result.err)
        val store = KeyStore.getInstance("PKCS12").apply { keystore.toFile().inputStream().use { load(it, "changeit".toCharArray()) } }
        val alias = store.aliases().toList().single()
        assertTrue(store.isKeyEntry(alias))
        val leaf = store.getCertificate(alias) as X509Certificate
        val exported = certificate.toFile().inputStream().use { CertificateFactory.getInstance("X.509").generateCertificate(it) }
        assertEquals(leaf, exported, "the .crt is the keystore's certificate")
        assertEquals(-1, leaf.basicConstraints, "not a certificate authority: it can vouch for nothing else")
        assertEquals(listOf(listOf<Any>(2, "anubis.localhost")), leaf.subjectAlternativeNames.map { it.toList() })
        assertEquals(listOf("1.3.6.1.5.5.7.3.1"), leaf.extendedKeyUsage, "server authentication only")
        assertEquals(leaf.subjectX500Principal, leaf.issuerX500Principal, "self-signed")
        leaf.verify(leaf.publicKey)
        assertTrue(Duration.between(leaf.notBefore.toInstant(), leaf.notAfter.toInstant()) <= Duration.ofDays(825))
    }
}
