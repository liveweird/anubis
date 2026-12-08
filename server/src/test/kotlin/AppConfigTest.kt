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
    private val appPassword = "app-secret-of-24-or-more-characters"

    /** Every required variable. */
    private val complete: Map<String, String> = mapOf(
        AppConfig.STORE_URL to "jdbc:postgresql://anubis-store:5432/anubis",
        AppConfig.REPORT_PASSWORD to "report-secret",
        AppConfig.EMAIL to "me@anubis.test",
        AppConfig.PASSWORD to appPassword,
    )

    private fun refusal(env: Map<String, String>): String = assertFailsWith<ConfigException> { AppConfig.fromEnv(env) }.message.orEmpty()

    @Test
    fun `the four required variables are enough and the rest take their defaults`() {
        val config = AppConfig.fromEnv(complete)

        assertEquals(StoreUrl.onComposeNetwork("jdbc:postgresql://anubis-store:5432/anubis"), config.storeUrl)
        assertEquals("report-secret", config.reportPassword)
        assertEquals("me@anubis.test", config.email)
        assertEquals(Credentials.VALID, config.account.check("me@anubis.test", appPassword))
        assertEquals(Credentials.WRONG_PASSWORD, config.account.check("me@anubis.test", "app-secret"))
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
    fun `a password is its variable's value, as given`() {
        val config = AppConfig.fromEnv(
            complete + mapOf(AppConfig.REPORT_PASSWORD to " spaced report secret ", AppConfig.PASSWORD to " $appPassword\n"),
        )

        assertEquals("spaced report secret", config.reportPassword, "the report password is a trimmed value like the other settings")
        assertEquals(Credentials.VALID, config.account.check("me@anubis.test", " $appPassword\n"))
        assertEquals(Credentials.WRONG_PASSWORD, config.account.check("me@anubis.test", appPassword))
    }

    @Test
    fun `a password file variable is no password, the old names are not read`() {
        val env = complete - AppConfig.PASSWORD - AppConfig.REPORT_PASSWORD +
            mapOf(
                "ANUBIS_APP_PASSWORD_FILE" to "/run/secrets/app.password",
                "ANUBIS_REPORT_PASSWORD_FILE" to "/run/secrets/report.password",
            )

        assertEquals("invalid configuration: missing ANUBIS_REPORT_PASSWORD; missing ANUBIS_APP_PASSWORD", refusal(env))
    }

    @Test
    fun `a blank password is a missing one, by variable name`() {
        for (blank in listOf("", " ", "   \n")) {
            assertEquals("invalid configuration: missing ANUBIS_APP_PASSWORD", refusal(complete + (AppConfig.PASSWORD to blank)))
            assertEquals("invalid configuration: missing ANUBIS_REPORT_PASSWORD", refusal(complete + (AppConfig.REPORT_PASSWORD to blank)))
        }
    }

    @Test
    fun `an app password shorter than 8 characters is refused, 8 is enough, and the content is never echoed`() {
        val tooShort = "x".repeat(7)

        val message = refusal(complete + (AppConfig.PASSWORD to tooShort))

        assertEquals("invalid configuration: invalid ANUBIS_APP_PASSWORD (at least 8 characters)", message)
        assertFalse(tooShort in message)
        val enough = AppConfig.fromEnv(complete + (AppConfig.PASSWORD to "y".repeat(8)))
        assertEquals(Credentials.VALID, enough.account.check("me@anubis.test", "y".repeat(8)))
    }

    @Test
    fun `the default password is long enough to be the default`() {
        val config = AppConfig.fromEnv(complete + (AppConfig.PASSWORD to AppConfig.DEFAULT_APP_PASSWORD))

        assertEquals(Credentials.VALID, config.account.check("me@anubis.test", "changeme"))
    }

    @Test
    fun `the length counts characters, not bytes`() {
        val eightLetters = "ą".repeat(8)

        val config = AppConfig.fromEnv(complete + (AppConfig.PASSWORD to eightLetters))

        assertEquals(Credentials.VALID, config.account.check("me@anubis.test", eightLetters))
        refusal(complete + (AppConfig.PASSWORD to "ą".repeat(7)))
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
        val message = refusal(
            complete + (AppConfig.HTTP_PORT to "nope") + (AppConfig.STORE_URL to "jdbc:postgresql://bad.host:1/x") +
                (AppConfig.PASSWORD to "tiny"),
        )

        for (secret in listOf("report-secret", "tiny", "me@anubis.test", "bad.host")) {
            assertFalse(secret in message, "the refusal must not carry $secret")
        }
    }

    @Test
    fun `a configuration prints without its passwords`() {
        val config = AppConfig.fromEnv(
            complete + mapOf(AppConfig.TLS_KEYSTORE to "app.p12", AppConfig.TLS_KEYSTORE_PASSWORD to "keystore-secret"),
        )

        val text = config.toString()

        for (secret in listOf("report-secret", appPassword, "keystore-secret")) {
            assertFalse(secret in text, "toString must not carry $secret")
        }
        assertTrue("me@anubis.test" in text && "anubis-store" in text && "app.p12" in text, text)
    }
}
