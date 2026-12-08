package ch.nokillswit.anubis.server

import io.ktor.server.engine.ConnectorType
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Path
import java.security.KeyStore
import kotlin.io.path.writeText
import javax.net.ssl.SSLException
import javax.net.ssl.SSLParameters
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class TlsTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val base = testConfig()

    private fun tls(keystore: Path = TestKeystore.file, password: String = TestKeystore.PASSWORD, host: String = "127.0.0.1") =
        TlsConfig(port = 0, keystore = keystore, keystorePassword = password, host = host)

    private fun refusal(tls: TlsConfig): String = assertFailsWith<ConfigException> { Tls.load(tls) }.message.orEmpty()

    private fun write(build: KeyStore.() -> Unit): Path {
        val target = folder.newFile().toPath()
        val store = KeyStore.getInstance("PKCS12").apply { load(null, null) }.apply(build)
        java.nio.file.Files.newOutputStream(target).use { store.store(it, TestKeystore.PASSWORD.toCharArray()) }
        return target
    }

    private fun get(client: HttpClient, url: String): HttpResponse<String> =
        client.send(HttpRequest.newBuilder(URI.create(url)).GET().build(), HttpResponse.BodyHandlers.ofString())

    @Test
    fun `a keystore adds https beside the plain connector, and a client trusting the certificate is served on both`() {
        val server = Server.create(base.copy(tls = tls()), UnreadHistory)
        server.start(wait = false)
        try {
            val connectors = runBlocking { server.engine.resolvedConnectors() }
            assertEquals(listOf(ConnectorType.HTTP, ConnectorType.HTTPS), connectors.map { it.type })
            val (plain, secure) = connectors
            assertEquals("127.0.0.1", plain.host)
            assertEquals("127.0.0.1", secure.host)

            val client = HttpClient.newBuilder().sslContext(TestKeystore.trustingOnlyTheCertificate()).build()
            val over = get(client, "https://127.0.0.1:${secure.port}/api/v1/health")
            assertEquals(200, over.statusCode())
            assertEquals("""{"status":"ok"}""", over.body())
            assertTrue(over.sslSession().get().protocol in setOf("TLSv1.3", "TLSv1.2"))

            assertEquals(200, get(client, "http://127.0.0.1:${plain.port}/api/v1/health").statusCode())
        } finally {
            server.stop(gracePeriodMillis = 0, timeoutMillis = 1_000)
        }
    }

    private fun send(client: HttpClient, url: String, method: String = "GET"): HttpResponse<String> = client.send(
        HttpRequest.newBuilder(URI.create(url)).method(method, HttpRequest.BodyPublishers.noBody()).build(),
        HttpResponse.BodyHandlers.ofString(),
    )

    @Test
    fun `with https on, the plain connector serves the health probe alone and https serves the whole app`() {
        val web = folder.newFolder("web").toPath().also { it.resolve("index.html").writeText("<html>spa</html>") }
        val server = Server.create(base.copy(tls = tls(), webStaticDir = web), UnreadHistory)
        server.start(wait = false)
        try {
            val connectors = runBlocking { server.engine.resolvedConnectors() }
            val plain = "http://127.0.0.1:${connectors.single { it.type == ConnectorType.HTTP }.port}"
            val secure = "https://127.0.0.1:${connectors.single { it.type == ConnectorType.HTTPS }.port}"
            val client = HttpClient.newBuilder().sslContext(TestKeystore.trustingOnlyTheCertificate()).build()

            assertEquals(200, send(client, "$plain/api/v1/health").statusCode())
            for ((method, path) in listOf(
                "POST" to "/api/v1/health",
                "GET" to "/api/v1/health/",
                "GET" to "//api/v1/health",
                "GET" to "/api/v1/ready",
                "GET" to "/api/v1/runs",
                "POST" to "/api/v1/login",
                "POST" to "/api/v1/refresh",
                "GET" to "/",
                "GET" to "/runs/abc",
                "GET" to "/assets/app.js",
                "GET" to "/nothing",
            )) {
                val response = send(client, plain + path, method)
                assertEquals(404, response.statusCode(), "$method $path")
                assertTrue("Resource not found" in response.body(), "$method $path: ${response.body()}")
                assertEquals("nosniff", response.headers().firstValue("X-Content-Type-Options").orElse(""))
            }

            // The https connector is the whole app.
            assertEquals(200, send(client, "$secure/api/v1/health").statusCode())
            assertEquals(401, send(client, "$secure/api/v1/runs").statusCode())
            assertEquals(200, send(client, "$secure/runs/abc").statusCode())
            assertEquals("<html>spa</html>", send(client, "$secure/").body())
        } finally {
            server.stop(gracePeriodMillis = 0, timeoutMillis = 1_000)
        }
    }

    @Test
    fun `without https, the plain connector is the whole app`() {
        val web = folder.newFolder("web").toPath().also { it.resolve("index.html").writeText("<html>spa</html>") }
        val server = Server.create(base.copy(webStaticDir = web), UnreadHistory)
        server.start(wait = false)
        try {
            val plain = "http://127.0.0.1:${runBlocking { server.engine.resolvedConnectors() }.single().port}"
            val client = HttpClient.newHttpClient()

            assertEquals(200, send(client, "$plain/api/v1/health").statusCode())
            assertEquals(401, send(client, "$plain/api/v1/runs").statusCode())
            assertEquals(200, send(client, "$plain/runs/abc").statusCode())
        } finally {
            server.stop(gracePeriodMillis = 0, timeoutMillis = 1_000)
        }
    }

    @Test
    fun `a client that trusts nothing here refuses the certificate, and a TLS 1_2 only client is served`() {
        val server = Server.create(base.copy(tls = tls()), UnreadHistory)
        server.start(wait = false)
        try {
            val port = runBlocking { server.engine.resolvedConnectors() }.single { it.type == ConnectorType.HTTPS }.port
            val url = "https://127.0.0.1:$port/api/v1/health"

            assertFailsWith<SSLException> { get(HttpClient.newHttpClient(), url) }

            val onlyTls12 = HttpClient.newBuilder()
                .sslContext(TestKeystore.trustingOnlyTheCertificate())
                .sslParameters(SSLParameters().apply { protocols = arrayOf("TLSv1.2") })
                .build()
            assertEquals("TLSv1.2", get(onlyTls12, url).sslSession().get().protocol)
        } finally {
            server.stop(gracePeriodMillis = 0, timeoutMillis = 1_000)
        }
    }

    @Test
    fun `no keystore means the plain connector alone`() {
        val server = Server.create(base, UnreadHistory)
        server.start(wait = false)
        try {
            assertEquals(listOf(ConnectorType.HTTP), runBlocking { server.engine.resolvedConnectors() }.map { it.type })
        } finally {
            server.stop(gracePeriodMillis = 0, timeoutMillis = 1_000)
        }
    }

    @Test
    fun `the https connector binds the configured address`() {
        val server = Server.create(base.copy(tls = tls(host = "0.0.0.0")), UnreadHistory)
        server.start(wait = false)
        try {
            val connectors = runBlocking { server.engine.resolvedConnectors() }
            assertEquals("127.0.0.1", connectors.single { it.type == ConnectorType.HTTP }.host)
            assertEquals("0.0.0.0", connectors.single { it.type == ConnectorType.HTTPS }.host)
        } finally {
            server.stop(gracePeriodMillis = 0, timeoutMillis = 1_000)
        }
    }

    @Test
    fun `a keystore that cannot be used stops the server being built, before anything listens`() {
        val message = assertFailsWith<ConfigException> {
            Server.create(base.copy(tls = tls(password = "wrong-password")), UnreadHistory)
        }.message.orEmpty()

        assertTrue("ANUBIS_APP_TLS_KEYSTORE_PASSWORD" in message, message)
    }

    @Test
    fun `the first key entry is taken, whatever the alias and whatever else the keystore holds`() {
        val source = TestKeystore.keyStore()
        val key = source.getKey(TestKeystore.ALIAS, TestKeystore.PASSWORD.toCharArray())
        val chain = source.getCertificateChain(TestKeystore.ALIAS)
        val path = write {
            setCertificateEntry("a-trusted-certificate", chain.first())
            setKeyEntry("z-whatever", key, TestKeystore.PASSWORD.toCharArray(), chain)
        }

        val identity = Tls.load(tls(keystore = path))

        assertEquals("z-whatever", identity.alias)
        assertNotNull(identity.keyStore.getKey(identity.alias, TestKeystore.PASSWORD.toCharArray()))
    }

    @Test
    fun `a missing file is refused by variable and path`() {
        val missing = folder.root.toPath().resolve("absent.p12")

        assertEquals("ANUBIS_APP_TLS_KEYSTORE: no such file ($missing)", refusal(tls(keystore = missing)))
    }

    @Test
    fun `a wrong password is refused by variable, never echoed`() {
        val message = refusal(tls(password = "not-the-password"))

        assertEquals(
            "ANUBIS_APP_TLS_KEYSTORE: ${TestKeystore.file} cannot be read as a PKCS#12 keystore " +
                "(wrong ANUBIS_APP_TLS_KEYSTORE_PASSWORD, or not one)",
            message,
        )
        assertFalse("not-the-password" in message)
    }

    @Test
    fun `a file that is no keystore is refused the same way`() {
        val garbage = folder.newFile("garbage.p12").toPath().also { java.nio.file.Files.writeString(it, "not a keystore") }

        assertTrue("cannot be read as a PKCS#12 keystore" in refusal(tls(keystore = garbage)))
        assertTrue("cannot be read as a PKCS#12 keystore" in refusal(tls(keystore = folder.root.toPath())))
    }

    @Test
    fun `a keystore with no private key is refused`() {
        val certificateOnly = write {
            setCertificateEntry("only-a-certificate", TestKeystore.keyStore().getCertificate(TestKeystore.ALIAS))
        }

        assertEquals("ANUBIS_APP_TLS_KEYSTORE: $certificateOnly holds no private key", refusal(tls(keystore = certificateOnly)))
    }

    @Test
    fun `a private key that opens with another password is refused`() {
        val source = TestKeystore.keyStore()
        val key = source.getKey(TestKeystore.ALIAS, TestKeystore.PASSWORD.toCharArray())
        val keyWithOwnPassword = write {
            setKeyEntry("own", key, "key-secret".toCharArray(), source.getCertificateChain(TestKeystore.ALIAS))
        }

        val message = refusal(tls(keystore = keyWithOwnPassword))

        assertEquals(
            "ANUBIS_APP_TLS_KEYSTORE: the private key in $keyWithOwnPassword does not open with ANUBIS_APP_TLS_KEYSTORE_PASSWORD",
            message,
        )
        assertFalse("key-secret" in message || TestKeystore.PASSWORD in message)
    }
}
