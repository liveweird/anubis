package ch.nokillswit.anubis.cli

import ch.nokillswit.anubis.cli.AppDockerStub.Thing
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.security.KeyStore
import java.security.cert.X509Certificate
import java.time.Duration
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * `scripts/app.sh cert` and `certificate` (0.18.1, 0.20.0): a self-signed certificate for anubis.localhost only, made by keytool in a
 * one-off container of the app's own image and kept in the Docker volume `<project>_tls`; no certificate authority anywhere, no file
 * on the host. A stub `docker` ([AppDockerStub]) records the calls; one test replays the recorded `-genkeypair` arguments on the test
 * JVM's own keytool and reads what it made.
 */
class AppCertScriptTest {
    private val repo = File(System.getProperty("repo.root"))
    private val tmp: Path = Files.createTempDirectory("anubis-app-cert")
    private val docker = AppDockerStub(tmp)

    @AfterTest
    fun `remove the temporary directory`() {
        tmp.toFile().deleteRecursively()
    }

    private companion object {
        /** Where the volume is mounted in the one-off container, and the keystore's name in it. */
        const val KEYSTORE = "/run/tls/anubis.localhost.p12"
    }

    private data class Result(val code: Int, val out: String, val err: String)

    private fun app(subcommand: String, extra: Map<String, String> = emptyMap()): Result {
        val out = tmp.resolve("out.txt").toFile()
        val err = tmp.resolve("err.txt").toFile()
        val process = ProcessBuilder("bash", "scripts/app.sh", subcommand).directory(repo).redirectOutput(out).redirectError(err).apply {
            environment().apply {
                keys.filter { it.startsWith("ANUBIS_") || it.startsWith("STUB_") }.forEach { remove(it) }
                put("HOME", tmp.toString())
                put("PATH", "${docker.install()}:${System.getenv("PATH")}")
                putAll(extra)
            }
        }.start()
        assertTrue(process.waitFor(60, TimeUnit.SECONDS), "app.sh $subcommand did not finish")
        return Result(process.exitValue(), out.readText(), err.readText())
    }

    /** The one-off container's flags up to and including the image: the part that keeps keytool away from the network and the host. */
    private fun oneOff(access: String) = listOf(
        "run", "--rm", "--network", "none", "--read-only", "--cap-drop", "ALL", "--security-opt", "no-new-privileges",
        "--tmpfs", "/tmp:size=16m", "--mount", "type=volume,source=anubis-app_tls,target=/run/tls$access",
        "--entrypoint", "keytool", "anubis-app-app",
    )

    @Test
    fun `cert builds the image and makes the keystore in the volume with keytool in a one-off container, and names the trust command`() {
        val result = app("cert")
        assertEquals(0, result.code, result.err)
        assertEquals("", result.err, "keytool's chatter is shown only when it fails")
        val calls = docker.calls()
        assertEquals(listOf("compose", "volume", "volume", "run"), calls.map { it.args.first() }, calls.map { it.line() }.toString())
        assertEquals("build", calls[0].args.last())
        assertEquals(listOf("volume", "inspect", "anubis-app_tls"), calls[1].args)
        assertEquals(listOf("volume", "create", "anubis-app_tls"), calls[2].args)
        val keytool = listOf(
            "-genkeypair", "-alias", "anubis", "-keyalg", "EC", "-groupname", "secp256r1", "-sigalg", "SHA256withECDSA", "-validity", "825",
            "-storetype", "PKCS12", "-keystore", KEYSTORE, "-storepass", "changeit", "-keypass", "changeit",
            "-dname", "CN=anubis.localhost, O=Anubis report app (this machine only)",
            "-ext", "SAN=dns:anubis.localhost", "-ext", "BC:c=ca:false", "-ext", "KU:c=digitalSignature", "-ext", "EKU=serverAuth",
        )
        assertEquals(oneOff("") + keytool, calls[3].args)
        val made = "app: made the keystore in the volume anubis-app_tls (anubis.localhost only, self-signed, no CA)"
        assertTrue(result.out.contains(made), result.out)
        val trust = Regex(
            """  security add-trusted-cert -r trustRoot -p ssl -s anubis\.localhost -k ~/Library/Keychains/login\.keychain-db """ +
                """=\(\S*/scripts/app\.sh certificate\)\n""",
        )
        assertTrue(trust.containsMatchIn(result.out), "names the user's one trust command, for anubis.localhost: ${result.out}")
        assertTrue(Regex("""security remove-trusted-cert =\(\S*/scripts/app\.sh certificate\)""").containsMatchIn(result.out), result.out)
        assertTrue(docker.has(Thing.VOLUME) && docker.has(Thing.KEYSTORE))
    }

