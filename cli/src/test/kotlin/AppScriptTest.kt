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
 * `scripts/app.sh` (M3-2b S11): the report app's container. Offline and never near a real engine: a stub `docker`, first on PATH,
 * records its arguments and only the LENGTH of the app password variable; stdin of `docker exec` goes to a file the test reads. The
 * keystore directory, and HOME, point into a temporary directory. The passwords are fixed local values (no file is made or read);
 * `cert` is `AppCertScriptTest`'s.
 */
class AppScriptTest {
    private val repo = File(System.getProperty("repo.root"))
    private val tmp: Path = Files.createTempDirectory("anubis-app-script")
    private val tlsDir = tmp.resolve("config/tls")
    private val keystore = tlsDir.resolve("anubis.localhost.p12")
    private val dockerCalls = tmp.resolve("docker.calls")
    private val dockerStdin = tmp.resolve("docker.stdin")

    @AfterTest
    fun `remove the temporary directory`() {
        tmp.toFile().deleteRecursively()
    }


    private data class Result(val code: Int, val out: String, val err: String)

    private fun files(): Map<String, String> = mapOf("ANUBIS_APP_TLS_DIR" to tlsDir.toString())

    private fun app(
        vararg args: String,
        path: String = "${stubs()}:${System.getenv("PATH")}",
        extra: Map<String, String> = files(),
        script: String = "scripts/app.sh",
    ): Result {
        val out = tmp.resolve("out.txt").toFile()
        val err = tmp.resolve("err.txt").toFile()
        val process = ProcessBuilder("bash", script, *args).directory(repo).redirectOutput(out).redirectError(err).apply {
            environment().apply {
                keys.filter { it.startsWith("ANUBIS_") || it.startsWith("STUB_") }.forEach { remove(it) }
                put("HOME", tmp.toString())
                put("PATH", path)
                putAll(extra)
            }
        }.start()
        assertTrue(process.waitFor(30, TimeUnit.SECONDS), "app.sh ${args.toList()} did not finish")
        return Result(process.exitValue(), out.readText(), err.readText())
    }

    private fun stubs(): Path {
        val dir = tmp.resolve("stub-bin")
        if (!dir.resolve("docker").exists()) {
            Files.createDirectories(dir)
            // Builtins only (echo, read, printf): a test with a bare PATH reaches the stub too.
            val docker = dir.resolve("docker")
            docker.writeText(
                """
                #!/bin/bash
                echo "${'$'}* | user ${'$'}{ANUBIS_APP_USER} | port ${'$'}{ANUBIS_APP_PORT} | store ${'$'}{ANUBIS_STORE_PROJECT} | tls ${'$'}{ANUBIS_APP_HOST_TLS_DIR} | email ${'$'}{ANUBIS_APP_EMAIL} | app password length ${'$'}{#ANUBIS_APP_PASSWORD}" >> "$dockerCalls"
                case "${'$'}1" in
                  ps)
                    [ -z "${'$'}{STUB_STORE-abc123}" ] || echo "${'$'}{STUB_STORE-abc123}"
                    exit 0
                    ;;
                  exec)
                    while IFS= read -r line || [ -n "${'$'}line" ]; do printf '%s\n' "${'$'}line"; done > "$dockerStdin"
                    [ -z "${'$'}{STUB_EXEC_SAYS:-}" ] || echo "${'$'}{STUB_EXEC_SAYS}" >&2
                    exit "${'$'}{STUB_EXEC_EXIT:-0}"
                    ;;
                esac
                echo "stub docker output"
                exit "${'$'}{STUB_EXIT:-0}"
                """.trimIndent() + "\n",
            )
            docker.toFile().setExecutable(true)
        }
        return dir
    }

    /** A PATH with the stub docker and `dirname` only: nothing else the script might need is there. */
    private fun bare(withDocker: Boolean = true): String {
        val bare = Files.createDirectories(tmp.resolve("bare-bin"))
        if (!bare.resolve("dirname").exists()) Files.createSymbolicLink(bare.resolve("dirname"), Path.of("/usr/bin/dirname"))
        if (!bare.resolve("id").exists()) Files.createSymbolicLink(bare.resolve("id"), Path.of("/usr/bin/id"))
        if (withDocker && !bare.resolve("docker").exists()) Files.copy(stubs().resolve("docker"), bare.resolve("docker"))
        bare.resolve("docker").takeIf { it.exists() }?.toFile()?.setExecutable(true)
        return bare.toString()
    }

