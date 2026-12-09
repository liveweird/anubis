package ch.nokillswit.anubis.cli

import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * `scripts/store.sh` (M3-1): the store's container. Offline and never near a real engine: a stub `docker`, first on PATH, records
 * its arguments, the port and the number of password variables in its environment (which must be 0: the password is the compose
 * file's committed literal, so the script passes none and makes no file); HOME and the compose project point into a temporary
 * directory.
 */
class StoreScriptTest {
    private val repo = File(System.getProperty("repo.root"))
    private val tmp: Path = Files.createTempDirectory("anubis-store-script")
    private val home: Path = Files.createDirectories(tmp.resolve("home"))
    private val dockerCalls = tmp.resolve("docker.calls")

    @AfterTest
    fun `remove the temporary directory`() {
        tmp.toFile().deleteRecursively()
    }

    private data class Result(val code: Int, val out: String, val err: String)

    private fun store(
        vararg args: String,
        path: String = "${stubDocker()}:${System.getenv("PATH")}",
        extra: Map<String, String> = emptyMap(),
    ): Result {
        val out = tmp.resolve("out.txt").toFile()
        val err = tmp.resolve("err.txt").toFile()
        val process = ProcessBuilder("bash", "scripts/store.sh", *args).directory(repo).redirectOutput(out).redirectError(err).apply {
            environment().apply {
                keys.filter { it.startsWith("ANUBIS_STORE") || it.contains("PASSWORD", ignoreCase = true) }.forEach { remove(it) }
                put("HOME", home.toString())
                put("PATH", path)
                putAll(extra)
            }
        }.start()
        assertTrue(process.waitFor(30, TimeUnit.SECONDS), "store.sh ${args.toList()} did not finish")
        return Result(process.exitValue(), out.readText(), err.readText())
    }

    /** A `docker` that records its arguments, the number of password variables (never a value) and the port, then exits STUB_EXIT. */
    private fun stubDocker(): Path {
        val dir = tmp.resolve("stub-bin")
        val script = dir.resolve("docker")
        if (!script.exists()) {
            Files.createDirectories(dir)
            script.writeText(
                """
                #!/bin/bash
                names=${'$'}(env | cut -d= -f1 | grep -ci password || true)
                echo "${'$'}* | password variables ${'$'}names | port ${'$'}{ANUBIS_STORE_PORT}" >> "$dockerCalls"
                echo "stub docker output"
                exit "${'$'}{STUB_EXIT:-0}"
                """.trimIndent() + "\n",
            )
            script.toFile().setExecutable(true)
        }
        return dir
    }

    private fun calls(): List<String> =
        if (dockerCalls.exists()) dockerCalls.readText().lines().filter { it.isNotEmpty() } else emptyList()

    private fun compose(call: String, project: String = "anubis", port: String = "5441"): Regex =
        Regex("""compose -p $project -f \S*/ops/postgres/compose\.yaml $call \| password variables 0 \| port $port""")

    @Test
    fun `up starts the container and waits until it is healthy, and writes no file`() {
        val first = store("up")
        assertEquals(0, first.code, first.err)
        assertEquals("", first.err)
        assertTrue(first.out.contains("store: up on 127.0.0.1:5441 (project anubis)"), first.out)
        assertEquals(1, calls().size, calls().toString())
        assertTrue(compose("up -d --wait").matches(calls().single()), calls().single())
        assertEquals(emptyList(), home.toFile().list()!!.toList(), "HOME stays empty: the script makes no file of its own")

        assertEquals(0, store("up").code)
        assertEquals(2, calls().size)
        assertEquals(emptyList(), home.toFile().list()!!.toList())
    }

    @Test
    fun `status shows the container and makes nothing`() {
        val result = store("status")
        assertEquals(0, result.code, result.err)
        assertEquals("stub docker output\n", result.out)
        assertTrue(compose("ps").matches(calls().single()), calls().single())
        assertEquals(emptyList(), home.toFile().list()!!.toList())
    }

    @Test
    fun `down stops the container and never removes the volume`() {
        assertEquals(0, store("up").code)
        val result = store("down")
        assertEquals(0, result.code, result.err)
        assertTrue(result.out.contains("store: down (project anubis); the data volume and the backups volume are kept"), result.out)
        assertTrue(compose("down").matches(calls().last()), calls().last())
        assertFalse(dockerCalls.readText().lines().any { Regex("""(^|\s)(-v|--volumes)(\s|$)""").containsMatchIn(it) })
    }

    @Test
    fun `the project and the port can be overridden, and compose gets no password in any variable or argument`() {
        val result = store("up", extra = mapOf("ANUBIS_STORE_PROJECT" to "anubis-verify", "ANUBIS_STORE_PORT" to "15441"))
        assertEquals(0, result.code, result.err)
        assertTrue(result.out.contains("store: up on 127.0.0.1:15441 (project anubis-verify)"), result.out)
        assertTrue(compose("up -d --wait", project = "anubis-verify", port = "15441").matches(calls().single()), calls().single())
        assertEquals(emptyList(), home.toFile().list()!!.toList())
    }

    @Test
    fun `a failing docker fails the command with its exit code`() {
        val result = store("up", extra = mapOf("STUB_EXIT" to "17"))
        assertEquals(17, result.code)
        assertFalse(result.out.contains("store: up on"), result.out)
    }

    @Test
    fun `a missing docker is refused with a message`() {
        val bare = Files.createDirectories(tmp.resolve("bare-bin"))
        Files.createSymbolicLink(bare.resolve("dirname"), Path.of("/usr/bin/dirname"))
        listOf("up", "status", "down").forEach { subcommand ->
            val result = store(subcommand, path = bare.toString())
            assertEquals(1, result.code, subcommand)
            assertEquals("store: docker is not on the PATH\n", result.err)
        }
        assertEquals(emptyList(), home.toFile().list()!!.toList())
    }

    @Test
    fun `a wrong command line is a usage error`() {
        listOf(arrayOf(), arrayOf("bogus"), arrayOf("up", "now"), arrayOf("down", "-v"), arrayOf("-v")).forEach { args ->
            val result = store(*args)
            assertEquals(2, result.code, args.toList().toString())
            assertEquals("usage: scripts/store.sh up | status | down | backup | backups | verify NAME | restore NAME [--yes]\n", result.err)
        }
        assertTrue(calls().isEmpty())
    }
}
