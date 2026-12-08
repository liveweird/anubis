package ch.nokillswit.anubis

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The store's compose file (`ops/postgres/compose.yaml`): its password reaches Postgres as a read-only mounted file, never as an
 * environment value, and its log is bounded. The image pin is [StoreImagePinTest]'s.
 */
class StoreComposeTest {
    private val compose = File(System.getProperty("repo.root"), "ops/postgres/compose.yaml").readLines()
        .filterNot { it.trimStart().startsWith("#") }

    private fun block(key: String, indent: Int): List<String> {
        val start = compose.indexOfFirst { it == " ".repeat(indent) + "$key:" }
        assertTrue(start >= 0, "$key: is not in the compose file at indent $indent")
        return compose.drop(start + 1).takeWhile { it.isBlank() || it.length - it.trimStart().length > indent }.filter { it.isNotBlank() }
    }

    @Test
    fun `the password is a read-only mounted file and no environment value`() {
        val environment = block("environment", 4).map { it.trim() }
        assertTrue("POSTGRES_PASSWORD_FILE: /run/secrets/store.password" in environment, environment.toString())
        assertFalse(environment.any { it.startsWith("POSTGRES_PASSWORD:") }, "no POSTGRES_PASSWORD value")
        assertFalse(compose.any { "ANUBIS_STORE_PASSWORD}" in it || "ANUBIS_STORE_PASSWORD:" in it }, "no password variable at all")

        val mount = block("volumes", 4).map { it.trim() }.takeWhile { !it.startsWith("- store-data") }
        assertEquals(
            listOf(
                "- type: bind",
                "source: \${ANUBIS_STORE_PASSWORD_HOST_FILE:?scripts/store.sh sets it}",
                "target: /run/secrets/store.password",
                "read_only: true",
            ),
            mount,
        )
    }

    @Test
    fun `the container's log is bounded`() {
        assertEquals(
            listOf("driver: json-file", "options:", "max-size: \"10m\"", "max-file: \"3\""),
            block("logging", 4).map { it.trim() },
        )
    }
}