    private fun calls(): List<String> =
        if (dockerCalls.exists()) dockerCalls.readText().lines().filter { it.isNotEmpty() } else emptyList()

    private fun makeKeystore() {
        Files.createDirectories(tlsDir)
        keystore.writeText("stub p12")
    }

    private fun upCompose(email: String = "admin@anubis\\.local", passwordLength: Int = 0): Regex = Regex(
        """compose -p anubis-app -f \S*/ops/app/compose\.yaml up -d --build --wait \| user \d+:\d+ \| port 8091 \| """ +
            """store anubis \| tls ${Regex.escape("$tlsDir")} \| email $email \| app password length $passwordLength""",
    )

    @Test
    fun `up gives the role its fixed password and starts the app, and makes no password file`() {
        makeKeystore()
        val result = app("up")
        assertEquals(0, result.code, result.err)
        assertEquals("", result.err)
        val c = calls()
        assertEquals(3, c.size, c.toString())
        assertTrue(
            Regex(
                """ps -q --filter label=com\.docker\.compose\.project=anubis """ +
                    """--filter label=com\.docker\.compose\.service=postgres --filter status=running .*""",
            ).matches(c[0]),
            c[0],
        )
        assertTrue(Regex("""exec -i abc123 psql -X -q -v ON_ERROR_STOP=1 -1 -U anubis -d anubis -f - \|.*""").matches(c[1]), c[1])
        assertTrue(upCompose().matches(c[2]), c[2])
        // The SQL: the role file, then the login with the fixed password; no log-quieting block, no environment read.
        val sql = dockerStdin.readText()
        val role = repo.resolve("ops/postgres/report-role.sql").readText()
        assertEquals(role + "ALTER ROLE anubis_report LOGIN PASSWORD 'anubis_report';\n", sql)
        assertTrue(result.out.contains("app: up on https://anubis.localhost:8091 (project anubis-app)"), result.out)
        assertTrue(result.out.contains("app: sign in as admin@anubis.local with the default password, changeme"), result.out)
        assertTrue(result.out.contains("app: the keystore is $keystore"), result.out)
        // Nothing is made: the config directory holds the keystore's directory and nothing else.
        assertEquals(listOf("tls"), tlsDir.parent.toFile().list()!!.sorted())
        assertEquals(listOf("anubis.localhost.p12"), tlsDir.toFile().list()!!.sorted())
    }

    @Test
    fun `no command makes or reads a file under HOME but the ones the test names`() {
        makeKeystore()
        listOf("up", "status", "down").forEach { assertEquals(0, app(it).code, it) }
        val expected = setOf("config", "stub-bin", "out.txt", "err.txt", "docker.calls", "docker.stdin")
        assertEquals(expected, tmp.toFile().list()!!.toSet(), "HOME holds only the test's own files")
    }

    @Test
    fun `up with HOME alone keeps its keystore under the config directory`() {
        Files.createDirectories(tmp.resolve(".config/anubis/tls"))
        tmp.resolve(".config/anubis/tls/anubis.localhost.p12").writeText("stub p12")
        val result = app("up", extra = emptyMap())
        assertEquals(0, result.code, result.err)
        assertEquals(listOf("tls"), tmp.resolve(".config/anubis").toFile().list()!!.sorted(), "no password file")
        assertTrue(calls().last().contains("| tls ${tmp.resolve(".config/anubis/tls")} |"), calls().last())
    }

    @Test
    fun `the project, the port, the store project, the email and the password can be overridden`() {
        makeKeystore()
        val own = "my-own-password"
        val result = app(
            "up",
            extra = files() + mapOf(
                "ANUBIS_APP_PROJECT" to "anubis-app-wt",
                "ANUBIS_APP_PORT" to "28092",
                "ANUBIS_STORE_PROJECT" to "anubis-wt",
                "ANUBIS_APP_EMAIL" to "me@example.test",
                "ANUBIS_APP_PASSWORD" to own,
            ),
        )
        assertEquals(0, result.code, result.err)
        assertTrue(result.out.contains("app: up on https://anubis.localhost:28092 (project anubis-app-wt)"), result.out)
        assertTrue(result.out.contains("app: sign in as me@example.test with the password you gave in ANUBIS_APP_PASSWORD"), result.out)
        assertFalse(result.out.contains("changeme"), "the default is not claimed when the caller gave their own")
        val c = calls()
        assertTrue(c[0].contains("label=com.docker.compose.project=anubis-wt "), c[0])
        assertTrue(c[2].startsWith("compose -p anubis-app-wt -f "), c[2])
        assertTrue(c[2].contains("| port 28092 | store anubis-wt |"), c[2])
        assertTrue(c[2].contains("| email me@example.test | app password length ${own.length}"), c[2])
        // The value reaches compose through the environment only: never an argument, an output or the SQL.
        listOf(result.out, result.err, c.joinToString("\n"), dockerStdin.readText()).forEach { assertFalse(own in it) }
    }