    @Test
    fun `cert keeps an existing keystore, so a trust already given stays valid`() {
        docker.make(Thing.VOLUME)
        docker.make(Thing.KEYSTORE)
        val result = app("cert")
        assertEquals(0, result.code, result.err)
        assertTrue(result.out.contains("app: the keystore in the volume anubis-app_tls exists; kept"), result.out)
        assertFalse(result.out.contains("security add-trusted-cert"), result.out)
        val calls = docker.calls()
        assertEquals(listOf("compose", "volume", "run"), calls.map { it.args.first() })
        val list = listOf("-list", "-alias", "anubis", "-keystore", KEYSTORE, "-storepass", "changeit")
        assertEquals(oneOff(",readonly") + list, calls[2].args)
        assertTrue(calls.none { "-genkeypair" in it.args })
    }

    @Test
    fun `a failing keytool fails cert and shows what it said`() {
        val result = app("cert", mapOf("STUB_KEYTOOL_EXIT" to "4"))
        assertEquals(1, result.code)
        assertEquals("stub keytool failed\napp: keytool could not make the keystore in the volume anubis-app_tls\n", result.err)
        assertFalse(docker.has(Thing.KEYSTORE))
    }

    @Test
    fun `the real keytool makes a leaf for anubis localhost only, for server authentication, its key in the keystore`() {
        assertEquals(0, app("cert").code)
        // Replay the recorded arguments on the test JVM's own keytool, the keystore in a temporary file instead of the volume.
        val recorded = docker.calls().single { "-genkeypair" in it.args }.args
        val arguments = recorded.drop(recorded.indexOf("-genkeypair")).toMutableList()
        val keystore = tmp.resolve("replayed.p12")
        arguments[arguments.indexOf("-keystore") + 1] = keystore.toString()
        val keytool = ProcessBuilder(listOf(Path.of(System.getProperty("java.home"), "bin", "keytool").toString()) + arguments)
            .redirectErrorStream(true).start()
        val said = keytool.inputStream.bufferedReader().readText()
        assertTrue(keytool.waitFor(60, TimeUnit.SECONDS), "keytool did not finish")
        assertEquals(0, keytool.exitValue(), said)

        val store = KeyStore.getInstance("PKCS12").apply { keystore.toFile().inputStream().use { load(it, "changeit".toCharArray()) } }
        val alias = store.aliases().toList().single()
        assertTrue(store.isKeyEntry(alias))
        val leaf = store.getCertificate(alias) as X509Certificate
        assertEquals(-1, leaf.basicConstraints, "not a certificate authority: it can vouch for nothing else")
        assertEquals(listOf(listOf<Any>(2, "anubis.localhost")), leaf.subjectAlternativeNames.map { it.toList() })
        assertEquals(listOf("1.3.6.1.5.5.7.3.1"), leaf.extendedKeyUsage, "server authentication only")
        assertEquals(leaf.subjectX500Principal, leaf.issuerX500Principal, "self-signed")
        leaf.verify(leaf.publicKey)
        assertTrue(Duration.between(leaf.notBefore.toInstant(), leaf.notAfter.toInstant()) <= Duration.ofDays(825))
    }

    @Test
    fun `certificate prints the certificate and nothing else, from a container with no network and the volume read-only`() {
        assertEquals(0, app("cert").code)
        val result = app("certificate")
        assertEquals(0, result.code, result.err)
        assertEquals("", result.err)
        assertEquals("-----BEGIN CERTIFICATE-----\nSTUBCERTIFICATE\n-----END CERTIFICATE-----\n", result.out)
        val run = docker.calls().last().args
        val export = listOf("-exportcert", "-rfc", "-alias", "anubis", "-keystore", KEYSTORE, "-storepass", "changeit")
        assertEquals(oneOff(",readonly") + export, run)
    }

    @Test
    fun `certificate without the image or the volume says to run up and prints nothing on stdout`() {
        val neither = app("certificate")
        assertEquals(1, neither.code)
        assertEquals("", neither.out)
        assertEquals("app: the image anubis-app-app does not exist: run scripts/app.sh up\n", neither.err)

        docker.make(Thing.IMAGE)
        val noVolume = app("certificate")
        assertEquals(1, noVolume.code)
        assertEquals("", noVolume.out)
        assertEquals("app: the keystore volume anubis-app_tls does not exist: run scripts/app.sh up\n", noVolume.err)
        assertTrue(docker.calls().none { it.args.first() == "run" }, "no container was started")
    }
}
