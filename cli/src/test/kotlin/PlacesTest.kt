package ch.nokillswit.anubis.cli

import ch.nokillswit.anubis.store.StoreUrl
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PlacesTest {
    private fun refusal(env: Map<String, String>) = assertFailsWith<IllegalArgumentException> { Places.fromEnv(env) }.message

    @Test
    fun `no variable keeps every built-in place, and the built-in report URL is none`() {
        assertEquals(Places.DEFAULT, Places.fromEnv(emptyMap()))
        assertEquals("http://localhost:8081", Places.DEFAULT.toadieUrl)
        assertEquals(StoreUrl.DEFAULT, Places.DEFAULT.storeUrl)
        assertNull(Places.DEFAULT.reportUrl)
        assertEquals(Environment.DEFAULT_TOADIE_KEY_FILE, Places.DEFAULT.toadieKeyFile)
        assertEquals(Environment.DEFAULT_GITHUB_TOKEN_FILE, Places.DEFAULT.gitHubTokenFile)
        assertEquals(Environment.DEFAULT_WORKSPACE, Places.DEFAULT.workspace)
    }

    @Test
    fun `every variable is read, and the variables are exactly these six`() {
        val places = Places.fromEnv(
            mapOf(
                "ANUBIS_TOADIE_URL" to "http://toadie-app:8081/",
                "ANUBIS_TOADIE_KEY_FILE" to "/run/secrets/toadie-report.key",
                "ANUBIS_STORE_URL" to "jdbc:postgresql://anubis-store:5432/anubis",
                "ANUBIS_REPORT_URL" to "https://anubis.localhost:8091",
                "ANUBIS_GITHUB_TOKEN_FILE" to "/run/secrets/github.token",
                "ANUBIS_WORKSPACE" to "/var/lib/anubis/workspace",
            ),
        )
        assertEquals(
            Places(
                toadieUrl = "http://toadie-app:8081",
                toadieKeyFile = Path.of("/run/secrets/toadie-report.key"),
                storeUrl = StoreUrl.onComposeNetwork("jdbc:postgresql://anubis-store:5432/anubis"),
                reportUrl = "https://anubis.localhost:8091",
                gitHubTokenFile = Path.of("/run/secrets/github.token"),
                workspace = Path.of("/var/lib/anubis/workspace"),
            ),
            places,
        )
        assertEquals(
            setOf(
                "ANUBIS_TOADIE_URL", "ANUBIS_TOADIE_KEY_FILE", "ANUBIS_STORE_URL", "ANUBIS_REPORT_URL", "ANUBIS_GITHUB_TOKEN_FILE",
                "ANUBIS_WORKSPACE",
            ),
            Places.VARIABLES,
        )
    }

    @Test
    fun `a blank variable keeps the built-in place, and a value is trimmed`() {
        val blank = Places.VARIABLES.associateWith { "  " }
        assertEquals(Places.DEFAULT, Places.fromEnv(blank))
        assertEquals("http://toadie-app:8081", Places.fromEnv(mapOf("ANUBIS_TOADIE_URL" to " http://toadie-app:8081 ")).toadieUrl)
    }

    @Test
    fun `the report URL is kept as given for the run that uses it to check`() {
        assertEquals("not a url", Places.fromEnv(mapOf("ANUBIS_REPORT_URL" to "not a url")).reportUrl)
        assertEquals(" https://anubis.localhost ", Places.fromEnv(mapOf("ANUBIS_REPORT_URL" to " https://anubis.localhost ")).reportUrl)
        assertNull(Places.fromEnv(mapOf("ANUBIS_REPORT_URL" to "")).reportUrl)
    }

    @Test
    fun `the URLs follow the single-label rule of the compose network, and nothing else is plain http`() {
        assertEquals("http://localhost:8081", Places.fromEnv(mapOf("ANUBIS_TOADIE_URL" to "http://localhost:8081")).toadieUrl)
        assertEquals("https://toadie.example.com", Places.fromEnv(mapOf("ANUBIS_TOADIE_URL" to "https://toadie.example.com")).toadieUrl)
        assertEquals("invalid configuration: invalid ANUBIS_TOADIE_URL", refusal(mapOf("ANUBIS_TOADIE_URL" to "http://toadie.example.com")))
        val foreign = mapOf("ANUBIS_STORE_URL" to "jdbc:postgresql://db.example.com:5432/a")
        assertEquals("invalid configuration: invalid ANUBIS_STORE_URL", refusal(foreign))
    }

    @Test
    fun `a path must be absolute`() {
        listOf("ANUBIS_TOADIE_KEY_FILE", "ANUBIS_GITHUB_TOKEN_FILE", "ANUBIS_WORKSPACE").forEach {
            assertEquals("invalid configuration: invalid $it", refusal(mapOf(it to "relative/path")), it)
            assertEquals("invalid configuration: invalid $it", refusal(mapOf(it to "/bad\u0000path")), it)
        }
    }

    @Test
    fun `every problem is named at once, and no value is ever repeated`() {
        val message = refusal(
            mapOf(
                "ANUBIS_TOADIE_URL" to "http://user:hunter2@toadie-app:8081",
                "ANUBIS_STORE_URL" to "jdbc:postgresql://anubis:hunter2@db/anubis",
                "ANUBIS_WORKSPACE" to "hunter2",
            ),
        )
        assertEquals("invalid configuration: invalid ANUBIS_TOADIE_URL; invalid ANUBIS_STORE_URL; invalid ANUBIS_WORKSPACE", message)
        assertTrue("hunter2" !in message.orEmpty())
    }
}