    @Test
    fun `an app password under 8 characters is refused before anything runs, without showing it, and 8 is enough`() {
        makeKeystore()
        listOf("up", "status", "down").forEach { subcommand ->
            val result = app(subcommand, extra = files() + ("ANUBIS_APP_PASSWORD" to "short-1"))
            assertEquals(1, result.code, subcommand)
            assertEquals("app: ANUBIS_APP_PASSWORD must be at least 8 characters\n", result.err)
            assertFalse("short-1" in result.out + result.err)
        }
        assertTrue(calls().isEmpty())

        val enough = app("up", extra = files() + ("ANUBIS_APP_PASSWORD" to "12345678"))
        assertEquals(0, enough.code, enough.err)
        assertTrue(upCompose(passwordLength = 8).matches(calls().last()), calls().last())

        val empty = app("up", extra = files() + ("ANUBIS_APP_PASSWORD" to ""))
        assertEquals(0, empty.code, empty.err)
        assertTrue(empty.out.contains("with the default password"), "an empty override is no override")
    }

    @Test
    fun `the role's password is the one the compose file gives the app`() {
        makeKeystore()
        assertEquals(0, app("up").code)
        val given = Regex("""ALTER ROLE anubis_report LOGIN PASSWORD '([^']+)';""").find(dockerStdin.readText())!!.groupValues[1]
        val compose = repo.resolve("ops/app/compose.yaml").readLines()
        assertTrue(compose.any { it.trim() == "ANUBIS_REPORT_PASSWORD: $given" }, "compose and the script hold the same literal")
    }

    @Test
    fun `up refuses when the store is not running, before it runs anything`() {
        makeKeystore()
        val result = app("up", extra = files() + mapOf("STUB_STORE" to ""))
        assertEquals(1, result.code)
        assertEquals("app: the store is not running (project anubis): scripts/store.sh up\n", result.err)
        assertEquals(1, calls().size, "only the ps")
    }

    @Test
    fun `up refuses without the keystore and names the command that makes it`() {
        val result = app("up")
        assertEquals(1, result.code)
        assertEquals("app: no keystore at $keystore: run scripts/app.sh cert\n", result.err)
        assertEquals(1, calls().size)
        assertFalse(tlsDir.exists())
    }

    @Test
    fun `up cannot run without the role file, and a role that cannot be set up stops up and shows what psql said`() {
        makeKeystore()
        // A checkout without the role file: refused up front, before the exec, naming the file.
        val root = tmp.resolve("checkout")
        Files.createDirectories(root.resolve("scripts"))
        Files.copy(repo.resolve("scripts/app.sh").toPath(), root.resolve("scripts/app.sh"))
        val missing = app("up", script = root.resolve("scripts/app.sh").toString())
        assertEquals(1, missing.code)
        assertEquals("app: cannot read ${root.resolve("ops/postgres/report-role.sql")}\n", missing.err)
        assertEquals(1, calls().size, "only the ps ran: no exec, no compose")

        val result = app("up", extra = files() + mapOf("STUB_EXEC_EXIT" to "3", "STUB_EXEC_SAYS" to "psql: syntax error near here"))
        assertEquals(1, result.code)
        assertEquals("app: could not set up the store's report role:\npsql: syntax error near here\n", result.err)
        assertTrue(calls().none { it.startsWith("compose") }, "the app is not started")
        assertFalse(result.out.contains("app: up on"), result.out)
    }

