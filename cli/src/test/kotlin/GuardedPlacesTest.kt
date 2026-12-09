package ch.nokillswit.anubis.cli

import kotlin.test.Test
import java.nio.file.Files
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The backstop of the `Test` tasks (`cli/build.gradle.kts`, `testing.md`): the places of the real local stacks are unreachable. */
class GuardedPlacesTest {
    @Test
    fun `the test JVM sees the guard addresses, which nothing listens on, for the store and for Toadie`() {
        assertEquals("jdbc:postgresql://127.0.0.1:9/never_in_tests", System.getenv(Places.STORE_URL))
        assertEquals("http://127.0.0.1:9", System.getenv(Places.TOADIE_URL))
        val places = Places.fromEnv(System.getenv())
        assertEquals(9, places.storeUrl.jdbc.substringAfterLast(':').substringBefore('/').toInt())
        assertEquals("http://127.0.0.1:9", places.toadieUrl)
        listOf(places.toadieKeyFile, places.gitHubTokenFile, places.workspace).forEach {
            assertTrue(it.toString().contains("never-in-tests"), "$it")
            assertFalse(Files.exists(it), "$it")
        }
    }
}
