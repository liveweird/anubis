package ch.nokillswit.anubis

import ch.nokillswit.anubis.store.PostgresStore
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The store's compose file (`ops/postgres/compose.yaml`): its password is the family's committed literal, the one the CLI is built
 * with, and the loopback publishing of its port is the whole boundary; its log is bounded. The image pin is [StoreImagePinTest]'s.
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
    fun `the password is the fixed local one of the family's stacks, the one the CLI is built with`() {
        val environment = block("environment", 4).map { it.trim() }
        assertTrue("POSTGRES_PASSWORD: ${PostgresStore.LOCAL_PASSWORD}" in environment, environment.toString())
        assertFalse(compose.any { "PASSWORD_FILE" in it || "/run/secrets" in it }, "no password file")
        assertFalse(compose.any { "type: bind" in it }, "nothing is mounted from the host")
        assertFalse(environment.any { "\${" in it }, "no variable in the environment: the literal is the password")
    }

    @Test
    fun `the store is published on the host's loopback only`() {
        val ports = block("ports", 4).map { it.trim() }
        assertEquals(listOf("- \"127.0.0.1:\${ANUBIS_STORE_PORT:-5441}:5432\""), ports)
    }

    @Test
    fun `the store answers to anubis-store on its network`() {
        assertEquals(listOf("default:", "aliases:", "- anubis-store"), block("networks", 4).map { it.trim() })
    }

    @Test
    fun `the store takes no new privilege and forks a bounded number of processes`() {
        assertEquals(listOf("- no-new-privileges:true"), block("security_opt", 4).map { it.trim() })
        assertEquals("pids_limit: 256", compose.single { it.trim().startsWith("pids_limit:") }.trim())
        assertEquals("mem_limit: 512m", compose.single { it.trim().startsWith("mem_limit:") }.trim())
    }

    @Test
    fun `the container's log is bounded`() {
        assertEquals(
            listOf("driver: json-file", "options:", "max-size: \"10m\"", "max-file: \"3\""),
            block("logging", 4).map { it.trim() },
        )
    }
}