    @Test
    fun `the script refuses to run as root, before it reads or makes anything`() {
        makeKeystore()
        val dir = Files.createDirectories(tmp.resolve("root-bin"))
        dir.resolve("id").writeText("#!/bin/bash\necho 0\n")
        dir.resolve("id").toFile().setExecutable(true)
        for (args in listOf(arrayOf("up"), arrayOf("status"), arrayOf("down"), arrayOf("cert"))) {
            val result = app(*args, path = "$dir:${stubs()}:${System.getenv("PATH")}")
            assertEquals(1, result.code, args.toList().toString())
            assertEquals("app: refusing to run as root: the keystore would be root's and so would the container's user\n", result.err)
        }
        assertTrue(calls().isEmpty())
    }

    @Test
    fun `a failing docker compose fails up with its exit code`() {
        makeKeystore()
        val result = app("up", extra = files() + mapOf("STUB_EXIT" to "17"))
        assertEquals(17, result.code)
        assertFalse(result.out.contains("app: up on"), result.out)
    }

    @Test
    fun `status shows the container and whether the keystore exists, and makes nothing`() {
        val before = app("status")
        assertEquals(0, before.code, before.err)
        assertTrue(before.out.startsWith("stub docker output\n"), before.out)
        assertTrue(before.out.contains("file: $keystore (missing)"), before.out)
        assertFalse(tlsDir.exists())
        assertTrue(calls().single().startsWith("compose -p anubis-app -f "), calls().single())
        assertTrue(calls().single().contains(" ps | "), calls().single())

        makeKeystore()
        assertEquals(0, app("up").code)
        val after = app("status")
        assertTrue(after.out.contains("file: $keystore (present)"), after.out)
    }

    @Test
    fun `status says what it can when docker fails, and fails with docker's code`() {
        val result = app("status", extra = files() + mapOf("STUB_EXIT" to "17"))
        assertEquals(17, result.code)
        assertTrue(result.out.contains("stub docker output"), result.out)
    }

    @Test
    fun `down stops the container and removes nothing else`() {
        makeKeystore()
        assertEquals(0, app("up").code)
        val result = app("down")
        assertEquals(0, result.code, result.err)
        assertTrue(result.out.contains("app: down (project anubis-app); the store and the keystore are kept"), result.out)
        assertTrue(calls().last().contains(" down | "), calls().last())
        assertFalse(calls().filter { it.startsWith("compose") }.any { Regex("""(^|\s)(-v|--volumes)(\s|$)""").containsMatchIn(it) })
        assertTrue(keystore.exists())
    }

    @Test
    fun `a missing docker is refused with a message`() {
        makeKeystore()
        listOf("up", "status", "down").forEach { subcommand ->
            val result = app(subcommand, path = bare(withDocker = false))
            assertEquals(1, result.code, subcommand)
            assertEquals("app: docker is not on the PATH\n", result.err)
        }
    }

    @Test
    fun `a bad port is refused before anything runs`() {
        val refusals = mapOf(
            "abc" to "app: ANUBIS_APP_PORT must be a port number\n",
            "80x" to "app: ANUBIS_APP_PORT must be a port number\n",
            "0" to "app: ANUBIS_APP_PORT must be a port from 1 to 65535\n",
            "65536" to "app: ANUBIS_APP_PORT must be a port from 1 to 65535\n",
        )
        refusals.forEach { (bad, message) ->
            val result = app("status", extra = files() + mapOf("ANUBIS_APP_PORT" to bad))
            assertEquals(1, result.code, bad)
            assertEquals(message, result.err)
        }
        assertTrue(calls().isEmpty())
    }

    @Test
    fun `a relative keystore directory override is refused`() {
        val result = app("status", extra = mapOf("ANUBIS_APP_TLS_DIR" to "relative/path"))
        assertEquals(1, result.code)
        assertEquals("app: ANUBIS_APP_TLS_DIR must be an absolute path\n", result.err)
        assertTrue(calls().isEmpty())
    }

    @Test
    fun `a wrong command line is a usage error`() {
        val usage = "usage: scripts/app.sh cert | up | status | down\n"
        listOf(
            arrayOf(),
            arrayOf("bogus"),
            arrayOf("up", "now"),
            arrayOf("down", "-v"),
            arrayOf("cert", "x"),
            arrayOf("evidence", "on"),
            arrayOf("-v"),
        ).forEach { args ->
            val result = app(*args)
            assertEquals(2, result.code, args.toList().toString())
            assertEquals(usage, result.err)
        }
        assertTrue(calls().isEmpty())
        assertFalse(tlsDir.exists())
    }
}
