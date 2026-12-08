package ch.nokillswit.anubis.server

import ch.nokillswit.anubis.store.StoreUrl
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AppConfigTest {
    private val complete = mapOf(
        AppConfig.STORE_URL to "jdbc:postgresql://anubis-store:5432/anubis",
        AppConfig.REPORT_PASSWORD to "report-secret",
        AppConfig.EMAIL to "me@anubis.test",
        AppConfig.PASSWORD to "app-secret",
    )

    private fun refusal(env: Map<String, String>): String = assertFailsWith<ConfigException> { AppConfig.fromEnv(env) }.message.orEmpty()

    @Test
    fun `the four required variables are enough and the rest take their defaults`() {
        val config = AppConfig.fromEnv(complete)

        assertEquals(StoreUrl.onComposeNetwork("jdbc:postgresql://anubis-store:5432/anubis"), config.storeUrl)
        assertEquals("report-secret", config.reportPassword)
        assertEquals("me@anubis.test", config.email)
        assertEquals("app-secret", config.password)
        assertEquals(8080, config.httpPort)
        assertNull(config.tls)
        assertNull(config.webStaticDir)
    }

    @Test
    fun `every setting is read, trimmed`() {
        val config = AppConfig.fromEnv(
            complete + mapOf(
                AppConfig.HTTP_PORT to " 9090 ",
                AppConfig.TLS_PORT to "9443",
                AppConfig.TLS_KEYSTORE to "/run/tls/app.p12",
                AppConfig.TLS_KEYSTORE_PASSWORD to "keystore-secret",
                AppConfig.WEB_STATIC_DIR to "/srv/web",
            ),
        )

        assertEquals(9090, config.httpPort)
        assertEquals(TlsConfig(9443, Path.of("/run/tls/app.p12"), "keystore-secret"), config.tls)
        assertEquals(Path.of("/srv/web"), config.webStaticDir)
    }

    @Test
    fun `the https port defaults to 8443 when a keystore is given`() {
        val config = AppConfig.fromEnv(complete + mapOf(AppConfig.TLS_KEYSTORE to "app.p12", AppConfig.TLS_KEYSTORE_PASSWORD to "k"))

        assertEquals(8443, config.tls?.port)
    }

    @Test
    fun `a refusal names every missing variable and nothing else`() {
        assertEquals(
            "invalid configuration: missing ANUBIS_STORE_URL; missing ANUBIS_REPORT_PASSWORD; missing ANUBIS_APP_EMAIL; " +
                "missing ANUBIS_APP_PASSWORD",
            refusal(emptyMap()),
        )
    }

    @Test
    fun `a blank value is a missing one`() {
        assertEquals("invalid configuration: missing ANUBIS_APP_EMAIL", refusal(complete + (AppConfig.EMAIL to "   ")))
    }

    @Test
    fun `the https connector listens on the loopback unless told otherwise`() {
        val keystore = complete + mapOf(AppConfig.TLS_KEYSTORE to "app.p12", AppConfig.TLS_KEYSTORE_PASSWORD to "k")

        assertEquals("127.0.0.1", AppConfig.fromEnv(keystore).tls?.host)
        assertEquals("0.0.0.0", AppConfig.fromEnv(keystore + (AppConfig.TLS_HOST to " 0.0.0.0 ")).tls?.host)
    }

    @Test
    fun `an address that is not an IPv4 one is refused by name, never echoed`() {
        for (bad in listOf("localhost", "0.0.0", "1.2.3.4.5", "256.0.0.1", "1.2.3.", "a.b.c.d", "1234.1.1.1", "::1")) {
            val message = refusal(complete + (AppConfig.TLS_HOST to bad))

            assertEquals("invalid configuration: invalid ANUBIS_APP_TLS_HOST (an IPv4 address)", message)
        }
    }

    @Test
    fun `a keystore without its password is refused`() {
        assertEquals(
            "invalid configuration: missing ANUBIS_APP_TLS_KEYSTORE_PASSWORD",
            refusal(complete + (AppConfig.TLS_KEYSTORE to "app.p12")),
        )
    }

    @Test
    fun `a keystore password without a keystore is no https and no refusal`() {
        assertNull(AppConfig.fromEnv(complete + (AppConfig.TLS_KEYSTORE_PASSWORD to "k")).tls)
    }

    @Test
    fun `a port that is not one is refused by name, never echoed`() {
        for (bad in listOf("eighty", "0", "65536", "-1", "80.5")) {
            val message = refusal(complete + (AppConfig.HTTP_PORT to bad) + (AppConfig.TLS_PORT to bad))

            assertEquals(
                "invalid configuration: invalid ANUBIS_APP_HTTP_PORT (a port from 1 to 65535); " +
                    "invalid ANUBIS_APP_TLS_PORT (a port from 1 to 65535)",
                message,
            )
        }
    }

    @Test
    fun `the highest port is accepted`() {
        assertEquals(65_535, AppConfig.fromEnv(complete + (AppConfig.HTTP_PORT to "65535")).httpPort)
    }

    @Test
    fun `a store URL that is not on the compose network is refused by name, never echoed`() {
        for (bad in listOf("jdbc:postgresql://db.example.com:5432/anubis", "jdbc:postgresql://user:pw@localhost:5432/anubis", "x")) {
            val message = refusal(complete + (AppConfig.STORE_URL to bad))

            assertEquals("invalid configuration: invalid ANUBIS_STORE_URL", message)
        }
    }

    @Test
    fun `no secret ever reaches a refusal`() {
        val message = refusal(complete + (AppConfig.HTTP_PORT to "nope") + (AppConfig.STORE_URL to "jdbc:postgresql://bad.host:1/x"))

        for (secret in listOf("report-secret", "app-secret", "me@anubis.test", "bad.host")) {
            assertFalse(secret in message, "the refusal must not carry $secret")
        }
    }

    @Test
    fun `a configuration prints without its passwords`() {
        val config = AppConfig.fromEnv(
            complete + mapOf(AppConfig.TLS_KEYSTORE to "app.p12", AppConfig.TLS_KEYSTORE_PASSWORD to "keystore-secret"),
        )

        val text = config.toString()

        for (secret in listOf("report-secret", "app-secret", "keystore-secret")) {
            assertFalse(secret in text, "toString must not carry $secret")
        }
        assertTrue("me@anubis.test" in text && "anubis-store" in text && "app.p12" in text, text)
    }
}
