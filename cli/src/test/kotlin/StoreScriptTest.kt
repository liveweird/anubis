package ch.nokillswit.anubis.cli

import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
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
 * its arguments, the path of the password file compose is told to mount and the LENGTH of a password variable (which must be 0: the
 * password reaches the container as a mounted file, never as a variable); the password file, HOME and the compose project all point into a
 * temporary directory.
 */
class StoreScriptTest {
    private val repo = File(System.getProperty("repo.root"))
    private val tmp: Path = Files.createTempDirectory("anubis-store-script")
    private val passwordFile = tmp.resolve("config/store.password")
    private val dockerCalls = tmp.resolve("docker.calls")

    @AfterTest
    fun `remove the temporary directory`() {
        tmp.toFile().deleteRecursively()
    }

    private data class Result(val code: Int, val out: String, val err: String)

    private fun store(
        vararg args: String,
        path: String = "${stubDocker()}:${System.getenv("PATH")}",
        extra: Map<String, String> = mapOf("ANUBIS_STORE_PASSWORD_FILE" to passwordFile.toString()),
    ): Result {
        val out = tmp.resolve("out.txt").toFile()
        val err = tmp.resolve("err.txt").toFile()
        val process = ProcessBuilder("bash", "scripts/store.sh", *args).directory(repo).redirectOutput(out).redirectError(err).apply {
            environment().apply {
                remove("ANUBIS_STORE_PROJECT")
                remove("ANUBIS_STORE_PORT")
                remove("ANUBIS_STORE_PASSWORD_FILE")
                remove("ANUBIS_STORE_PASSWORD")
                put("HOME", tmp.toString())
                put("PATH", path)
                putAll(extra)
            }
        }.start()
        assertTrue(process.waitFor(30, TimeUnit.SECONDS), "store.sh ${args.toList()} did not finish")
        return Result(process.exitValue(), out.readText(), err.readText())
    }

