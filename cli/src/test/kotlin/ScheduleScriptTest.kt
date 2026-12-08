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
 * `scripts/schedule.sh` (M1-2b): the hourly runner's container. Offline and never near a real engine: a stub `docker`, first on PATH,
 * records every call (its arguments, and the variables the script gives compose: names and values, no secret among them) and answers
 * like a small engine. HOME is a temporary directory holding the two 0600 files the script mounts; the script must make nothing in
 * it, and no output of it may contain what the files hold.
 */
class ScheduleScriptTest {
    private val repo = File(System.getProperty("repo.root"))
    private val tmp: Path = Files.createTempDirectory("anubis-schedule-script").toRealPath()
    private val home = Files.createDirectories(tmp.resolve("home"))
    private val config = Files.createDirectories(home.resolve(".config/anubis"))
    private val key = config.resolve("toadie-report.key")
    private val token = config.resolve("github.token")
    private val stubBin = Files.createDirectories(tmp.resolve("stub-bin"))
    private val callsFile = tmp.resolve("docker.calls")
    private val outputs = mutableListOf<String>()

    private val keyContent = "THE-KEY-CONTENT-NEVER-SHOWN"
    private val tokenContent = "THE-TOKEN-CONTENT-NEVER-SHOWN"

    private val variables = listOf(
        "ANUBIS_SCHEDULE_USER", "ANUBIS_SCHEDULE_TOADIE_URL", "ANUBIS_SCHEDULE_TOADIE_NETWORK", "ANUBIS_SCHEDULE_EVIDENCE_URL",
        "ANUBIS_SCHEDULE_FIRST_DELAY", "ANUBIS_SCHEDULE_INTERVAL", "ANUBIS_SCHEDULE_HOST_TOADIE_KEY", "ANUBIS_SCHEDULE_HOST_GITHUB_TOKEN",
        "ANUBIS_STORE_PROJECT",
    )

    init {
        write(key, keyContent)
        write(token, tokenContent)
        val docker = stubBin.resolve("docker")
        docker.writeText(dockerStub())
        docker.toFile().setExecutable(true)
    }

    @AfterTest
    fun `no output showed a file's content, and the temporary directory is removed`() {
        outputs.forEach {
            assertFalse(keyContent in it || tokenContent in it, "an output showed a credential")
        }
        tmp.toFile().deleteRecursively()
    }

