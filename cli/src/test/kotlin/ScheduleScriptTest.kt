package ch.nokillswit.anubis.cli

import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** `scripts/schedule.sh up|status|run-now|down` (M1-2b), over the stub `docker` of [ScheduleScriptBase]. */
class ScheduleScriptTest : ScheduleScriptBase() {
    @Test
    fun `a wrong command line is a usage error and calls nothing`() {
        listOf(
            emptyList(), listOf("start"), listOf("up", "--bogus"), listOf("up", "--evidence", "extra"),
            listOf("up", "--evidence", "--evidence"),
            listOf("status", "extra"), listOf("down", "--volumes"), listOf("render"), listOf("install"),
            listOf("baseline"), listOf("store-prune"), listOf("baseline", "frobnicate"), listOf("baseline", "--help"),
            listOf("baseline", "", "list"),
        ).forEach { args ->
            val result = schedule(*args.toTypedArray())
            assertEquals(2, result.code, "$args: ${result.err}")
            assertEquals(
                "usage: scripts/schedule.sh up [--evidence] | status | run-now [ARGS...] | baseline list|accept [ARGS...] | " +
                    "store-prune ARGS... | down\n",
                result.err,
            )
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
                "ANUBIS_SCHEDULE_SWEEP_HOURS" to "24",
                "ANUBIS_SCHEDULE_HOST_TOADIE_KEY" to "$key",
                "ANUBIS_SCHEDULE_HOST_GITHUB_TOKEN" to "$token",
                "ANUBIS_SCHEDULE_VERSION" to version,
                "ANUBIS_SCHEDULE_REVISION" to head,
                "ANUBIS_SCHEDULE_DIRTY" to "false",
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
        assertEquals("https://anubis.localhost:8491", composeCalls().single().env.getValue("ANUBIS_SCHEDULE_EVIDENCE_URL"))
        assertTrue(plain.out.contains("schedule: evidence links: on (https://anubis.localhost:8491)"), plain.out)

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
                "ANUBIS_SCHEDULE_SWEEP_HOURS" to "off",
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
                "ANUBIS_SCHEDULE_SWEEP_HOURS" to "off",
                "ANUBIS_SCHEDULE_HOST_TOADIE_KEY" to "${other.resolve("toadie.key")}",
                "ANUBIS_SCHEDULE_HOST_GITHUB_TOKEN" to "${other.resolve("github.token")}",
                "ANUBIS_STORE_PROJECT" to "anubis-check",
            ),
            compose.env.filterKeys {
                it !in setOf(
                    "ANUBIS_SCHEDULE_USER", "ANUBIS_SCHEDULE_EVIDENCE_URL", "ANUBIS_SCHEDULE_VERSION", "ANUBIS_SCHEDULE_REVISION",
                    "ANUBIS_SCHEDULE_DIRTY",
                )
            },
        )
        assertEquals("network inspect anubis-check-toadie", calls()[1].line())
        assertTrue(calls()[0].args.contains("label=com.docker.compose.project=anubis-check"))
    }

    private val reportUrlRefusal = "ANUBIS_SCHEDULE_REPORT_URL must be https://host.name[:port], a DNS name with a dot (no address), " +
        "without credentials, path, query or fragment"

    /** What `ReportUrl.parse` refuses (`ReportUrlTest`): the script refuses it too, before any docker call, and never shows it. */
    private val badReportUrls = listOf(
        "https://localhost:8491", "https://127.0.0.1:8491", "https://anubis.8491", "https://user:pw@anubis.localhost",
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
                mapOf("ANUBIS_SCHEDULE_REPORT_URL" to "http://anubis.localhost:8491"),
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
        val on = schedule("status", extra = mapOf("STUB_REPORT_URL" to "https://anubis.localhost:8491"))
        assertEquals(0, on.code, on.err)
        assertTrue(on.out.contains("stub compose ps\n"), on.out)
        assertTrue(on.out.contains("anubis 9.9.9\nschedule: image 0123456789ab, git 2.43.0\n"), on.out)
        assertTrue(on.out.contains("evidence links: on (https://anubis.localhost:8491)\n"), on.out)
        assertTrue(on.out.contains("the runner's log line\n"), on.out)
        assertTrue(on.out.contains("Toadie report key: $key (present)\n"), on.out)
        assertTrue(on.out.contains("GitHub token: $token (present)\n"), on.out)
        assertEquals(listOf("ps", "logs", "ps", "exec", "exec", "exec"), composeCalls().map { it.composeVerb() })
        assertEquals(listOf("ps", "--all"), composeCalls()[2].args.drop(5))
        assertEquals(listOf("logs", "--no-log-prefix", "anubis-runner"), composeCalls()[1].args.drop(5))
        assertTrue(on.out.startsWith("schedule: no run has finished in the log yet\n"), on.out)

        Files.delete(token)
        val off = schedule("status")
        assertTrue(off.out.contains("evidence links: off\n"), off.out)
        assertTrue(off.out.contains("GitHub token: $token (missing)\n"), off.out)
    }

    @Test
    fun `up and baseline label the image with the commit and whether the tree has changes, and the other commands pass unknown`() {
        fun labels(command: String, vararg args: String, extra: Map<String, String> = emptyMap()): Pair<String, String> {
            Files.deleteIfExists(callsFile)
            assertEquals(0, schedule(command, *args, extra = extra).code, command)
            val env = composeCalls().first { it.composeVerb() in setOf("up", "build") }.env
            return env.getValue("ANUBIS_SCHEDULE_REVISION") to env.getValue("ANUBIS_SCHEDULE_DIRTY")
        }
        assertEquals(head to "false", labels("up"))
        assertEquals(head to "true", labels("up", extra = mapOf("STUB_GIT_STATUS" to " M core/src/main/kotlin/Model.kt\n?? new.txt\n")))
        assertEquals(head to "false", labels("baseline", "list"))
        assertEquals(head to "true", labels("baseline", "list", extra = mapOf("STUB_GIT_STATUS" to "?? untracked.txt")))
        val other = "f".repeat(64)
        assertEquals(other to "false", labels("up", extra = mapOf("STUB_GIT_HEAD" to other)), "a SHA-256 repository's hash is a hash")

        // What git does not answer plainly is unknown: a hash that is none, a git that fails, a status that fails, no git at all.
        listOf("not a hash", "", "ABCDEF" + head.drop(6), head.dropLast(1)).forEach {
            assertEquals("unknown" to "unknown", labels("up", extra = mapOf("STUB_GIT_HEAD" to it)), "[$it]")
        }
        assertEquals("unknown" to "unknown", labels("up", extra = mapOf("STUB_GIT_EXIT" to "128")))
        assertEquals(head to "unknown", labels("up", extra = mapOf("STUB_GIT_STATUS_EXIT" to "128")))
        // No git on the PATH at all: the tools `up` needs and the stub docker, nothing else.
        val noGit = Files.createDirectories(tmp.resolve("no-git-bin"))
        listOf("id", "dirname", "basename", "ls", "tr").forEach { tool ->
            Files.createSymbolicLink(noGit.resolve(tool), listOf("/usr/bin", "/bin").map { Path.of("$it/$tool") }.first { it.exists() })
        }
        Files.createSymbolicLink(noGit.resolve("docker"), stubBin.resolve("docker"))
        Files.deleteIfExists(callsFile)
        assertEquals(0, schedule("up", path = "$noGit").code)
        val env = composeCalls().first { it.composeVerb() == "up" }.env
        assertEquals("unknown" to "unknown", env.getValue("ANUBIS_SCHEDULE_REVISION") to env.getValue("ANUBIS_SCHEDULE_DIRTY"))

        // The release is the build script's, whatever git says, and every command passes it (`down`, `status` and `run-now` build nothing).
        assertEquals(version, composeCalls().first { it.composeVerb() == "up" }.env.getValue("ANUBIS_SCHEDULE_VERSION"))

        // `down`, `status` and `run-now` build nothing and pass unknown, which compose needs set.
        Files.deleteIfExists(callsFile)
        listOf("down", "status", "run-now").forEach { assertEquals(0, schedule(it).code, it) }
        composeCalls().forEach {
            assertEquals("unknown" to "unknown", it.env.getValue("ANUBIS_SCHEDULE_REVISION") to it.env.getValue("ANUBIS_SCHEDULE_DIRTY"))
        }
    }

    @Test
    fun `status prints the image's commit, whether it was dirty, and the runner's git, and says unknown for what it cannot read`() {
        fun line(extra: Map<String, String> = emptyMap()): String {
            val result = schedule("status", extra = extra)
            assertEquals(0, result.code, result.err)
            return result.out.lines().single { it.startsWith("schedule: image ") }
        }
        assertEquals("schedule: image 0123456789ab, git 2.43.0", line())
        assertEquals("schedule: image $version 0123456789ab, git 2.43.0", line(mapOf("STUB_IMAGE_LABELS" to "$head|false|$version")))
        val prerelease = mapOf("STUB_IMAGE_LABELS" to "$head|true|1.2.3-rc.1")
        assertEquals("schedule: image 1.2.3-rc.1 0123456789ab (dirty), git 2.43.0", line(prerelease))
        assertEquals("schedule: image $version unknown, git 2.43.0", line(mapOf("STUB_IMAGE_LABELS" to "unknown|unknown|$version")))
        // The Ubuntu base image's own version label (or any raw value that is no release) is not shown.
        assertEquals("schedule: image 0123456789ab, git 2.43.0", line(mapOf("STUB_IMAGE_LABELS" to "$head|false|24.04")))
        assertEquals("schedule: image 0123456789ab, git 2.43.0", line(mapOf("STUB_IMAGE_LABELS" to "$head|false|<b>")))
        assertEquals("schedule: image 0123456789ab, git 2.43.0", line(mapOf("STUB_IMAGE_LABELS" to "$head|false|")))
        assertEquals("schedule: image 0123456789ab (dirty), git 2.43.0", line(mapOf("STUB_IMAGE_LABELS" to "$head|true")))
        assertEquals("schedule: image 0123456789ab (dirty unknown), git 2.43.0", line(mapOf("STUB_IMAGE_LABELS" to "$head|unknown")))
        assertEquals("schedule: image 0123456789ab (dirty unknown), git 2.43.0", line(mapOf("STUB_IMAGE_LABELS" to "$head|")))
        assertEquals("schedule: image 0123456789ab, git 2.56.1", line(mapOf("STUB_GIT_IN_RUNNER" to "git version 2.56.1 (Apple Git-154)")))
        // A label that is not a hash is not shown; neither is a git line that is none.
        val nothingRead = mapOf("STUB_IMAGE_LABELS" to "unknown|unknown", "STUB_GIT_IN_RUNNER" to "oops")
        assertEquals("schedule: image unknown, git unknown", line(nothingRead))
        assertEquals("schedule: image unknown, git 2.43.0", line(mapOf("STUB_IMAGE_LABELS" to "<script>|true")))
        assertEquals("schedule: image unknown, git 2.43.0", line(mapOf("STUB_IMAGE_LABELS" to "|")))
        assertEquals("schedule: image unknown, git 2.43.0", line(mapOf("STUB_IMAGE_LABELS" to "")))
        // Docker failing at any step is unknown, and does not fail `status`.
        assertEquals("schedule: image unknown, git 2.43.0", line(mapOf("STUB_IMAGE_ID" to "")))
        assertEquals("schedule: image unknown, git 2.43.0", line(mapOf("STUB_IMAGE_ID_EXIT" to "1")))
        assertEquals("schedule: image unknown, git 2.43.0", line(mapOf("STUB_IMAGE_LABELS_EXIT" to "1")))
        assertEquals("schedule: image 0123456789ab, git unknown", line(mapOf("STUB_GIT_IN_RUNNER_EXIT" to "1")))
        val inspected = calls().first { it.first == "image" }
        assertEquals(listOf("image", "inspect", "--format"), inspected.args.take(3))
        assertEquals("sha256:image123", inspected.args.last())
        assertTrue(calls().any { it.args == listOf("inspect", "--format", "{{.Image}}", "runner123") })
    }

    @Test
    fun `status says the sweep setting of the container, off or every N hours, and unknown for anything it cannot read`() {
        fun line(env: String?, extra: Map<String, String> = emptyMap()): String {
            val result = schedule("status", extra = (if (env == null) emptyMap() else mapOf("STUB_ENV" to env)) + extra)
            assertEquals(0, result.code, result.err)
            return result.out.lines().single { it.startsWith("schedule: sweep") }
        }
        assertEquals("schedule: sweep every 24 h", line(null), "the stub's default environment")
        assertEquals("schedule: sweep off", line("A=1\nANUBIS_SWEEP_HOURS=off\n"))
        assertEquals("schedule: sweep every 6 h", line("ANUBIS_SWEEP_HOURS=6\nB=2\n"))
        assertEquals("schedule: sweep every 7 h", line("ANUBIS_SWEEP_HOURS=007\n"), "leading zeros are no octal")
        // Not read: no variable, none the loop would accept, no answer. The value is never shown.
        assertEquals("schedule: sweep unknown", line("ANUBIS_TOADIE_URL=x\n"))
        assertEquals("schedule: sweep unknown", line("ANUBIS_SWEEP_HOURS=\n"))
        assertEquals("schedule: sweep unknown", line("ANUBIS_SWEEP_HOURS=soon\n"))
        assertEquals("schedule: sweep unknown", line("ANUBIS_SWEEP_HOURS=0\n"))
        assertEquals("schedule: sweep unknown", line("ANUBIS_SWEEP_HOURS=1234567890\n"))
        assertEquals("schedule: sweep unknown", line(null, mapOf("STUB_ENV_EXIT" to "1", "STUB_ENV" to "")))
        assertFalse(schedule("status", extra = mapOf("STUB_ENV" to "ANUBIS_SWEEP_HOURS=soon\n")).out.contains("soon"))
        assertTrue(calls().any { it.args == listOf("inspect", "--format", "{{range .Config.Env}}{{println .}}{{end}}", "runner123") })
    }

    @Test
    fun `status of a restarting runner says so, shows its last log lines and its sweep setting, and does not fail`() {
        val restarting = mapOf(
            "STUB_RUNNING" to "0", "STUB_RESTARTING" to "1", "STUB_ENV" to "ANUBIS_SWEEP_HOURS=soon\n",
            "STUB_LOGS" to "anubis-due: ANUBIS_SWEEP_HOURS must be off or a whole number of hours, at least 1",
        )
        val result = schedule("status", extra = restarting)
        assertEquals(0, result.code, result.err)
        assertTrue(result.out.startsWith("schedule: the runner is restarting: it keeps exiting and being started again"), result.out)
        assertTrue(result.out.contains("schedule: sweep unknown\n"), result.out)
        assertTrue(result.out.contains("anubis-due: ANUBIS_SWEEP_HOURS must be off or a whole number of hours, at least 1\n"), result.out)
        assertFalse(result.out.contains("the runner is not running"), result.out)
        assertFalse(result.out.contains("evidence links"), "nothing is asked of a container that is not up")
        assertTrue(result.out.contains("Toadie report key: $key (present)\n"), result.out)
        assertEquals(listOf("ps", "ps", "logs", "ps"), composeCalls().map { it.composeVerb() })
        assertEquals(listOf("logs", "--no-log-prefix", "anubis-runner"), composeCalls()[2].args.drop(5))
    }

    @Test
    fun `a compose ps that fails is a runner that is not running, and does not fail status`() {
        val result = schedule("status", extra = mapOf("STUB_PS_Q_EXIT" to "1"))
        assertEquals(0, result.code, result.err)
        assertTrue(result.out.startsWith("schedule: the runner is not running\n"), result.out)
        assertFalse(result.out.contains("schedule: image"), result.out)
        assertTrue(result.out.contains("Toadie report key: $key (present)\n"), result.out)
    }

    @Test
    fun `a runner that is not running prints no image line`() {
        assertFalse(schedule("status", extra = mapOf("STUB_RUNNING" to "0")).out.contains("schedule: image"))
    }

    @Test
    fun `status of a runner that is not running says so and asks it nothing`() {
        val result = schedule("status", extra = mapOf("STUB_RUNNING" to "0"))
        assertEquals(0, result.code, result.err)
        assertEquals(listOf("ps", "ps", "ps"), composeCalls().map { it.composeVerb() }, "running, restarting, then the table")
        assertEquals(listOf("ps", "--status", "restarting", "-q", "anubis-runner"), composeCalls()[1].args.drop(5))
        assertFalse(result.out.contains("evidence links"), result.out)
        assertFalse(result.out.contains("schedule: sweep"), result.out)
        assertTrue(result.out.startsWith("schedule: the runner is not running\n"), result.out)
    }

    @Test
    fun `status of a log it cannot read says so and still shows the rest`() {
        val result = schedule("status", extra = mapOf("STUB_LOGS_EXIT" to "1"))
        assertEquals(1, result.code, result.err)
        assertTrue(result.out.startsWith("schedule: the log could not be read\n"), result.out)
        assertTrue(result.out.contains("Toadie report key: $key (present)\n"), result.out)
    }

    private fun statusLine(logs: String): String {
        val result = schedule("status", extra = mapOf("STUB_LOGS" to logs))
        assertEquals(0, result.code, result.err)
        return result.out.lines().first()
    }

    private val due = "=== 2026-12-09T10:00:00Z anubis run --due --known-older-than 7"
    private val sweep = "=== 2026-12-09T10:00:05Z anubis run --all --since-last 24"

    @Test
    fun `status leads with the codes when the last runs all ended in an error, newest first`() {
        val logs = "$due\nanubis: store: down\n=== exit 0\n$sweep\n=== exit 1\n$due\n=== exit 3\n$sweep\n=== exit 3\n$due\n=== exit 124"
        assertEquals("schedule: the last 3 runs ended in an error (exit 124, 3, 3)", statusLine(logs))
    }

    @Test
    fun `status leads with how the last run exited, and when it started, when it is not a run of errors`() {
        assertEquals("schedule: the last run exited 0 at 2026-12-09T10:00:05Z", statusLine("$due\n=== exit 3\n$sweep\n=== exit 0"))
        // One error is not yet a streak, and a FAIL (1) is a verdict, not an error.
        assertEquals("schedule: the last run exited 3 at 2026-12-09T10:00:00Z", statusLine("$due\n=== exit 0\n$due\n=== exit 3"))
        // Two errors are not yet a streak (the app says "failing" at three).
        assertEquals(
            "schedule: the last run exited 3 at 2026-12-09T10:00:00Z",
            statusLine("$due\n=== exit 1\n$due\n=== exit 3\n$due\n=== exit 3"),
        )
        assertEquals(
            "schedule: the last run exited 1 at 2026-12-09T10:00:00Z",
            statusLine("$due\n=== exit 3\n$due\n=== exit 3\n$due\n=== exit 1"),
        )
    }

    @Test
    fun `status does not count a skipped run, and tells a run without a header by its code alone`() {
        val skipped = "=== 2026-12-09T10:00:09Z skipped: run 12 is still going"
        assertEquals(
            "schedule: the last 3 runs ended in an error (exit 3, 3, 3)",
            statusLine("$due\n=== exit 3\n$skipped\n$sweep\n=== exit 3\n$due\n=== exit 3"),
        )
        assertEquals("schedule: the last run exited 3", statusLine("anubis: something\n=== exit 3"))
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
        listOf(
            listOf("up"), listOf("up", "--evidence"), listOf("status"), listOf("run-now"), listOf("baseline", "list"), listOf("down"),
        ).forEach {
            assertEquals(0, schedule(*it.toTypedArray()).code, "$it")
        }
        assertEquals(before, tree())
        assertEquals(contents, listOf(key, token).map { it.readText() })
    }
}