    /** A `docker` that records its arguments, the password variable's length (never its value) and the port, then exits STUB_EXIT. */
    private fun stubDocker(): Path {
        val dir = tmp.resolve("stub-bin")
        val script = dir.resolve("docker")
        if (!script.exists()) {
            Files.createDirectories(dir)
            script.writeText(
                """
                #!/bin/bash
                echo "${'$'}* | password file ${'$'}{ANUBIS_STORE_PASSWORD_HOST_FILE} | password variable length ${'$'}{#ANUBIS_STORE_PASSWORD} | port ${'$'}{ANUBIS_STORE_PORT}" >> "$dockerCalls"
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

    private fun compose(call: String, project: String = "anubis", file: Path = passwordFile, port: String = "5441"): Regex =
        Regex(
            """compose -p $project -f \S*/ops/postgres/compose\.yaml $call \| password file ${Regex.escape(file.toString())} \| """ +
                """password variable length 0 \| port $port""",
        )

    @Test
    fun `up makes the password file, 48 hex characters in a 0600 file, starts the container and keeps the file on a second up`() {
        val first = store("up")
        assertEquals(0, first.code, first.err)
        assertEquals("", first.err)
        assertTrue(first.out.contains("store: made the password file $passwordFile"), first.out)
        assertTrue(first.out.contains("store: up on 127.0.0.1:5441 (project anubis)"), first.out)
        val password = passwordFile.readText().trim()
        assertTrue(Regex("[0-9a-f]{48}").matches(password), "48 lowercase hex characters")
        assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(passwordFile)))
        assertEquals(listOf("store.password"), passwordFile.parent.toFile().list()!!.filter { it.startsWith("store.password") })
        assertEquals(1, calls().size, calls().toString())
        assertTrue(compose("up -d --wait").matches(calls().single()), calls().single())

        val second = store("up")
        assertEquals(0, second.code, second.err)
        assertFalse(second.out.contains("made the password file"), second.out)
        assertEquals(password, passwordFile.readText().trim())
        assertEquals(2, calls().size)
        listOf(first.out, first.err, second.out, second.err, dockerCalls.readText()).forEach {
            assertFalse(it.contains(password), "the password is never printed or passed on a command line")
        }
    }

    @Test
    fun `up with HOME alone puts the password file under the config directory`() {
        val result = store("up", extra = emptyMap())
        assertEquals(0, result.code, result.err)
        assertTrue(tmp.resolve(".config/anubis/store.password").exists())
    }

    @Test
    fun `status shows the container and whether the password file exists, and makes nothing`() {
        val missing = store("status")
        assertEquals(0, missing.code, missing.err)
        assertTrue(missing.out.startsWith("stub docker output\n"), missing.out)
        assertTrue(missing.out.contains("password file: $passwordFile (missing: scripts/store.sh up)"), missing.out)
        assertFalse(passwordFile.exists())
        assertTrue(compose("ps").matches(calls().single()), calls().single())

        assertEquals(0, store("up").code)
        val present = store("status")
        assertEquals(0, present.code, present.err)
        assertTrue(present.out.contains("password file: $passwordFile (present)"), present.out)
        assertTrue(compose("ps").matches(calls().last()), calls().last())
    }

    @Test
    fun `down stops the container and never removes the volume`() {
        assertEquals(0, store("up").code)
        val result = store("down")
        assertEquals(0, result.code, result.err)
        assertTrue(result.out.contains("store: down (project anubis); the data volume is kept"), result.out)
        assertTrue(compose("down").matches(calls().last()), calls().last())
        assertFalse(dockerCalls.readText().lines().any { Regex("""(^|\s)(-v|--volumes)(\s|$)""").containsMatchIn(it) })
        assertTrue(passwordFile.exists(), "down keeps the password: the volume's data is keyed to it")
    }

    @Test
    fun `the project, the port and the password file can be overridden`() {
        val other = tmp.resolve("other/pw")
        val result = store(
            "up",
            extra = mapOf(
                "ANUBIS_STORE_PROJECT" to "anubis-verify",
                "ANUBIS_STORE_PORT" to "15441",
                "ANUBIS_STORE_PASSWORD_FILE" to other.toString(),
            ),
        )
        assertEquals(0, result.code, result.err)
        assertTrue(result.out.contains("store: up on 127.0.0.1:15441 (project anubis-verify)"), result.out)
        val expected = compose("up -d --wait", project = "anubis-verify", file = other, port = "15441")
        assertTrue(expected.matches(calls().single()), calls().single())
        assertTrue(other.exists())
        assertFalse(passwordFile.exists())
    }

    @Test
    fun `a failing docker fails the command with its exit code`() {
        val result = store("up", extra = mapOf("ANUBIS_STORE_PASSWORD_FILE" to passwordFile.toString(), "STUB_EXIT" to "17"))
        assertEquals(17, result.code)
        assertFalse(result.out.contains("store: up on"), result.out)
    }

    @Test
    fun `status still says whether the password file exists when docker fails, and fails with docker's code`() {
        val result = store("status", extra = mapOf("ANUBIS_STORE_PASSWORD_FILE" to passwordFile.toString(), "STUB_EXIT" to "17"))
        assertEquals(17, result.code)
        assertTrue(result.out.endsWith("password file: $passwordFile (missing: scripts/store.sh up)\n"), result.out)
    }

    @Test
    fun `the password file's directory is made for its owner alone, and a relative path is refused`() {
        val nested = tmp.resolve("fresh/dir/store.password")
        val result = store("up", extra = mapOf("ANUBIS_STORE_PASSWORD_FILE" to nested.toString()))
        assertEquals(0, result.code, result.err)
        assertEquals("rwx------", PosixFilePermissions.toString(Files.getPosixFilePermissions(nested.parent)))
        assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(nested)))

        val relative = store("up", extra = mapOf("ANUBIS_STORE_PASSWORD_FILE" to "relative/store.password"))
        assertEquals(1, relative.code)
        assertEquals("store: ANUBIS_STORE_PASSWORD_FILE must be an absolute path\n", relative.err)
        assertEquals(1, calls().size, "the relative path never reached docker")
    }

    @Test
    fun `the password reaches compose as a file to mount and in no variable or argument`() {
        assertEquals(0, store("up").code)
        val password = passwordFile.readText().trim()
        listOf("status", "down").forEach { assertEquals(0, store(it).code) }
        assertEquals(3, calls().size)
        calls().forEach {
            assertTrue(it.contains(" | password file $passwordFile | password variable length 0 | "), it)
            assertFalse(it.contains(password), it)
        }
    }

    @Test
    fun `a password file that is not a regular file is refused before docker runs`() {
        Files.createDirectories(passwordFile)
        val result = store("up")
        assertEquals(1, result.code)
        assertEquals("store: $passwordFile is not a regular file\n", result.err)
        assertTrue(calls().isEmpty())
    }

    @Test
    fun `an empty password file is refused, not used`() {
        Files.createDirectories(passwordFile.parent)
        passwordFile.writeText("")
        val result = store("up")
        assertEquals(1, result.code)
        assertEquals("store: $passwordFile is empty: put the store's password back (no volume yet: remove it, then up)\n", result.err)
        assertTrue(calls().isEmpty())

        passwordFile.writeText("\n\n")
        assertEquals(1, store("up").code, "newlines alone are an empty password, as the container would read it")
        assertTrue(calls().isEmpty())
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
        assertFalse(passwordFile.exists(), "no docker, no password file")
    }

    @Test
    fun `a missing openssl is refused before anything is made`() {
        val bare = Files.createDirectories(tmp.resolve("bare-bin"))
        Files.createSymbolicLink(bare.resolve("dirname"), Path.of("/usr/bin/dirname"))
        Files.copy(stubDocker().resolve("docker"), bare.resolve("docker"))
        bare.resolve("docker").toFile().setExecutable(true)
        val result = store("up", path = bare.toString())
        assertEquals(1, result.code)
        assertEquals("store: openssl is needed to make $passwordFile\n", result.err)
        assertFalse(passwordFile.exists())
        assertTrue(calls().isEmpty())
    }

    @Test
    fun `a password file that cannot be made stops up before docker runs`() {
        Files.createDirectories(tmp.resolve("config")).toFile().setWritable(false)
        try {
            val result = store("up")
            assertEquals(1, result.code)
            assertTrue(result.err.contains("could not make $passwordFile"), result.err)
            assertTrue(calls().isEmpty())
        } finally {
            tmp.resolve("config").toFile().setWritable(true)
        }
    }

    @Test
    fun `a wrong command line is a usage error`() {
        listOf(arrayOf(), arrayOf("bogus"), arrayOf("up", "now"), arrayOf("down", "-v"), arrayOf("-v")).forEach { args ->
            val result = store(*args)
            assertEquals(2, result.code, args.toList().toString())
            assertEquals("usage: scripts/store.sh up | status | down\n", result.err)
        }
        assertTrue(calls().isEmpty())
        assertFalse(passwordFile.exists())
    }
}