    private fun write(file: Path, content: String, mode: String = "rw-------") {
        file.writeText(content)
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString(mode))
    }

    private data class Result(val code: Int, val out: String, val err: String)

    /** One docker call: the arguments, and the variables the script gave it as `NAME=value` (`<unset>` for a name it did not set). */
    private data class Call(val args: List<String>, val env: Map<String, String>) {
        val first get() = args.first()
        val isCompose get() = first == "compose"
        fun composeVerb(): String = args.drop(args.indexOf("-f") + 2).first()
        fun line() = args.joinToString(" ")
    }

    private fun dockerStub(): String {
        val names = variables.joinToString(" ")
        return """
            #!/bin/bash
            printf '%s\037' "${'$'}@" >> "$callsFile"
            printf '\036' >> "$callsFile"
            for name in $names; do
              printf '%s=%s\037' "${'$'}name" "${'$'}{!name-<unset>}" >> "$callsFile"
            done
            printf '\n' >> "$callsFile"
            case "${'$'}1" in
              ps)
                case " ${'$'}* " in
                  *" --filter network="*) [ -z "${'$'}{STUB_TOADIE_IDS-toadiec1}" ] || echo "${'$'}{STUB_TOADIE_IDS-toadiec1}" ;;
                  *) [ -z "${'$'}{STUB_STORE-abc123}" ] || echo "${'$'}{STUB_STORE-abc123}" ;;
                esac
                ;;
              inspect)
                echo "${'$'}{STUB_TOADIE_NAMES-/toadie-app toadie-app app }"
                ;;
              network)
                exit "${'$'}{STUB_NETWORK_EXIT:-0}"
                ;;
              compose)
                for argument in "${'$'}@"; do
                  case "${'$'}argument" in
                    ps)
                      case " ${'$'}* " in
                        *" -q "*) [ "${'$'}{STUB_RUNNING-1}" != 1 ] || echo "runner123" ;;
                        *) echo "stub compose ps" ;;
                      esac
                      exit 0
                      ;;
                    printenv) echo "${'$'}{STUB_REPORT_URL-}"; exit 0 ;;
                    --version) echo "anubis 9.9.9"; exit 0 ;;
                    logs) echo "the runner's log line"; exit 0 ;;
                    /app/anubis-due)
                      while [ "${'$'}1" != /app/anubis-due ]; do shift; done
                      shift
                      echo "stub run: ${'$'}*"
                      exit "${'$'}{STUB_EXEC_EXIT:-0}"
                      ;;
                  esac
                done
                echo "stub compose output"
                ;;
            esac
            exit 0
        """.trimIndent() + "\n"
    }

    private fun calls(): List<Call> = if (callsFile.exists()) {
        callsFile.readText().lines().filter { it.isNotEmpty() }.map { line ->
            val args = line.substringBefore('\u001e').split('\u001f').dropLast(1)
            val env = line.substringAfter('\u001e').split('\u001f').filter { it.isNotEmpty() }.associate {
                it.substringBefore('=') to it.substringAfter('=')
            }
            Call(args, env)
        }
    } else {
        emptyList()
    }

    private fun id(flag: String): String {
        val process = ProcessBuilder("id", flag).start()
        return process.inputStream.readBytes().decodeToString().trim().also { process.waitFor() }
    }

    /** A PATH of the stub docker and, optionally, a stub `id`; the rest is the system's. */
    private fun schedule(
        vararg args: String,
        extra: Map<String, String> = emptyMap(),
        path: String = "$stubBin:${System.getenv("PATH")}",
    ): Result {
        val out = tmp.resolve("out.txt").toFile()
        val err = tmp.resolve("err.txt").toFile()
        val process = ProcessBuilder("bash", "scripts/schedule.sh", *args).directory(repo).redirectOutput(out).redirectError(err).apply {
            environment().apply {
                keys.filter { it.startsWith("ANUBIS_") || it.startsWith("STUB_") }.forEach { remove(it) }
                put("HOME", home.toString())
                put("PATH", path)
                putAll(extra)
            }
        }.start()
        assertTrue(process.waitFor(30, TimeUnit.SECONDS), "schedule.sh ${args.toList()} did not finish")
        return Result(process.exitValue(), out.readText(), err.readText()).also { outputs += it.out + it.err }
    }

    private fun assertRefused(result: Result, message: String) {
        assertEquals(1, result.code, result.out + result.err)
        assertEquals("schedule: $message\n", result.err)
        assertEquals("", result.out)
    }

    private fun composeCalls() = calls().filter { it.isCompose }

    @Test
    fun `a wrong command line is a usage error and calls nothing`() {
        listOf(
            emptyList(), listOf("start"), listOf("up", "--bogus"), listOf("up", "--evidence", "extra"),
            listOf("up", "--evidence", "--evidence"),
            listOf("status", "extra"), listOf("down", "--volumes"), listOf("render"), listOf("install"),
        ).forEach { args ->
            val result = schedule(*args.toTypedArray())
            assertEquals(2, result.code, "$args: ${result.err}")
            assertEquals("usage: scripts/schedule.sh up [--evidence] | status | run-now [ARGS...] | down\n", result.err)
        }
        assertEquals(emptyList(), calls())
    }

    @Test
    fun `up checks the store and the network, then builds and recreates the runner with its settings, evidence links off`() {
        val result = schedule("up")
        assertEquals(0, result.code, result.err)
        assertEquals("", result.err)
        val c = calls()
        assertEquals(listOf("ps", "network", "ps", "inspect", "compose"), c.map { it.first }, c.map { it.line() }.toString())
        assertEquals(
            listOf(
                "ps", "-q", "--filter", "label=com.docker.compose.project=anubis",
                "--filter", "label=com.docker.compose.service=postgres", "--filter", "status=running",
            ),
            c[0].args,
        )
        assertEquals(listOf("network", "inspect", "toadie_default"), c[1].args)
        assertEquals(listOf("ps", "-q", "--filter", "network=toadie_default", "--filter", "status=running"), c[2].args)
        assertEquals(
            listOf(
                "inspect", "--format",
                "{{.Name}} {{with index .NetworkSettings.Networks \"toadie_default\"}}{{range .Aliases}}{{.}} {{end}}{{end}}", "toadiec1",
            ),
            c[3].args,
        )
        assertEquals(listOf("compose", "-p", "anubis-schedule", "-f", "$repo/ops/schedule/compose.yaml"), c[4].args.take(5))
        assertEquals(listOf("up", "-d", "--build", "--wait", "--force-recreate"), c[4].args.drop(5))
        assertEquals(
            mapOf(
                "ANUBIS_SCHEDULE_USER" to "${id("-u")}:${id("-g")}",
                "ANUBIS_SCHEDULE_TOADIE_URL" to "http://toadie-app:8081",
                "ANUBIS_SCHEDULE_TOADIE_NETWORK" to "toadie_default",
                "ANUBIS_SCHEDULE_EVIDENCE_URL" to "",
                "ANUBIS_SCHEDULE_FIRST_DELAY" to "300",
                "ANUBIS_SCHEDULE_INTERVAL" to "3600",
                "ANUBIS_SCHEDULE_HOST_TOADIE_KEY" to "$key",
                "ANUBIS_SCHEDULE_HOST_GITHUB_TOKEN" to "$token",
                "ANUBIS_STORE_PROJECT" to "anubis",
            ),
            c[4].env,
            "the variable is set and empty, so compose reads the evidence links as off",
        )
        assertTrue(result.out.contains("schedule: up (project anubis-schedule): the first run in 300s, then every 3600s"), result.out)
        assertTrue(result.out.contains("schedule: evidence links: off"), result.out)
    }

    @Test
    fun `up --evidence sets the report URL, which follows the app's port and which an override replaces`() {
        val plain = schedule("up", "--evidence")
        assertEquals(0, plain.code, plain.err)
        assertEquals("https://anubis.localhost:8091", composeCalls().single().env.getValue("ANUBIS_SCHEDULE_EVIDENCE_URL"))
        assertTrue(plain.out.contains("schedule: evidence links: on (https://anubis.localhost:8091)"), plain.out)

        Files.delete(callsFile)
        schedule("up", "--evidence", extra = mapOf("ANUBIS_APP_PORT" to "28093"))
        assertEquals("https://anubis.localhost:28093", composeCalls().single().env.getValue("ANUBIS_SCHEDULE_EVIDENCE_URL"))

        Files.delete(callsFile)
        schedule(
            "up", "--evidence",
            extra = mapOf("ANUBIS_APP_PORT" to "28093", "ANUBIS_SCHEDULE_REPORT_URL" to "https://reports.example:9443"),
        )
        assertEquals("https://reports.example:9443", composeCalls().single().env.getValue("ANUBIS_SCHEDULE_EVIDENCE_URL"))

        // What the CLI accepts: a host in any case, a trailing slash, the whole value trimmed, a port at either end of the range.
        listOf(
            "HTTPS://Reports.Example/", " https://reports.example:9443\n", "https://a-1.example.com:1", "https://anubis.localhost:65535",
        ).forEach {
            Files.delete(callsFile)
            val accepted = schedule("up", "--evidence", extra = mapOf("ANUBIS_SCHEDULE_REPORT_URL" to it))
            assertEquals(0, accepted.code, "$it: ${accepted.err}")
            assertEquals(it.trim(), composeCalls().single().env.getValue("ANUBIS_SCHEDULE_EVIDENCE_URL"))
        }

        Files.delete(callsFile)
        schedule("up", extra = mapOf("ANUBIS_SCHEDULE_REPORT_URL" to "https://reports.example:9443"))
        assertEquals("", composeCalls().single().env.getValue("ANUBIS_SCHEDULE_EVIDENCE_URL"), "without the flag the URL is not used")
    }

    @Test
    fun `every setting reaches compose`() {
        val other = Files.createDirectories(tmp.resolve("other"))
        write(other.resolve("toadie.key"), keyContent)
        write(other.resolve("github.token"), tokenContent)
        val result = schedule(
            "up",
            extra = mapOf(
                "ANUBIS_SCHEDULE_PROJECT" to "anubis-check-schedule",
                "ANUBIS_SCHEDULE_TOADIE_NETWORK" to "anubis-check-toadie",
                "ANUBIS_SCHEDULE_TOADIE_URL" to "http://toadie-stub:8081",
                "ANUBIS_SCHEDULE_TOADIE_KEY_FILE" to "${other.resolve("toadie.key")}",
                "ANUBIS_SCHEDULE_GITHUB_TOKEN_FILE" to "${other.resolve("github.token")}",
                "ANUBIS_SCHEDULE_FIRST_DELAY" to "20",
                "ANUBIS_SCHEDULE_INTERVAL" to "180",
                "ANUBIS_STORE_PROJECT" to "anubis-check",
                "STUB_TOADIE_NAMES" to "/toadie-stub-1 toadie-stub ",
            ),
        )
        assertEquals(0, result.code, result.err)
        val compose = composeCalls().single()
        assertEquals(listOf("compose", "-p", "anubis-check-schedule"), compose.args.take(3))
        assertEquals(
            mapOf(
                "ANUBIS_SCHEDULE_TOADIE_URL" to "http://toadie-stub:8081",
                "ANUBIS_SCHEDULE_TOADIE_NETWORK" to "anubis-check-toadie",
                "ANUBIS_SCHEDULE_FIRST_DELAY" to "20",
                "ANUBIS_SCHEDULE_INTERVAL" to "180",
                "ANUBIS_SCHEDULE_HOST_TOADIE_KEY" to "${other.resolve("toadie.key")}",
                "ANUBIS_SCHEDULE_HOST_GITHUB_TOKEN" to "${other.resolve("github.token")}",
                "ANUBIS_STORE_PROJECT" to "anubis-check",
            ),
            compose.env.filterKeys { it !in setOf("ANUBIS_SCHEDULE_USER", "ANUBIS_SCHEDULE_EVIDENCE_URL") },
        )
        assertEquals("network inspect anubis-check-toadie", calls()[1].line())
        assertTrue(calls()[0].args.contains("label=com.docker.compose.project=anubis-check"))
    }

    private val reportUrlRefusal = "ANUBIS_SCHEDULE_REPORT_URL must be https://host.name[:port], a DNS name with a dot (no address), " +
        "without credentials, path, query or fragment"

    /** What `ReportUrl.parse` refuses (`ReportUrlTest`): the script refuses it too, before any docker call, and never shows it. */
    private val badReportUrls = listOf(
        "https://localhost:8091", "https://127.0.0.1:8091", "https://anubis.8091", "https://user:pw@anubis.localhost",
        "https://anubis.localhost/runs", "https://anubis.localhost?x=1", "https://anubis.localhost#x", "https://anubis.localhost:0",
        "https://anubis.localhost:65536", "https://anubis.localhost:123456", "https://anubis.localhost:", "https://anubis.localhost.",
        "https://.anubis.localhost", "https://anubis..localhost", "https://-anubis.localhost", "https://anubis-.localhost",
        "https://${"a".repeat(64)}.example", "https://${"a.".repeat(127)}com", "https://ex ample.com", "https://exämple.com",
        "https://anubis.localhost\tx",
    )

    @Test
    fun `the refusals that need no docker happen before any docker call`() {
        val bad = Files.createDirectories(tmp.resolve("bad"))
        write(bad.resolve("empty.key"), "")
        write(bad.resolve("group.key"), keyContent, "rw-r-----")
        Files.createDirectories(bad.resolve("a-directory"))
        data class Case(val extra: Map<String, String>, val message: String, val args: List<String> = listOf("up"))
        val cases = listOf(
            Case(mapOf("ANUBIS_SCHEDULE_FIRST_DELAY" to "soon"), "ANUBIS_SCHEDULE_FIRST_DELAY must be a whole number of seconds"),
            Case(mapOf("ANUBIS_SCHEDULE_FIRST_DELAY" to "12345678901"), "ANUBIS_SCHEDULE_FIRST_DELAY must be a whole number of seconds"),
            Case(mapOf("ANUBIS_SCHEDULE_INTERVAL" to "1h"), "ANUBIS_SCHEDULE_INTERVAL must be a whole number of seconds"),
            Case(mapOf("ANUBIS_SCHEDULE_INTERVAL" to "59"), "ANUBIS_SCHEDULE_INTERVAL must be at least 60 seconds"),
            Case(mapOf("ANUBIS_SCHEDULE_TOADIE_KEY_FILE" to "relative.key"), "ANUBIS_SCHEDULE_TOADIE_KEY_FILE must be an absolute path"),
            Case(mapOf("ANUBIS_SCHEDULE_GITHUB_TOKEN_FILE" to "t"), "ANUBIS_SCHEDULE_GITHUB_TOKEN_FILE must be an absolute path"),
            Case(
                mapOf("ANUBIS_SCHEDULE_PROJECT" to "Bad Name"),
                "ANUBIS_SCHEDULE_PROJECT must be a compose project name (lowercase letters, digits, - and _)",
            ),
            Case(
                mapOf("ANUBIS_SCHEDULE_PROJECT" to "anubis", "ANUBIS_STORE_PROJECT" to "anubis"),
                "the schedule's project (anubis) must not be the store's project",
            ),
            Case(
                mapOf("ANUBIS_SCHEDULE_PROJECT" to "anubis-schedule", "ANUBIS_STORE_PROJECT" to "anubis-schedule"),
                "the schedule's project (anubis-schedule) must not be the store's project",
                listOf("down"),
            ),
            Case(
                mapOf("ANUBIS_SCHEDULE_TOADIE_KEY_FILE" to "$config/missing.key"),
                "ANUBIS_SCHEDULE_TOADIE_KEY_FILE: $config/missing.key is not a regular file",
            ),
            Case(
                mapOf("ANUBIS_SCHEDULE_TOADIE_KEY_FILE" to "${bad.resolve("a-directory")}"),
                "ANUBIS_SCHEDULE_TOADIE_KEY_FILE: ${bad.resolve("a-directory")} is not a regular file",
            ),
            Case(
                mapOf("ANUBIS_SCHEDULE_GITHUB_TOKEN_FILE" to "${bad.resolve("empty.key")}"),
                "ANUBIS_SCHEDULE_GITHUB_TOKEN_FILE: ${bad.resolve("empty.key")} is empty",
            ),
            Case(
                mapOf("ANUBIS_SCHEDULE_TOADIE_KEY_FILE" to "${bad.resolve("group.key")}"),
                "ANUBIS_SCHEDULE_TOADIE_KEY_FILE: ${bad.resolve("group.key")} can be reached by its group or others: chmod 600 it",
            ),
            Case(
                mapOf("ANUBIS_SCHEDULE_REPORT_URL" to "http://anubis.localhost:8091"),
                "ANUBIS_SCHEDULE_REPORT_URL must start with https://",
                listOf("up", "--evidence"),
            ),
            Case(mapOf("ANUBIS_APP_PORT" to "http"), "ANUBIS_APP_PORT must be a port number", listOf("up", "--evidence")),
            Case(
                mapOf("ANUBIS_SCHEDULE_REPORT_URL" to "https://"),
                "ANUBIS_SCHEDULE_REPORT_URL must start with https://",
                listOf("up", "--evidence"),
            ),
            Case(
                mapOf("ANUBIS_SCHEDULE_TOADIE_NETWORK" to "bad network"),
                "ANUBIS_SCHEDULE_TOADIE_NETWORK must be a Docker network name (letters, digits, - _ and .)",
            ),
        ) + badReportUrls.map { Case(mapOf("ANUBIS_SCHEDULE_REPORT_URL" to it), reportUrlRefusal, listOf("up", "--evidence")) }
        cases.forEach { case ->
            Files.deleteIfExists(callsFile)
            val result = schedule(*case.args.toTypedArray(), extra = case.extra)
            assertRefused(result, case.message)
            assertEquals(emptyList(), calls(), case.message)
        }
    }

    @Test
    fun `a missing key or token stops up, and the file is named`() {
        Files.delete(token)
        assertRefused(schedule("up"), "ANUBIS_SCHEDULE_GITHUB_TOKEN_FILE: $token is not a regular file")
        assertEquals(emptyList(), calls())
    }

    @Test
    fun `up without docker, as root, with no store or with no network for Toadie is refused`() {
        val bare = Files.createDirectories(tmp.resolve("bare-bin"))
        listOf("id", "dirname", "basename", "ls").forEach { tool ->
            val real = listOf("/usr/bin", "/bin").map { Path.of("$it/$tool") }.first { it.exists() }
            Files.createSymbolicLink(bare.resolve(tool), real)
        }
        assertRefused(schedule("up", path = bare.toString()), "docker is not on the PATH")

        val asRoot = Files.createDirectories(tmp.resolve("root-bin"))
        val id = asRoot.resolve("id")
        id.writeText("#!/bin/bash\necho 0\n")
        id.toFile().setExecutable(true)
        assertRefused(
            schedule("up", path = "$asRoot:$stubBin:${System.getenv("PATH")}"),
            "do not run as root: the runner takes your own user, to read your two 0600 files",
        )
        assertEquals(emptyList(), calls())

        assertRefused(schedule("up", extra = mapOf("STUB_STORE" to "")), "the store is not running (project anubis): scripts/store.sh up")
        assertEquals(listOf("ps"), calls().map { it.first })

        Files.delete(callsFile)
        assertRefused(
            schedule("up", extra = mapOf("STUB_NETWORK_EXIT" to "1")),
            "Toadie's network toadie_default does not exist: is Toadie's stack up?",
        )
        assertEquals(listOf("ps", "network"), calls().map { it.first })
        assertEquals(emptyList(), composeCalls())
    }

    /** A throwaway: a project, a Toadie network, a store project and both files of its own (nothing real among them). */
    private fun throwaway(): Map<String, String> {
        val other = Files.createDirectories(tmp.resolve("other"))
        if (!other.resolve("toadie.key").exists()) {
            write(other.resolve("toadie.key"), keyContent)
            write(other.resolve("github.token"), tokenContent)
        }
        return mapOf(
            "ANUBIS_SCHEDULE_PROJECT" to "anubis-check-schedule",
            "ANUBIS_SCHEDULE_TOADIE_NETWORK" to "anubis-check-toadie",
            "ANUBIS_SCHEDULE_TOADIE_KEY_FILE" to "${other.resolve("toadie.key")}",
            "ANUBIS_SCHEDULE_GITHUB_TOKEN_FILE" to "${other.resolve("github.token")}",
            "ANUBIS_STORE_PROJECT" to "anubis-check",
        )
    }

    private val project = "project anubis-check-schedule"
    private val onlyDefault = "only anubis-schedule does"
    private val realFiles = "may not use the real Toadie report key or the real GitHub token"

    @Test
    fun `a project other than anubis-schedule may not use Toadie's network, the store's, the real store or the real files`() {
        val throwaway = throwaway()
        assertEquals(0, schedule("up", extra = throwaway).code)
        Files.delete(callsFile)

        assertRefused(
            schedule("up", extra = throwaway + ("ANUBIS_SCHEDULE_TOADIE_NETWORK" to "toadie_default")),
            "$project may not use Toadie's network toadie_default: $onlyDefault",
        )
        assertRefused(
            schedule("up", extra = throwaway + ("ANUBIS_SCHEDULE_TOADIE_NETWORK" to "anubis_default")),
            "$project may not use the real store's network anubis_default as Toadie's: $onlyDefault",
        )
        assertRefused(
            schedule("up", extra = throwaway + ("ANUBIS_STORE_PROJECT" to "toadie")),
            "$project may not take Toadie's network toadie_default as its store's (store project toadie): $onlyDefault",
        )
        assertRefused(
            schedule("up", extra = throwaway - "ANUBIS_STORE_PROJECT"),
            "$project may not use the real store (project anubis): $onlyDefault",
        )
        assertEquals(emptyList(), calls(), "the fuse trips before any docker call")
    }

    @Test
    fun `a project other than anubis-schedule may use neither the real key nor the real token in either slot, by path, link or inode`() {
        val throwaway = throwaway()
        val other = tmp.resolve("other")
        val linkedConfig = Files.createSymbolicLink(other.resolve("linked"), config)
        val hardKey = Files.createLink(other.resolve("hard.key"), key)
        val hardToken = Files.createLink(other.resolve("hard.token"), token)
        val symlinkToKey = Files.createSymbolicLink(other.resolve("symlink.key"), key)
        val keyFile = "ANUBIS_SCHEDULE_TOADIE_KEY_FILE"
        val tokenFile = "ANUBIS_SCHEDULE_GITHUB_TOKEN_FILE"
        listOf(
            keyFile to "$key", keyFile to "$token", tokenFile to "$token", tokenFile to "$key",
            keyFile to "$linkedConfig/toadie-report.key", tokenFile to "$linkedConfig/github.token",
            keyFile to "$hardKey", tokenFile to "$hardKey", keyFile to "$hardToken", tokenFile to "$hardToken",
            keyFile to "$symlinkToKey",
        ).forEach { (slot, file) ->
            val which = if (slot == keyFile) "key" else "token"
            assertRefused(schedule("up", extra = throwaway + (slot to file)), "$project $realFiles ($which file): $onlyDefault")
        }
        assertEquals(emptyList(), calls(), "the fuse trips before any docker call")
        // The throwaway's own files, made apart, are no problem.
        assertEquals(0, schedule("up", extra = throwaway).code)
    }

    @Test
    fun `the real key goes only with Toadie's network, the default URL and the real store, however the file is reached`() {
        val refusal = "the real Toadie report key goes only with Toadie's network toadie_default, http://toadie-app:8081 and the store " +
            "project anubis (ANUBIS_SCHEDULE_ALLOW_CUSTOM=1 overrides)"
        val other = Files.createDirectories(tmp.resolve("other"))
        val hardKey = Files.createLink(other.resolve("hard.key"), key)
        val symlinkKey = Files.createSymbolicLink(other.resolve("symlink.key"), key)
        val custom = mapOf(
            "ANUBIS_SCHEDULE_TOADIE_NETWORK" to "anubis-check-toadie",
            "ANUBIS_SCHEDULE_TOADIE_URL" to "http://toadie-stub:8081",
            "ANUBIS_STORE_PROJECT" to "anubis-check",
            "STUB_TOADIE_NAMES" to "/toadie-stub-1 toadie-stub ",
        )
        // Each of the three alone, with the default project and the real key.
        custom.filterKeys { !it.startsWith("STUB_") }.forEach { (name, value) ->
            assertRefused(schedule("up", extra = mapOf(name to value, "STUB_TOADIE_NAMES" to "/toadie-stub-1 toadie-stub ")), refusal)
        }
        assertRefused(schedule("up", extra = custom), refusal)
        // Reached by another name, or by a hard link, it is still the real key.
        listOf("$hardKey", "$symlinkKey").forEach {
            assertRefused(schedule("up", extra = custom + ("ANUBIS_SCHEDULE_TOADIE_KEY_FILE" to it)), refusal)
        }
        assertEquals(emptyList(), calls(), "the fuse trips before any docker call")

        // The real settings pass, and so does a link to the real key.
        assertEquals(0, schedule("up", extra = mapOf("ANUBIS_SCHEDULE_TOADIE_KEY_FILE" to "$hardKey")).code)
        Files.delete(callsFile)
        // Only the override lifts the second rule: the deliberate custom use of the real key.
        assertEquals(0, schedule("up", extra = custom + ("ANUBIS_SCHEDULE_ALLOW_CUSTOM" to "1")).code)
        assertEquals("anubis-check-toadie", composeCalls().single().env.getValue("ANUBIS_SCHEDULE_TOADIE_NETWORK"))
        Files.delete(callsFile)
        assertRefused(schedule("up", extra = custom + ("ANUBIS_SCHEDULE_ALLOW_CUSTOM" to "yes")), refusal)
        // The override does not lift the first rule: a throwaway project never gets the real key.
        assertRefused(
            schedule(
                "up",
                extra = custom + ("ANUBIS_SCHEDULE_ALLOW_CUSTOM" to "1") + ("ANUBIS_SCHEDULE_PROJECT" to "anubis-check-schedule"),
            ),
            "$project $realFiles (key file): $onlyDefault",
        )
    }

    @Test
    fun `up refuses when no running container on Toadie's network answers to the URL's host`() {
        val message = { host: String ->
            "no running container on network toadie_default answers to the host $host of ANUBIS_SCHEDULE_TOADIE_URL: " +
                "is Toadie's stack up, and is the URL right?"
        }
        // Nothing runs on the network.
        assertRefused(schedule("up", extra = mapOf("STUB_TOADIE_IDS" to "")), message("toadie-app"))
        assertEquals(listOf("ps", "network", "ps"), calls().map { it.first })
        // Containers run, but none is called that (a name or an alias, whatever its case in the URL).
        Files.delete(callsFile)
        assertRefused(
            schedule("up", extra = mapOf("STUB_TOADIE_NAMES" to "/toadie-postgres toadie-postgres postgres \n/toadie-mailpit mailpit ")),
            message("toadie-app"),
        )
        assertEquals(listOf("ps", "network", "ps", "inspect"), calls().map { it.first })
        assertEquals(emptyList(), composeCalls())
        // An address, localhost and a part of a name are no answer either.
        mapOf(
            "http://localhost:8081" to "localhost", "http://toadie:8081" to "toadie",
            "https://toadie-app.example.com" to "toadie-app.example.com",
        ).forEach { (url, host) ->
            val custom = mapOf("ANUBIS_SCHEDULE_TOADIE_URL" to url, "ANUBIS_SCHEDULE_ALLOW_CUSTOM" to "1")
            assertRefused(schedule("up", extra = custom), message(host))
        }
        // The container's own name answers, an alias answers, and a name that only starts like it does not.
        mapOf("/toadie-app " to 0, "/other app toadie-app " to 0, "/toadie-app-1 something " to 1).forEach { (names, code) ->
            Files.delete(callsFile)
            val result = schedule("up", extra = mapOf("STUB_TOADIE_NAMES" to names))
            assertEquals(code, result.code, "$names ${result.err}")
        }
        // The host is read lower case, without port, path or credentials.
        Files.delete(callsFile)
        val shapedUrl = mapOf("ANUBIS_SCHEDULE_TOADIE_URL" to "http://TOADIE-APP:8081/base", "ANUBIS_SCHEDULE_ALLOW_CUSTOM" to "1")
        val shaped = schedule("up", extra = shapedUrl)
        assertEquals(0, shaped.code, shaped.err)
    }

    @Test
    fun `run-now passes its arguments as they are to the loop in the runner and returns its exit code`() {
        val result = schedule("run-now", "--no-store", "--pack", "docs v1", "it's", extra = mapOf("STUB_EXEC_EXIT" to "3"))
        assertEquals(3, result.code, result.err)
        assertEquals("stub run: once --no-store --pack docs v1 it's\n", result.out)
        val c = calls()
        assertEquals(listOf("compose", "compose"), c.map { it.first })
        assertEquals(listOf("ps", "--status", "running", "-q", "anubis-runner"), c[0].args.drop(5))
        assertEquals(
            listOf("exec", "-T", "anubis-runner", "/app/anubis-due", "once", "--no-store", "--pack", "docs v1", "it's"),
            c[1].args.drop(5),
        )
        assertEquals(0, schedule("run-now").code)
    }

    @Test
    fun `run-now needs the runner to be running`() {
        assertRefused(
            schedule("run-now", "--no-store", extra = mapOf("STUB_RUNNING" to "0")),
            "the runner is not running (project anubis-schedule): scripts/schedule.sh up",
        )
        assertEquals(listOf("ps"), composeCalls().map { it.composeVerb() })
    }

    @Test
    fun `status shows the runner, its version, the evidence setting, the end of its log and both files`() {
        val on = schedule("status", extra = mapOf("STUB_REPORT_URL" to "https://anubis.localhost:8091"))
        assertEquals(0, on.code, on.err)
        assertTrue(on.out.contains("stub compose ps\n"), on.out)
        assertTrue(on.out.contains("anubis 9.9.9\n"), on.out)
        assertTrue(on.out.contains("evidence links: on (https://anubis.localhost:8091)\n"), on.out)
        assertTrue(on.out.contains("the runner's log line\n"), on.out)
        assertTrue(on.out.contains("Toadie report key: $key (present)\n"), on.out)
        assertTrue(on.out.contains("GitHub token: $token (present)\n"), on.out)
        assertEquals(listOf("ps", "ps", "exec", "exec", "logs"), composeCalls().map { it.composeVerb() })
        assertEquals(listOf("ps", "--all"), composeCalls().first().args.drop(5))
        assertEquals(listOf("logs", "--no-log-prefix", "--tail", "40", "anubis-runner"), composeCalls().last().args.drop(5))

        Files.delete(token)
        val off = schedule("status")
        assertTrue(off.out.contains("evidence links: off\n"), off.out)
        assertTrue(off.out.contains("GitHub token: $token (missing)\n"), off.out)
    }

    @Test
    fun `status of a runner that is not running says so and asks it nothing`() {
        val result = schedule("status", extra = mapOf("STUB_RUNNING" to "0"))
        assertEquals(0, result.code, result.err)
        assertEquals(listOf("ps", "ps"), composeCalls().map { it.composeVerb() })
        assertFalse(result.out.contains("evidence links"), result.out)
    }

    @Test
    fun `down removes the schedule project's runner, image and volume only, and needs no file`() {
        Files.delete(key)
        Files.delete(token)
        val result = schedule("down")
        assertEquals(0, result.code, result.err)
        val c = calls()
        assertEquals(1, c.size)
        assertEquals(
            listOf("compose", "-p", "anubis-schedule", "-f", "$repo/ops/schedule/compose.yaml", "down", "--volumes", "--rmi", "local"),
            c.single().args,
        )
        assertTrue(result.out.contains("the store and Toadie are untouched"), result.out)
    }

    @Test
    fun `no command makes or changes a file under HOME`() {
        fun tree() = Files.walk(home).use { stream -> stream.map { home.relativize(it).toString() }.sorted().toList() }
        val before = tree()
        val contents = listOf(key, token).map { it.readText() }
        listOf(listOf("up"), listOf("up", "--evidence"), listOf("status"), listOf("run-now"), listOf("down")).forEach {
            assertEquals(0, schedule(*it.toTypedArray()).code, "$it")
        }
        assertEquals(before, tree())
        assertEquals(contents, listOf(key, token).map { it.readText() })
    }
}
