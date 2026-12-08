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
 * `scripts/app.sh` (M3-2b S11): the report app's container. Offline and never near a real engine: a stub `docker` (and a stub
 * `mkcert`), first on PATH, record their arguments and only the LENGTH of the password variable; stdin of `docker exec` goes to a
 * file the test reads. Every file the script touches, and HOME, point into a temporary directory.
 */
class AppScriptTest {
    private val repo = File(System.getProperty("repo.root"))
    private val tmp: Path = Files.createTempDirectory("anubis-app-script")
    private val reportPassword = tmp.resolve("config/report.password")
    private val appPassword = tmp.resolve("config/app.password")
    private val tlsDir = tmp.resolve("config/tls")
    private val keystore = tlsDir.resolve("anubis.localhost.p12")
    private val urlFile = tmp.resolve("config/report.url")
    private val dockerCalls = tmp.resolve("docker.calls")
    private val dockerStdin = tmp.resolve("docker.stdin")
    private val mkcertCalls = tmp.resolve("mkcert.calls")

    @AfterTest
    fun `remove the temporary directory`() {
        tmp.toFile().deleteRecursively()
    }

    private data class Result(val code: Int, val out: String, val err: String)

    private fun files(): Map<String, String> = mapOf(
        "ANUBIS_APP_REPORT_PASSWORD_FILE" to reportPassword.toString(),
        "ANUBIS_APP_PASSWORD_FILE" to appPassword.toString(),
        "ANUBIS_APP_TLS_DIR" to tlsDir.toString(),
        "ANUBIS_APP_REPORT_URL_FILE" to urlFile.toString(),
    )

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
                echo "${'$'}* | user ${'$'}{ANUBIS_APP_USER} | port ${'$'}{ANUBIS_APP_PORT} | store ${'$'}{ANUBIS_STORE_PROJECT} | mounts ${'$'}{ANUBIS_APP_HOST_REPORT_PASSWORD}:${'$'}{ANUBIS_APP_HOST_PASSWORD}:${'$'}{ANUBIS_APP_HOST_TLS_DIR} | email ${'$'}{ANUBIS_APP_EMAIL} | report password length ${'$'}{#ANUBIS_REPORT_PASSWORD}" >> "$dockerCalls"
                case "${'$'}1" in
                  ps)
                    [ -z "${'$'}{STUB_STORE-abc123}" ] || echo "${'$'}{STUB_STORE-abc123}"
                    exit 0
                    ;;
                  exec)
                    while IFS= read -r line || [ -n "${'$'}line" ]; do printf '%s\n' "${'$'}line"; done > "$dockerStdin"
                    [ -z "${'$'}{STUB_EXEC_ECHO_PASSWORD:-}" ] || echo "psql: syntax error near ${'$'}{ANUBIS_REPORT_PASSWORD}" >&2
                    exit "${'$'}{STUB_EXEC_EXIT:-0}"
                    ;;
                esac
                echo "stub docker output"
                exit "${'$'}{STUB_EXIT:-0}"
                """.trimIndent() + "\n",
            )
            docker.toFile().setExecutable(true)
            val mkcert = dir.resolve("mkcert")
            mkcert.writeText(
                """
                #!/bin/bash
                echo "${'$'}* | umask $(umask)" >> "$mkcertCalls"
                file=""
                while [ "${'$'}#" -gt 0 ]; do
                  [ "${'$'}1" != "-p12-file" ] || file="${'$'}2"
                  shift
                done
                [ -z "${'$'}file" ] || echo "stub p12" > "${'$'}file"
                echo "stub mkcert output"
                exit "${'$'}{STUB_MKCERT_EXIT:-0}"
                """.trimIndent() + "\n",
            )
            mkcert.toFile().setExecutable(true)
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

    private fun mode(path: Path) = PosixFilePermissions.toString(Files.getPosixFilePermissions(path))

    /** A password file the way `up` makes one (0600), holding [text] as given. */
    private fun secret(file: Path, text: String, permissions: String = "rw-------") {
        Files.createDirectories(file.parent)
        Files.deleteIfExists(file)
        file.writeText(text)
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString(permissions))
    }

    private val quietLog =
        "SET log_min_error_statement = panic;\n" +
            "SET log_statement = 'none';\n" +
            "SET log_min_duration_statement = -1;\n" +
            "SET log_min_duration_sample = -1;\n" +
            "SET log_transaction_sample_rate = 0;\n"

    private fun assertNothingSecret(vararg shown: String) {
        listOf(reportPassword, appPassword).filter { it.exists() }.map { it.readText().trim() }.forEach { secret ->
            assertTrue(secret.length >= 24)
            (shown.toList() + dockerCalls.takeIf { it.exists() }?.readText().orEmpty()).forEach {
                assertFalse(it.contains(secret), "a password is never printed or passed on a command line")
            }
        }
    }

    private fun upCompose(recreate: Boolean): Regex {
        val flag = if (recreate) " --force-recreate" else ""
        return Regex(
            """compose -p anubis-app -f \S*/ops/app/compose\.yaml up -d --build --wait$flag \| user \d+:\d+ \| port 8091 \| """ +
                """store anubis \| """ +
                """mounts ${Regex.escape("$reportPassword:$appPassword:$tlsDir")} \| email anubis@anubis\.localhost \| """ +
                """report password length 0""",
        )
    }

    @Test
    fun `up makes both password files, gives the role its password over stdin, starts the app and keeps the files on a second up`() {
        makeKeystore()
        val first = app("up")
        assertEquals(0, first.code, first.err)
        assertEquals("", first.err)
        listOf(reportPassword, appPassword).forEach {
            assertTrue(Regex("[0-9a-f]{48}").matches(it.readText().trim()), "48 lowercase hex characters: $it")
            assertEquals("rw-------", mode(it))
            assertTrue(first.out.contains("app: made $it"), first.out)
        }
        val kept = reportPassword.parent.toFile().list()!!.filter { it.endsWith("password") }.sorted()
        assertEquals(listOf("app.password", "report.password"), kept, "no temporary file is left")
        val c = calls()
        assertEquals(3, c.size, c.toString())
        assertTrue(
            Regex(
                """ps -q --filter label=com\.docker\.compose\.project=anubis """ +
                    """--filter label=com\.docker\.compose\.service=postgres --filter status=running .*""",
            ).matches(c[0]),
            c[0],
        )
        assertTrue(
            Regex(
                """exec -i -e ANUBIS_REPORT_PASSWORD abc123 psql -X -q -v ON_ERROR_STOP=1 -1 -U anubis -d anubis -f - """ +
                    """\|.*report password length 48""",
            ).matches(c[1]),
            c[1],
        )
        assertTrue(upCompose(recreate = true).matches(c[2]), "a file was just made: a new container, $c[2]")
        // The SQL: quiet errors first, the role file, the password read from the environment, never its value.
        val sql = dockerStdin.readText()
        val role = repo.resolve("ops/postgres/report-role.sql").readText()
        assertTrue(sql.startsWith(quietLog + role), sql.take(300))
        assertTrue(sql.endsWith("\\getenv pw ANUBIS_REPORT_PASSWORD\nALTER ROLE anubis_report LOGIN PASSWORD :'pw';\n"), sql.takeLast(120))
        assertFalse(sql.contains(reportPassword.readText().trim()))
        assertTrue(first.out.contains("app: up on https://anubis.localhost:8091 (project anubis-app)"), first.out)
        assertTrue(first.out.contains("app: sign in as anubis@anubis.localhost; the password is in $appPassword"), first.out)
        assertTrue(first.out.contains("$reportPassword"), first.out)
        assertNothingSecret(first.out, first.err, sql)

        val passwords = listOf(reportPassword, appPassword).map { it.readText() }
        val second = app("up")
        assertEquals(0, second.code, second.err)
        assertFalse(second.out.contains("app: made"), second.out)
        assertEquals(passwords, listOf(reportPassword, appPassword).map { it.readText() })
        assertEquals(6, calls().size)
        assertTrue(upCompose(recreate = false).matches(calls().last()), "nothing was made: the container is left running")
        assertTrue(second.out.contains("a file you replaced while it ran needs scripts/app.sh down, then up"), second.out)
        assertFalse(first.out.contains("a file you replaced"), "no hint when a fresh container was just made")
        assertNothingSecret(second.out, second.err)
    }

    @Test
    fun `up with HOME alone keeps its files under the config directory`() {
        Files.createDirectories(tmp.resolve(".config/anubis/tls"))
        tmp.resolve(".config/anubis/tls/anubis.localhost.p12").writeText("stub p12")
        val result = app("up", extra = emptyMap())
        assertEquals(0, result.code, result.err)
        assertTrue(tmp.resolve(".config/anubis/report.password").exists())
        assertTrue(tmp.resolve(".config/anubis/app.password").exists())
    }

    @Test
    fun `the project, the port, the store project and the email can be overridden`() {
        makeKeystore()
        val result = app(
            "up",
            extra = files() + mapOf(
                "ANUBIS_APP_PROJECT" to "anubis-app-wt",
                "ANUBIS_APP_PORT" to "28092",
                "ANUBIS_STORE_PROJECT" to "anubis-wt",
                "ANUBIS_APP_EMAIL" to "me@example.test",
            ),
        )
        assertEquals(0, result.code, result.err)
        assertTrue(result.out.contains("app: up on https://anubis.localhost:28092 (project anubis-app-wt)"), result.out)
        assertTrue(result.out.contains("app: sign in as me@example.test;"), result.out)
        val c = calls()
        assertTrue(c[0].contains("label=com.docker.compose.project=anubis-wt "), c[0])
        assertTrue(c[2].startsWith("compose -p anubis-app-wt -f "), c[2])
        assertTrue(c[2].contains("| port 28092 | store anubis-wt |"), c[2])
        assertTrue(c[2].contains("| email me@example.test |"), c[2])
    }

    @Test
    fun `up refuses when the store is not running, before it makes or runs anything`() {
        makeKeystore()
        val result = app("up", extra = files() + mapOf("STUB_STORE" to ""))
        assertEquals(1, result.code)
        assertEquals("app: the store is not running (project anubis): scripts/store.sh up\n", result.err)
        assertFalse(reportPassword.exists())
        assertFalse(appPassword.exists())
        assertEquals(1, calls().size, "only the ps")
    }

    @Test
    fun `up refuses without the keystore and names the command that makes it`() {
        val result = app("up")
        assertEquals(1, result.code)
        assertEquals("app: no keystore at $keystore: run scripts/app.sh cert\n", result.err)
        assertFalse(reportPassword.exists())
        assertFalse(appPassword.exists())
        assertEquals(1, calls().size)
    }

    @Test
    fun `up refuses an app password that is too short, empty or not a file, without showing it`() {
        makeKeystore()
        secret(appPassword, "short-and-secret\n")
        val short = app("up")
        assertEquals(1, short.code)
        assertEquals("app: $appPassword holds fewer than 24 characters: remove it and run up again\n", short.err)
        assertFalse(short.out.contains("short-and-secret") || short.err.contains("short-and-secret"))

        secret(appPassword, "")
        val empty = app("up")
        assertEquals("app: $appPassword is empty: remove it and run up again\n", empty.err)

        Files.delete(appPassword)
        Files.createDirectories(appPassword)
        val directory = app("up")
        assertEquals("app: $appPassword is not a regular file\n", directory.err)
        assertTrue(calls().none { it.startsWith("exec") || it.startsWith("compose") })
    }

    @Test
    fun `up refuses an empty report password file`() {
        makeKeystore()
        secret(reportPassword, "")
        val result = app("up")
        assertEquals(1, result.code)
        assertEquals("app: $reportPassword is empty: remove it and run up again\n", result.err)

        secret(reportPassword, "\r\n\n\r\n")
        assertEquals("app: $reportPassword is empty: remove it and run up again\n", app("up").err)
    }

    @Test
    fun `up refuses a report password under 24 characters, like the app's, without showing it`() {
        makeKeystore()
        secret(reportPassword, "short-report-secret\n")
        val result = app("up")
        assertEquals(1, result.code)
        assertEquals("app: $reportPassword holds fewer than 24 characters: remove it and run up again\n", result.err)
        assertFalse(result.out.contains("short-report-secret") || result.err.contains("short-report-secret"))
        assertTrue(calls().none { it.startsWith("exec") || it.startsWith("compose") })

        secret(reportPassword, "x".repeat(23) + "\r\n\n")
        assertEquals(1, app("up").code, "23 characters and a trailing run is still 23")
        secret(reportPassword, "x".repeat(24) + "\n")
        assertEquals(0, app("up").code, "24 is enough")
    }

    @Test
    fun `up refuses a password file its group or others can reach, whatever the bit, and takes an owner-only one`() {
        makeKeystore()
        secret(appPassword, "a".repeat(48) + "\n")
        val reachable = listOf("rw-r-----", "rw----r--", "rw-rw----", "rw-r--r--", "rwxrwxrwx", "rw--w----", "rw-----w-", "rw------x")
        for (permissions in reachable) {
            secret(reportPassword, "r".repeat(48) + "\n", permissions)
            val result = app("up")
            assertEquals(1, result.code, permissions)
            assertEquals("app: $reportPassword can be reached by its group or others: chmod 600 it\n", result.err, permissions)
            assertFalse(result.out.contains("r".repeat(48)) || result.err.contains("r".repeat(48)))
        }
        secret(reportPassword, "r".repeat(48) + "\n", "rw-------")
        secret(appPassword, "a".repeat(48) + "\n", "r--------")
        assertEquals(0, app("up").code, "owner-only is fine, read-only included")

        secret(appPassword, "a".repeat(48) + "\n", "rw-r-----")
        val app = app("up")
        assertEquals("app: $appPassword can be reached by its group or others: chmod 600 it\n", app.err)
        assertTrue(calls().count { it.startsWith("exec") } == 1, "the role was set up once, by the good run only")
    }

    @Test
    fun `the role gets the password the app reads, however many newlines and carriage returns end the file`() {
        makeKeystore()
        val password = "p".repeat(30)
        for (tail in listOf("", "\n", "\r\n", "\n\n\n", "\r\n\r\n", "\n\r", "\r\r\n\n")) {
            secret(reportPassword, password + tail)
            secret(appPassword, "a".repeat(30) + tail)
            val result = app("up")
            assertEquals(0, result.code, "tail ${tail.length}: ${result.err}")
            assertTrue(calls().last { it.startsWith("exec") }.endsWith("report password length 30"), "tail ${tail.length}")
        }
        // An interior newline is part of the password, as it is for the app.
        secret(reportPassword, "p".repeat(20) + "\n" + "p".repeat(20) + "\n")
        assertEquals(0, app("up").code)
        assertTrue(calls().last { it.startsWith("exec") }.endsWith("report password length 41"))
    }

    @Test
    fun `up quiets the server's log for the session before the role file, and cannot run without the role file`() {
        makeKeystore()
        assertEquals(0, app("up").code)
        val sql = dockerStdin.readText()
        assertEquals(
            listOf(
                "SET log_min_error_statement = panic;",
                "SET log_statement = 'none';",
                "SET log_min_duration_statement = -1;",
                "SET log_min_duration_sample = -1;",
                "SET log_transaction_sample_rate = 0;",
            ),
            sql.lines().take(5),
        )
        assertTrue(sql.indexOf("ALTER ROLE anubis_report LOGIN PASSWORD") > sql.indexOf("log_transaction_sample_rate"))

        // A checkout without the role file: refused up front, before the exec, naming the file.
        val root = tmp.resolve("checkout")
        Files.createDirectories(root.resolve("scripts"))
        Files.copy(repo.resolve("scripts/app.sh").toPath(), root.resolve("scripts/app.sh"))
        val before = calls().size
        val result = app("up", script = root.resolve("scripts/app.sh").toString())
        assertEquals(1, result.code)
        assertEquals("app: cannot read ${root.resolve("ops/postgres/report-role.sql")}\n", result.err)
        assertEquals(before + 1, calls().size, "only the ps ran: no exec, no compose")
    }

    @Test
    fun `up recreates the container when it makes a password file, and says how a replaced one reaches it otherwise`() {
        makeKeystore()
        assertEquals(0, app("up").code)
        assertTrue(calls().last().contains(" up -d --build --wait --force-recreate | "), calls().last())

        assertEquals(0, app("up").code)
        assertTrue(calls().last().contains(" up -d --build --wait | "), calls().last())

        Files.delete(reportPassword)
        val renewed = app("up")
        assertEquals(0, renewed.code, renewed.err)
        assertTrue(renewed.out.contains("app: made $reportPassword"), renewed.out)
        assertTrue(calls().last().contains(" up -d --build --wait --force-recreate | "), calls().last())
        assertFalse(renewed.out.contains("replaced while it ran"), renewed.out)
    }

    @Test
    fun `the script refuses to run as root, before it reads or makes anything`() {
        makeKeystore()
        val dir = Files.createDirectories(tmp.resolve("root-bin"))
        dir.resolve("id").writeText("#!/bin/bash\necho 0\n")
        dir.resolve("id").toFile().setExecutable(true)
        for (args in listOf(arrayOf("up"), arrayOf("status"), arrayOf("down"), arrayOf("cert"), arrayOf("evidence", "on"))) {
            val result = app(*args, path = "$dir:${stubs()}:${System.getenv("PATH")}")
            assertEquals(1, result.code, args.toList().toString())
            assertEquals("app: refusing to run as root: the files would be root's and so would the container's user\n", result.err)
        }
        assertTrue(calls().isEmpty())
        assertFalse(reportPassword.exists() || urlFile.exists())
    }

    @Test
    fun `a role that cannot be set up stops up, and what psql said never carries the password`() {
        makeKeystore()
        val result = app("up", extra = files() + mapOf("STUB_EXEC_EXIT" to "3", "STUB_EXEC_ECHO_PASSWORD" to "1"))
        assertEquals(1, result.code)
        assertTrue(result.err.contains("app: could not set up the store's report role:"), result.err)
        assertTrue(result.err.contains("psql: syntax error near ***"), result.err)
        assertNothingSecret(result.out, result.err)
        assertTrue(calls().none { it.startsWith("compose") }, "the app is not started")
        assertFalse(result.out.contains("app: up on"), result.out)
    }

    @Test
    fun `a failing docker compose fails up with its exit code`() {
        makeKeystore()
        val result = app("up", extra = files() + mapOf("STUB_EXIT" to "17"))
        assertEquals(17, result.code)
        assertFalse(result.out.contains("app: up on"), result.out)
    }

    @Test
    fun `a missing openssl is refused before anything is made`() {
        makeKeystore()
        val result = app("up", path = bare())
        assertEquals(1, result.code)
        assertEquals("app: openssl is needed to make $reportPassword\n", result.err)
        assertFalse(reportPassword.exists())
    }

    @Test
    fun `a password file that cannot be made stops up before the role or compose run`() {
        makeKeystore()
        Files.createDirectories(reportPassword.parent)
        reportPassword.parent.toFile().setWritable(false)
        try {
            val result = app("up")
            assertEquals(1, result.code)
            assertTrue(result.err.contains("could not make $reportPassword"), result.err)
            assertTrue(calls().none { it.startsWith("exec") || it.startsWith("compose") })
        } finally {
            reportPassword.parent.toFile().setWritable(true)
        }
    }

    @Test
    fun `cert makes the keystore with mkcert under umask 077 in a 0700 directory`() {
        val result = app("cert")
        assertEquals(0, result.code, result.err)
        assertTrue(keystore.exists())
        assertEquals("rw-------", mode(keystore))
        assertEquals("rwx------", mode(tlsDir))
        assertEquals("rwx------", mode(tlsDir.parent), "the config directory the script made is private too")
        assertEquals("-pkcs12 -p12-file $keystore anubis.localhost | umask 0077", mkcertCalls.readText().trim())
        assertTrue(result.out.contains("app: made the keystore $keystore"), result.out)
        assertTrue(result.out.contains("mkcert -install"), "names the user's one-time command: ${result.out}")
        assertTrue(calls().isEmpty(), "cert never needs docker")
    }

    @Test
    fun `cert without mkcert names the two commands the user runs and installs nothing`() {
        val result = app("cert", path = bare(withDocker = false))
        assertEquals(1, result.code)
        assertTrue(result.err.contains("brew install mkcert\n"), result.err)
        assertTrue(result.err.contains("mkcert -install\n"), result.err)
        assertFalse(tlsDir.exists())
        assertFalse(mkcertCalls.exists())
    }

    @Test
    fun `a failing mkcert fails cert`() {
        val result = app("cert", extra = files() + mapOf("STUB_MKCERT_EXIT" to "4"))
        assertEquals(1, result.code)
        assertEquals("app: mkcert could not make $keystore\n", result.err)
    }

    @Test
    fun `status shows the container and which files exist, and makes nothing`() {
        val before = app("status")
        assertEquals(0, before.code, before.err)
        assertTrue(before.out.startsWith("stub docker output\n"), before.out)
        assertTrue(before.out.contains("file: $reportPassword (missing)"), before.out)
        assertTrue(before.out.contains("file: $appPassword (missing)"), before.out)
        assertTrue(before.out.contains("file: $keystore (missing)"), before.out)
        assertTrue(before.out.contains("evidence links: off (no $urlFile)"), before.out)
        assertFalse(reportPassword.exists() || appPassword.exists() || tlsDir.exists())
        assertTrue(calls().single().startsWith("compose -p anubis-app -f "), calls().single())
        assertTrue(calls().single().contains(" ps | "), calls().single())

        makeKeystore()
        assertEquals(0, app("up").code)
        val after = app("status")
        assertTrue(after.out.contains("file: $reportPassword (present)"), after.out)
        assertTrue(after.out.contains("file: $appPassword (present)"), after.out)
        assertTrue(after.out.contains("file: $keystore (present)"), after.out)
        assertNothingSecret(after.out, after.err)
    }

    @Test
    fun `status says what it can when docker fails, and fails with docker's code`() {
        val result = app("status", extra = files() + mapOf("STUB_EXIT" to "17"))
        assertEquals(17, result.code)
        assertTrue(result.out.contains("evidence links: off"), result.out)
    }

    @Test
    fun `down stops the container and removes nothing else`() {
        makeKeystore()
        assertEquals(0, app("up").code)
        val result = app("down")
        assertEquals(0, result.code, result.err)
        assertTrue(result.out.contains("app: down (project anubis-app); the store and the files are kept"), result.out)
        assertTrue(calls().last().contains(" down | "), calls().last())
        assertFalse(calls().filter { it.startsWith("compose") }.any { Regex("""(^|\s)(-v|--volumes)(\s|$)""").containsMatchIn(it) })
        assertTrue(reportPassword.exists() && appPassword.exists() && keystore.exists())
    }

    @Test
    fun `evidence on writes the base URL, status shows it, off removes it`() {
        val on = app("evidence", "on")
        assertEquals(0, on.code, on.err)
        assertEquals("https://anubis.localhost:8091\n", urlFile.readText())
        assertEquals("rw-------", mode(urlFile))
        assertEquals("rwx------", mode(urlFile.parent))
        assertTrue(on.out.contains("evidence links: on (https://anubis.localhost:8091)"), on.out)
        assertEquals(listOf("report.url"), urlFile.parent.toFile().list()!!.toList(), "no temporary file is left")

        val status = app("evidence", "status")
        assertEquals("evidence links: on (https://anubis.localhost:8091; $urlFile)\n", status.out)

        val off = app("evidence", "off")
        assertEquals(0, off.code, off.err)
        assertFalse(urlFile.exists())
        assertEquals("evidence links: off\n", off.out)
        assertEquals("evidence links: off (no $urlFile)\n", app("evidence", "status").out)
        assertEquals(0, app("evidence", "off").code, "off twice is fine")
        assertTrue(calls().isEmpty(), "evidence never needs docker")
    }

    @Test
    fun `up makes the directory of a password file it makes for its owner alone, whatever the umask`() {
        makeKeystore()
        val nested = tmp.resolve("secrets/deeper/report.password")
        val result = app("up", extra = files() + ("ANUBIS_APP_REPORT_PASSWORD_FILE" to nested.toString()))
        assertEquals(0, result.code, result.err)
        assertEquals("rw-------", mode(nested))
        assertEquals("rwx------", mode(nested.parent))
        assertEquals("rwx------", mode(nested.parent.parent), "the parents the mkdir -p made too")
    }

    @Test
    fun `a directory that exists is never touched, whatever its mode`() {
        Files.createDirectories(urlFile.parent)
        Files.setPosixFilePermissions(urlFile.parent, PosixFilePermissions.fromString("rwxr-xr-x"))
        assertEquals(0, app("evidence", "on").code)
        assertEquals("rwxr-xr-x", mode(urlFile.parent))
        assertEquals("rw-------", mode(urlFile))
    }

    @Test
    fun `evidence on follows the port override and replaces an older value`() {
        Files.createDirectories(urlFile.parent)
        urlFile.writeText("https://anubis.localhost:1\n")
        val result = app("evidence", "on", extra = files() + mapOf("ANUBIS_APP_PORT" to "28092"))
        assertEquals(0, result.code, result.err)
        assertEquals("https://anubis.localhost:28092\n", urlFile.readText())
    }

    @Test
    fun `evidence refuses a url path that is not a regular file`() {
        Files.createDirectories(urlFile)
        listOf("on", "off").forEach {
            val result = app("evidence", it)
            assertEquals(1, result.code, it)
            assertEquals("app: $urlFile is not a regular file\n", result.err)
        }
    }

    @Test
    fun `a missing docker is refused with a message`() {
        makeKeystore()
        listOf("up", "status", "down").forEach { subcommand ->
            val result = app(subcommand, path = bare(withDocker = false))
            assertEquals(1, result.code, subcommand)
            assertEquals("app: docker is not on the PATH\n", result.err)
        }
        assertFalse(reportPassword.exists())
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
    fun `a relative file override is refused`() {
        listOf("ANUBIS_APP_REPORT_PASSWORD_FILE", "ANUBIS_APP_PASSWORD_FILE", "ANUBIS_APP_TLS_DIR", "ANUBIS_APP_REPORT_URL_FILE").forEach {
            val result = app("status", extra = files() + mapOf(it to "relative/path"))
            assertEquals(1, result.code, it)
            assertEquals("app: $it must be an absolute path\n", result.err)
        }
        assertTrue(calls().isEmpty())
    }

    @Test
    fun `a wrong command line is a usage error`() {
        val usage = "usage: scripts/app.sh cert | up | status | down | evidence on|off|status\n"
        listOf(
            arrayOf(),
            arrayOf("bogus"),
            arrayOf("up", "now"),
            arrayOf("down", "-v"),
            arrayOf("cert", "x"),
            arrayOf("evidence"),
            arrayOf("evidence", "maybe"),
            arrayOf("evidence", "on", "now"),
            arrayOf("-v"),
        ).forEach { args ->
            val result = app(*args)
            assertEquals(2, result.code, args.toList().toString())
            assertEquals(usage, result.err)
        }
        assertTrue(calls().isEmpty())
        assertFalse(reportPassword.exists() || urlFile.exists() || tlsDir.exists())
    }
}
