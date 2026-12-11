package ch.nokillswit.anubis.cli

import ch.nokillswit.anubis.cli.AppDockerStub.Thing
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * `scripts/app.sh` (M3-2b S11): the report app's container. Offline and never near a real engine: a stub `docker` ([AppDockerStub]),
 * first on PATH, records its calls and only the LENGTH of the app password variable; stdin of `docker exec` goes to a file the test
 * reads. HOME points into a temporary directory, and the script must make nothing in it: the passwords are fixed local values and
 * the keystore is a Docker volume. `cert` and `certificate` are `AppCertScriptTest`'s.
 */
class AppScriptTest {
    private val repo = File(System.getProperty("repo.root"))
    private val tmp: Path = Files.createTempDirectory("anubis-app-script")
    private val docker = AppDockerStub(tmp)
    /** The release of this checkout (`version = "x.y.z"` of the root build script), the image's version label. */
    private val version = Regex("""^version = "([^"]+)"$""", RegexOption.MULTILINE)
        .find(File(System.getProperty("repo.root"), "build.gradle.kts").readText())!!.groupValues[1]

    @AfterTest
    fun `remove the temporary directory`() {
        tmp.toFile().deleteRecursively()
    }

    private data class Result(val code: Int, val out: String, val err: String)

    private fun app(
        vararg args: String,
        path: String = "${docker.install()}:${System.getenv("PATH")}",
        extra: Map<String, String> = emptyMap(),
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

    /** A PATH with the stub docker and `dirname` only: nothing else the script might need is there. */
    private fun bare(withDocker: Boolean = true): String {
        val bare = Files.createDirectories(tmp.resolve("bare-bin"))
        if (!bare.resolve("dirname").exists()) Files.createSymbolicLink(bare.resolve("dirname"), Path.of("/usr/bin/dirname"))
        if (!bare.resolve("id").exists()) Files.createSymbolicLink(bare.resolve("id"), Path.of("/usr/bin/id"))
        if (withDocker && !bare.resolve("docker").exists()) Files.copy(docker.install().resolve("docker"), bare.resolve("docker"))
        bare.resolve("docker").takeIf { it.exists() }?.toFile()?.setExecutable(true)
        return bare.toString()
    }

    private fun calls(): List<String> = docker.calls().map { it.line() }

    private fun upCompose(project: String = "anubis-app", volume: String = "anubis-app_tls", passwordLength: Int = 0): Regex = Regex(
        """compose -p ${Regex.escape(project)} -f \S*/ops/app/compose\.yaml up -d --wait \| """ +
            """port=8091 store=anubis volume=${Regex.escape(volume)} email=\S+ pwlen=$passwordLength """ +
            """version=${Regex.escape(version)} revision=${docker.head} dirty=false""",
    )

    @Test
    fun `up gives the role its fixed password, builds the image, makes the keystore in a new volume and starts the app, making no file`() {
        val result = app("up")
        assertEquals(0, result.code, result.err)
        assertEquals("", result.err)
        val c = docker.calls()
        assertEquals(
            listOf("ps", "exec", "compose", "volume", "volume", "run", "compose"),
            c.map { it.args.first() },
            c.map { it.line() }.toString(),
        )
        assertTrue(
            Regex(
                """ps -q --filter label=com\.docker\.compose\.project=anubis """ +
                    """--filter label=com\.docker\.compose\.service=postgres --filter status=running \| .*""",
            ).matches(c[0].line()),
            c[0].line(),
        )
        assertEquals(
            listOf("exec", "-i", "abc123", "psql", "-X", "-q", "-v", "ON_ERROR_STOP=1", "-1", "-U", "anubis", "-d", "anubis", "-f", "-"),
            c[1].args,
        )
        assertEquals(listOf("-p", "anubis-app", "-f"), c[2].args.subList(1, 4))
        assertTrue(c[2].args.first() == "compose" && c[2].args.last() == "build", c[2].line())
        assertEquals(listOf("volume", "inspect", "anubis-app_tls"), c[3].args)
        assertEquals(listOf("volume", "create", "anubis-app_tls"), c[4].args)
        assertEquals("run", c[5].args.first())
        assertTrue("-genkeypair" in c[5].args)
        assertTrue(upCompose().matches(c[6].line()), c[6].line())
        // The SQL: the role file, then the login with the fixed password; no log-quieting block, no environment read.
        val role = repo.resolve("ops/postgres/report-role.sql").readText()
        assertEquals(role + "ALTER ROLE anubis_report LOGIN PASSWORD 'anubis_report';\n", docker.stdinFile.readText())
        assertTrue(result.out.contains("app: up on https://anubis.localhost:8091 (project anubis-app)"), result.out)
        assertTrue(result.out.contains("app: sign in as admin@anubis.local with the default password, changeme"), result.out)
        assertTrue(result.out.contains("app: the keystore is in the volume anubis-app_tls"), result.out)
        assertTrue(result.out.contains("app: made the keystore in the volume anubis-app_tls"), result.out)
    }

    @Test
    fun `no command makes or reads a file under HOME`() {
        listOf("up", "cert", "certificate", "status", "down").forEach { assertEquals(0, app(it).code, it) }
        val expected = setOf("stub-bin", "docker-state", "docker.calls", "docker.stdin", "out.txt", "err.txt")
        assertEquals(expected, tmp.toFile().list()!!.toSet(), "HOME holds only the test's own files")
    }

    @Test
    fun `up keeps a keystore the volume already has, and makes one when the volume has none`() {
        docker.make(Thing.VOLUME)
        docker.make(Thing.KEYSTORE)
        val kept = app("up")
        assertEquals(0, kept.code, kept.err)
        assertTrue(kept.out.contains("app: the keystore in the volume anubis-app_tls exists; kept"), kept.out)
        assertTrue(docker.calls().none { "-genkeypair" in it.args || it.args.take(2) == listOf("volume", "create") })

        val empty = AppDockerStub(Files.createTempDirectory(tmp, "empty"))
        empty.make(Thing.VOLUME)
        val made = app("up", path = "${empty.install()}:${System.getenv("PATH")}")
        assertEquals(0, made.code, made.err)
        assertTrue(made.out.contains("app: made the keystore in the volume anubis-app_tls"), made.out)
        assertTrue(empty.calls().none { it.args.take(2) == listOf("volume", "create") }, "the volume was there: not made again")
        assertTrue(empty.calls().any { "-genkeypair" in it.args })
        assertTrue(empty.has(Thing.KEYSTORE))
    }

    @Test
    fun `the project, port, store project, email and password can be overridden, and the volume and the image follow the project`() {
        val own = "my-own-password"
        val result = app(
            "up",
            extra = mapOf(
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
        val c = docker.calls()
        assertTrue(c[0].line().contains("label=com.docker.compose.project=anubis-wt "), c[0].line())
        val up = c.last().line()
        assertTrue(up.startsWith("compose -p anubis-app-wt -f "), up)
        val settings = "port=28092 store=anubis-wt volume=anubis-app-wt_tls email=me@example.test pwlen=${own.length}"
        assertTrue(up.endsWith(" | $settings version=$version revision=${docker.head} dirty=false"), up)
        val run = c.single { it.args.first() == "run" }.args
        assertTrue("type=volume,source=anubis-app-wt_tls,target=/run/tls" in run && "anubis-app-wt-app" in run, run.toString())
        // The value reaches compose through the environment only: never an argument, an output or the SQL.
        listOf(result.out, result.err, calls().joinToString("\n"), docker.stdinFile.readText()).forEach { assertFalse(own in it) }
    }

    @Test
    fun `an app password under 8 characters is refused before anything runs, without showing it, and 8 is enough`() {
        listOf("up", "cert", "status", "down").forEach { subcommand ->
            val result = app(subcommand, extra = mapOf("ANUBIS_APP_PASSWORD" to "short-1"))
            assertEquals(1, result.code, subcommand)
            assertEquals("app: ANUBIS_APP_PASSWORD must be at least 8 characters\n", result.err)
            assertFalse("short-1" in result.out + result.err)
        }
        assertTrue(calls().isEmpty())

        val enough = app("up", extra = mapOf("ANUBIS_APP_PASSWORD" to "12345678"))
        assertEquals(0, enough.code, enough.err)
        assertTrue(upCompose(passwordLength = 8).matches(calls().last()), calls().last())

        val empty = app("up", extra = mapOf("ANUBIS_APP_PASSWORD" to ""))
        assertEquals(0, empty.code, empty.err)
        assertTrue(empty.out.contains("with the default password"), "an empty override is no override")
    }

    @Test
    fun `an app password of only whitespace is refused as blank, as the app would, before anything runs and without showing it`() {
        listOf(" ", "          ", "\t\t\t\t\t\t\t\t\t", " \n ").forEach { blank ->
            listOf("up", "cert", "status", "down").forEach { subcommand ->
                val result = app(subcommand, extra = mapOf("ANUBIS_APP_PASSWORD" to blank))
                assertEquals(1, result.code, "$subcommand '$blank'")
                assertEquals("app: ANUBIS_APP_PASSWORD must not be blank\n", result.err)
            }
        }
        assertTrue(calls().isEmpty())
        // A password with real characters among whitespace is not blank (the app does not trim it).
        assertEquals(0, app("up", extra = mapOf("ANUBIS_APP_PASSWORD" to "  pass  word  ")).code)
    }

    @Test
    fun `the role's password is the one the compose file gives the app`() {
        assertEquals(0, app("up").code)
        val given = Regex("""ALTER ROLE anubis_report LOGIN PASSWORD '([^']+)';""").find(docker.stdinFile.readText())!!.groupValues[1]
        val compose = repo.resolve("ops/app/compose.yaml").readLines()
        assertTrue(compose.any { it.trim() == "ANUBIS_REPORT_PASSWORD: $given" }, "compose and the script hold the same literal")
    }

    @Test
    fun `up refuses when the store is not running, before it runs anything`() {
        val result = app("up", extra = mapOf("STUB_STORE" to ""))
        assertEquals(1, result.code)
        assertEquals("app: the store is not running (project anubis): scripts/store.sh up\n", result.err)
        assertEquals(1, calls().size, "only the ps")
    }

    @Test
    fun `up cannot run without the role file, and a role that cannot be set up stops up and shows what psql said`() {
        // A checkout without the role file: refused up front, before the exec, naming the file.
        val root = tmp.resolve("checkout")
        Files.createDirectories(root.resolve("scripts"))
        Files.copy(repo.resolve("scripts/app.sh").toPath(), root.resolve("scripts/app.sh"))
        val missing = app("up", script = root.resolve("scripts/app.sh").toString())
        assertEquals(1, missing.code)
        assertEquals("app: cannot read ${root.resolve("ops/postgres/report-role.sql")}\n", missing.err)
        assertEquals(1, calls().size, "only the ps ran: no exec, no compose")

        val result = app("up", extra = mapOf("STUB_EXEC_EXIT" to "3", "STUB_EXEC_SAYS" to "psql: syntax error near here"))
        assertEquals(1, result.code)
        assertEquals("app: could not set up the store's report role:\npsql: syntax error near here\n", result.err)
        assertTrue(calls().none { it.startsWith("compose") }, "the app is not started")
        assertFalse(result.out.contains("app: up on"), result.out)
    }

    @Test
    fun `a failing docker compose fails up with its exit code`() {
        val result = app("up", extra = mapOf("STUB_EXIT" to "17"))
        assertEquals(17, result.code)
        assertFalse(result.out.contains("app: up on"), result.out)
    }

    @Test
    fun `status shows the container and whether the keystore volume exists, and makes nothing`() {
        val before = app("status")
        assertEquals(0, before.code, before.err)
        assertTrue(before.out.startsWith("stub docker output\n"), before.out)
        assertTrue(before.out.contains("volume: anubis-app_tls (missing)"), before.out)
        assertTrue(docker.calls().none { it.args.take(2) == listOf("volume", "create") })
        assertTrue(calls().first().startsWith("compose -p anubis-app -f "), calls().first())
        assertTrue(calls().first().contains(" ps | "), calls().first())

        assertEquals(0, app("up").code)
        val after = app("status")
        assertTrue(after.out.contains("volume: anubis-app_tls (present)"), after.out)
    }

    @Test
    fun `up and cert label the image with the commit and whether the tree has changes, and unknown when git cannot say`() {
        fun built(subcommand: String, extra: Map<String, String> = emptyMap()): String {
            val fresh = AppDockerStub(Files.createTempDirectory(tmp, "labels"))
            val result = app(subcommand, path = "${fresh.install()}:${System.getenv("PATH")}", extra = extra)
            assertEquals(0, result.code, result.err)
            return fresh.calls().first { it.args.first() == "compose" && "build" in it.args || "up" in it.args }.env
        }
        val fixed = "revision=${docker.head} dirty="
        assertTrue(built("up").endsWith("$fixed" + "false"))
        assertTrue(built("cert").endsWith("$fixed" + "false"))
        assertTrue(built("up", mapOf("STUB_GIT_STATUS" to "?? new.txt\n M a.kt")).endsWith("$fixed" + "true"))
        assertTrue(built("cert", mapOf("STUB_GIT_STATUS" to " M a.kt")).endsWith("$fixed" + "true"))
        val unknown = "revision=unknown dirty=unknown"
        listOf("not a hash", "", docker.head.dropLast(1), docker.head.uppercase()).forEach {
            assertTrue(built("up", mapOf("STUB_GIT_HEAD" to it)).endsWith(unknown), "[$it]")
        }
        assertTrue(built("up", mapOf("STUB_GIT_EXIT" to "128")).endsWith(unknown))
        assertEquals(0, app("cert", path = bare()).code)
        assertTrue(docker.calls().first { "build" in it.args }.env.endsWith(unknown), "no git on the PATH")
        // Commands that build nothing pass unknown, which the compose file's defaults also say.
        assertEquals(0, app("status").code)
        assertTrue(docker.calls().last { it.args.last() == "ps" }.env.endsWith(unknown), docker.calls().toString())
    }

    @Test
    fun `status prints the release and the commit of the image the container runs, and unknown for what it cannot read`() {
        fun line(extra: Map<String, String> = emptyMap()): String {
            val result = app("status", extra = extra)
            assertEquals(0, result.code, result.err)
            return result.out.lines().single { it.startsWith("app: image ") }
        }
        assertEquals("app: image 0123456789ab", line())
        assertEquals("app: image $version 0123456789ab", line(mapOf("STUB_IMAGE_LABELS" to "${docker.head}|false|$version")))
        assertEquals("app: image 1.2.3-rc.1 0123456789ab (dirty)", line(mapOf("STUB_IMAGE_LABELS" to "${docker.head}|true|1.2.3-rc.1")))
        assertEquals("app: image $version unknown", line(mapOf("STUB_IMAGE_LABELS" to "unknown|unknown|$version")))
        // The Ubuntu base image's own version label (or any raw value that is no release) is not shown.
        assertEquals("app: image 0123456789ab", line(mapOf("STUB_IMAGE_LABELS" to "${docker.head}|false|24.04")))
        assertEquals("app: image 0123456789ab", line(mapOf("STUB_IMAGE_LABELS" to "${docker.head}|false|<b>")))
        assertEquals("app: image 0123456789ab", line(mapOf("STUB_IMAGE_LABELS" to "${docker.head}|false|")))
        assertEquals("app: image 0123456789ab (dirty)", line(mapOf("STUB_IMAGE_LABELS" to "${docker.head}|true")))
        assertEquals("app: image 0123456789ab (dirty unknown)", line(mapOf("STUB_IMAGE_LABELS" to "${docker.head}|unknown")))
        assertEquals("app: image unknown", line(mapOf("STUB_IMAGE_LABELS" to "unknown|unknown")))
        assertEquals("app: image unknown", line(mapOf("STUB_IMAGE_LABELS" to "")))
        assertEquals("app: image unknown", line(mapOf("STUB_IMAGE_LABELS" to "<b>|true")))
        assertEquals("app: image unknown", line(mapOf("STUB_IMAGE_LABELS_EXIT" to "1")))
        assertEquals("app: image unknown", line(mapOf("STUB_IMAGE_ID" to "")))
        assertEquals("app: image unknown", line(mapOf("STUB_IMAGE_ID_EXIT" to "1")))
        assertEquals("app: image unknown", line(mapOf("STUB_APP_CONTAINER" to "")))
        val inspect = docker.calls().first { it.args.take(2) == listOf("inspect", "--format") }
        assertEquals(listOf("inspect", "--format", "{{.Image}}", "appc1"), inspect.args)
        val image = docker.calls().first { it.args.take(2) == listOf("image", "inspect") }
        assertEquals("sha256:appimage", image.args.last())
    }

    @Test
    fun `status says what it can when docker fails, and fails with docker's code`() {
        val result = app("status", extra = mapOf("STUB_EXIT" to "17"))
        assertEquals(17, result.code)
        assertTrue(result.out.contains("stub docker output"), result.out)
    }

    @Test
    fun `down stops the container and removes nothing else, the keystore volume included`() {
        assertEquals(0, app("up").code)
        val result = app("down")
        assertEquals(0, result.code, result.err)
        val said = "app: down (project anubis-app); the store and the keystore volume anubis-app_tls are kept"
        assertTrue(result.out.contains(said), result.out)
        assertTrue(calls().last().contains(" down | "), calls().last())
        val removing = Regex("""(^|\s)(-v|--volumes|rm|prune)(\s|$)""")
        assertFalse(docker.calls().filter { it.args.first() == "compose" }.any { removing.containsMatchIn(it.args.joinToString(" ")) })
        assertTrue(docker.calls().none { it.args.first() == "volume" && it.args[1] in setOf("rm", "prune") })
        assertTrue(docker.has(Thing.VOLUME) && docker.has(Thing.KEYSTORE))
    }

    @Test
    fun `a missing docker is refused with a message`() {
        listOf("up", "cert", "certificate", "status", "down").forEach { subcommand ->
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
            val result = app("status", extra = mapOf("ANUBIS_APP_PORT" to bad))
            assertEquals(1, result.code, bad)
            assertEquals(message, result.err)
        }
        assertTrue(calls().isEmpty())
    }

    @Test
    fun `a wrong command line is a usage error`() {
        val usage = "usage: scripts/app.sh cert | certificate | up | status | down\n"
        listOf(
            arrayOf(),
            arrayOf("bogus"),
            arrayOf("up", "now"),
            arrayOf("down", "-v"),
            arrayOf("cert", "x"),
            arrayOf("certificate", "x"),
            arrayOf("evidence", "on"),
            arrayOf("-v"),
        ).forEach { args ->
            val result = app(*args)
            assertEquals(2, result.code, args.toList().toString())
            assertEquals(usage, result.err)
        }
        assertTrue(calls().isEmpty())
    }
}
