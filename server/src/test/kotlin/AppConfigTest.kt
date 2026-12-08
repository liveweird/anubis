package ch.nokillswit.anubis.server

import ch.nokillswit.anubis.store.StoreUrl
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.nio.file.Path
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AppConfigTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val appPassword = "app-secret-of-24-or-more-characters"

    private fun file(content: String): String = folder.newFile().toPath().also { it.writeText(content) }.toString()

    /** Every required variable, the passwords in files of their own (made fresh: the folder only exists once the test runs). */
    private val complete: Map<String, String>
        get() = mapOf(
            AppConfig.STORE_URL to "jdbc:postgresql://anubis-store:5432/anubis",
            AppConfig.REPORT_PASSWORD_FILE to file("report-secret\n"),
            AppConfig.EMAIL to "me@anubis.test",
            AppConfig.PASSWORD_FILE to file("$appPassword\n"),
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
            "invalid configuration: missing ANUBIS_STORE_URL; missing ANUBIS_REPORT_PASSWORD_FILE; missing ANUBIS_APP_EMAIL; " +
                "missing ANUBIS_APP_PASSWORD_FILE",
            refusal(emptyMap()),
        )
    }

    @Test
    fun `a password comes from its file, every trailing newline and carriage return removed and nothing else`() {
        val env = complete + mapOf(
            AppConfig.REPORT_PASSWORD_FILE to file(" spaced report secret \r\n"),
            AppConfig.PASSWORD_FILE to file(" $appPassword "),
        )

        val config = AppConfig.fromEnv(env)

        assertEquals(" spaced report secret ", config.reportPassword)
        assertEquals(Credentials.VALID, config.account.check("me@anubis.test", " $appPassword "))
    }

    @Test
    fun `the whole trailing run of newlines and carriage returns goes, the way the app script strips it, and no interior one`() {
        val tails = listOf("\n", "\r\n", "\n\n", "\r\n\r\n", "\n\r", "\r\n\n\r", "\r\r\n\n\n")
        for (tail in tails) {
            val config = AppConfig.fromEnv(
                complete + mapOf(
                    AppConfig.REPORT_PASSWORD_FILE to file("report-secret$tail"),
                    AppConfig.PASSWORD_FILE to file("$appPassword$tail"),
                ),
            )

            assertEquals("report-secret", config.reportPassword, "tail ${tail.length}: $tail")
            assertEquals(Credentials.VALID, config.account.check("me@anubis.test", appPassword))
        }
        val interior = AppConfig.fromEnv(complete + (AppConfig.REPORT_PASSWORD_FILE to file("report\nsecret\n")))
        assertEquals("report\nsecret", interior.reportPassword)
    }

    @Test
    fun `a password in the environment itself is no password`() {
        val env = complete - AppConfig.PASSWORD_FILE + mapOf("ANUBIS_APP_PASSWORD" to appPassword)

        assertEquals("invalid configuration: missing ANUBIS_APP_PASSWORD_FILE", refusal(env))
    }

    @Test
    fun `a password file that is unreadable or empty is refused by variable name, never by path or content`() {
        val directory = folder.newFolder().toString()
        val notText = folder.newFile().toPath().also { it.toFile().writeBytes(byteArrayOf(0xC3.toByte(), 0x28)) }.toString()
        val cases = mapOf(
            "unreadable" to listOf(directory, "$directory/no-such-file", notText, "bad\u0000path"),
            "empty" to listOf(file(""), file("\n"), file("\r\n")),
        )

        for ((what, paths) in cases) {
            for (path in paths) {
                val message = refusal(complete + (AppConfig.REPORT_PASSWORD_FILE to path) + (AppConfig.PASSWORD_FILE to path))

                assertEquals(
                    "invalid configuration: $what ANUBIS_REPORT_PASSWORD_FILE; $what ANUBIS_APP_PASSWORD_FILE",
                    message,
                )
                assertFalse(folder.root.name in message, "the refusal must not carry a path")
            }
        }
    }

    @Test
    fun `an app password shorter than 24 characters is refused, 24 is enough, and the content is never echoed`() {
        val tooShort = "x".repeat(23)

        val message = refusal(complete + (AppConfig.PASSWORD_FILE to file("$tooShort\n")))

        assertEquals("invalid configuration: invalid ANUBIS_APP_PASSWORD_FILE (at least 24 characters)", message)
        assertFalse(tooShort in message)
        val enough = AppConfig.fromEnv(complete + (AppConfig.PASSWORD_FILE to file("y".repeat(24))))
        assertEquals(Credentials.VALID, enough.account.check("me@anubis.test", "y".repeat(24)))
    }

    @Test
    fun `the length counts characters, not bytes`() {
        val twentyFourLetters = "ą".repeat(24)

        val config = AppConfig.fromEnv(complete + (AppConfig.PASSWORD_FILE to file(twentyFourLetters)))

        assertEquals(Credentials.VALID, config.account.check("me@anubis.test", twentyFourLetters))
        refusal(complete + (AppConfig.PASSWORD_FILE to file("ą".repeat(23))))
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

        for (secret in listOf("report-secret", appPassword, "me@anubis.test", "bad.host")) {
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
