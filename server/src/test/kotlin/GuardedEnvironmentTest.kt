package ch.nokillswit.anubis.server

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The backstop of the `Test` tasks (`server/build.gradle.kts`, `testing.md`): no test reaches a real stack. */
class GuardedEnvironmentTest {
    @Test
    fun `the test JVM sees the guard addresses for the store and for Toadie`() {
        assertEquals("jdbc:postgresql://127.0.0.1:9/never_in_tests", System.getenv("ANUBIS_STORE_URL"))
        assertEquals("http://127.0.0.1:9", System.getenv("ANUBIS_TOADIE_URL"))
        listOf("ANUBIS_TOADIE_KEY_FILE", "ANUBIS_GITHUB_TOKEN_FILE", "ANUBIS_WORKSPACE").forEach {
            val path = System.getenv(it)
            assertTrue(path.contains("never-in-tests"), "$it: $path")
            assertFalse(java.io.File(path).exists(), "$it: $path")
        }
    }
}
