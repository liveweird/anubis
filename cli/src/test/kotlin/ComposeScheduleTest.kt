package ch.nokillswit.anubis.cli

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The schedule's runner as `ops/schedule/compose.yaml` states it (M1-2b): it publishes nothing, is hardened and bounded, mounts exactly
 * the user's two files read-only and keeps no secret as a value; the places it tells the CLI are exactly the ones `Places` reads, and
 * `Places.fromEnv` accepts them with the script's defaults; its workspace, its store host and its build target agree with the
 * Dockerfile, the loop and the store's compose file; and every variable it interpolates is one `scripts/schedule.sh` gives it.
 */
class ComposeScheduleTest {
    private val repo = File(System.getProperty("repo.root"))
    private val compose = repo.resolve("ops/schedule/compose.yaml").readLines().filterNot { it.trimStart().startsWith("#") }
    private val script = repo.resolve("scripts/schedule.sh").readText()
    private val loop = repo.resolve("ops/schedule/anubis-due").readText()
    private val dockerfile = repo.resolve("Dockerfile").readLines()
    private val storeCompose = repo.resolve("ops/postgres/compose.yaml").readLines().filterNot { it.trimStart().startsWith("#") }

    /** The lines of the block under the key [key] at [indent] spaces, up to the next line indented that much or less. */
    private fun block(key: String, indent: Int, lines: List<String> = compose): List<String> {
        val start = lines.indexOfFirst { it == " ".repeat(indent) + "$key:" }
        assertTrue(start >= 0, "$key: is not at indent $indent")
        return lines.drop(start + 1).takeWhile { it.isBlank() || it.length - it.trimStart().length > indent }.filter { it.isNotBlank() }
    }

    private fun environment(): Map<String, String> = block("environment", 4).associate {
        val (name, value) = it.trim().split(": ", limit = 2)
        name to value.trim('"')
    }

    /** What the script's compose() sets for compose: the variables it names, and the default each one has in the script's settings. */
    private fun scriptSets(): Set<String> {
        val assignment = Regex("""^\s+(ANUBIS_[A-Z_]+)="[^"]*" \\$""", RegexOption.MULTILINE)
        return assignment.findAll(script.substringAfter("compose() {")).map { it.groupValues[1] }.toSet()
    }

    private fun scriptDefault(name: String): String =
        Regex("""\$\{$name:-([^}]*)}""").find(script)?.groupValues?.get(1) ?: error("$name has no default in scripts/schedule.sh")

    /** The environment as compose resolves it with the script's defaults, and [evidence] as the report URL. */
    private fun resolved(evidence: String): Map<String, String> = environment().mapValues { (_, value) ->
        Regex("""\$\{(ANUBIS_[A-Z_]+)(?::-[^}]*|:\?[^}]*|\?[^}]*)?}""").replace(value) { match ->
            when (val name = match.groupValues[1]) {
                "ANUBIS_SCHEDULE_EVIDENCE_URL" -> evidence
                "ANUBIS_SCHEDULE_TOADIE_URL" -> scriptDefault(name)
                "ANUBIS_SCHEDULE_FIRST_DELAY" -> scriptDefault(name)
                "ANUBIS_SCHEDULE_INTERVAL" -> scriptDefault(name)
                "ANUBIS_SCHEDULE_SWEEP_HOURS" -> SWEEP_HOURS_DEFAULT
                else -> error("the environment interpolates $name, which this test does not know")
            }
        }
    }

    @Test
    fun `the environment is exactly the places the CLI reads and the loop's three settings`() {
        val loopSettings = setOf("ANUBIS_DUE_FIRST_DELAY", "ANUBIS_DUE_INTERVAL", "ANUBIS_SWEEP_HOURS")
        assertEquals(Places.VARIABLES + loopSettings, environment().keys)
        loopSettings.forEach { assertTrue(it in loop, "the loop reads $it") }
    }

    @Test
    fun `the CLI accepts the places the environment gives it, with the script's defaults`() {
        val off = Places.fromEnv(resolved(evidence = ""))
        assertEquals("http://toadie-app:8081", off.toadieUrl)
        assertEquals("jdbc:postgresql://anubis-store:5432/anubis", off.storeUrl.jdbc)
        assertEquals("/run/secrets/toadie-report.key", off.toadieKeyFile.toString())
        assertEquals("/run/secrets/github.token", off.gitHubTokenFile.toString())
        assertEquals("/var/lib/anubis/workspace", off.workspace.toString())
        assertNull(off.reportUrl, "set and empty is links off")
        assertEquals("https://anubis.localhost:8091", Places.fromEnv(resolved("https://anubis.localhost:8091")).reportUrl)
        val delays = resolved("")
        assertEquals("300", delays.getValue("ANUBIS_DUE_FIRST_DELAY"))
        assertEquals("3600", delays.getValue("ANUBIS_DUE_INTERVAL"))
        assertEquals("24", delays.getValue("ANUBIS_SWEEP_HOURS"), "the sweep is daily unless the caller's environment says otherwise")
    }

    @Test
    fun `the sweep's setting is the one variable compose takes from the caller, 24 by default, and the script neither sets nor reads it`() {
        val variable = "ANUBIS_SCHEDULE_SWEEP_HOURS"
        assertTrue(compose.any { "ANUBIS_SWEEP_HOURS: \${$variable:-$SWEEP_HOURS_DEFAULT}" in it }, "the default is the loop's own, 24")
        assertFalse(variable in scriptSets(), "scripts/schedule.sh does not forward it")
        assertFalse(variable in script, "scripts/schedule.sh does not read it: the sweep is the design, not a knob of `up`")
    }

    @Test
    fun `every variable the file interpolates is one the script sets, and the evidence one may be empty but never unset`() {
        val name = Regex("""\$\{(ANUBIS_[A-Z_]+)""")
        val interpolated = compose.flatMap { line -> name.findAll(line).map { it.groupValues[1] }.toList() }.toSet()
        val defaulted = setOf("ANUBIS_STORE_PROJECT", "ANUBIS_SCHEDULE_SWEEP_HOURS")
        assertEquals(interpolated - defaulted, scriptSets() - defaulted, "the script sets exactly what compose needs")
        assertTrue("ANUBIS_STORE_PROJECT" in scriptSets())
        assertTrue(compose.any { "\${ANUBIS_SCHEDULE_EVIDENCE_URL?" in it }, "set and empty is off; unset is refused")
        assertTrue(compose.none { "ANUBIS_SCHEDULE_EVIDENCE_URL:" in it }, "an empty value must not be taken for unset")
    }

    @Test
    fun `nothing is published or shared with the host's engine or processes`() {
        val text = compose.joinToString("\n")
        listOf("ports:", "expose:", "network_mode", "privileged", "pid:", "ipc:", "devices:", "docker.sock", "healthcheck").forEach {
            assertFalse(it in text, "the compose file has no $it")
        }
    }

    @Test
    fun `the container is hardened, bounded and its log is bounded`() {
        val text = compose.joinToString("\n")
        assertTrue("    read_only: true" in text)
        assertEquals(listOf("- ALL"), block("cap_drop", 4).map { it.trim() })
        assertEquals(listOf("- no-new-privileges:true"), block("security_opt", 4).map { it.trim() })
        assertEquals(listOf("- /tmp:size=128m"), block("tmpfs", 4).map { it.trim() })
        assertEquals(listOf("- ."), block("dns_search", 4).map { it.trim() })
        assertEquals(listOf("- ndots:0"), block("dns_opt", 4).map { it.trim() })
        assertTrue("    mem_limit: 1g" in text)
        assertTrue("    pids_limit: 256" in text)
        assertTrue("    stop_grace_period: 30s" in text, "the loop gets time to stop a run in progress and give the lock back")
        assertTrue("    restart: unless-stopped" in text)
        assertEquals(
            listOf("driver: json-file", "options:", "max-size: \"10m\"", "max-file: \"3\""),
            block("logging", 4).map { it.trim() },
        )
        val user = Regex("""user: "\$\{ANUBIS_SCHEDULE_USER:\?[^}]+}"""")
        assertTrue(user.containsMatchIn(text), "the host user's uid:gid, set by the script")
    }

    @Test
    fun `the tests' takeover hook is set by nothing that ships`() {
        val hook = "ANUBIS_DUE_TAKEOVER_HOOK"
        listOf("ops/schedule/compose.yaml", "Dockerfile", "scripts/schedule.sh", "scripts/app.sh", "ops/app/compose.yaml").forEach {
            assertFalse(hook in repo.resolve(it).readText(), "$it names $hook")
        }
        assertTrue(hook in loop, "the loop reads it")
    }

    @Test
    fun `no file the runner writes is larger than a gibibyte, in bytes, soft and hard`() {
        assertEquals(listOf("fsize:", "soft: 1073741824", "hard: 1073741824"), block("ulimits", 4).map { it.trim() })
        assertEquals(1024L * 1024 * 1024, 1_073_741_824L, "1 GiB, in bytes: RLIMIT_FSIZE counts bytes, whatever `ulimit -f` shows")
    }

    @Test
    fun `the image is built with the release, the commit and the dirty flag the script sets`() {
        assertEquals(
            listOf(
                "ANUBIS_VERSION: \${ANUBIS_SCHEDULE_VERSION:?scripts/schedule.sh sets it}",
                "ANUBIS_REVISION: \${ANUBIS_SCHEDULE_REVISION:?scripts/schedule.sh sets it}",
                "ANUBIS_DIRTY: \${ANUBIS_SCHEDULE_DIRTY:?scripts/schedule.sh sets it}",
            ),
            block("args", 6).map { it.trim() },
        )
        listOf("ANUBIS_SCHEDULE_VERSION", "ANUBIS_SCHEDULE_REVISION", "ANUBIS_SCHEDULE_DIRTY").forEach {
            assertTrue(it in scriptSets(), "the script sets $it")
        }
    }

    @Test
    fun `exactly the user's two files are mounted, read-only, and no credential is a value`() {
        val volumes = block("volumes", 4).map { it.trim() }
        assertEquals(2, volumes.count { it == "- type: bind" }, volumes.toString())
        assertEquals(2, volumes.count { it.startsWith("source: \${ANUBIS_SCHEDULE_HOST_") })
        val secrets = volumes.filter { it.startsWith("target: /run/secrets/") }.map { it.removePrefix("target: ") }
        assertEquals(listOf("/run/secrets/toadie-report.key", "/run/secrets/github.token"), secrets)
        assertEquals(3, volumes.count { it.startsWith("target: ") }, "the two files and the workspace: nothing else of the host")
        assertEquals(2, volumes.count { it == "read_only: true" }, "both files are read-only")
        assertEquals(2, volumes.count { it == "create_host_path: false" }, "a missing file is an error, never an empty directory")
        environment().forEach { (name, value) ->
            assertFalse("PASSWORD" in name, "no password variable: the store's is built into the CLI")
            if ("KEY" in name || "TOKEN" in name) {
                assertTrue(name.endsWith("_FILE") && value.startsWith("/run/secrets/"), "$name names a file, never holds a credential")
            }
        }
    }

    @Test
    fun `the workspace is the volume the Dockerfile made writable, and the store is the alias the store's compose file gives`() {
        val workspace = environment().getValue("ANUBIS_WORKSPACE")
        val volumes = block("volumes", 4).map { it.trim() }
        assertTrue("source: workspace" in volumes)
        assertEquals(workspace, volumes[volumes.indexOf("source: workspace") + 1].removePrefix("target: "))
        assertTrue("RUN mkdir -p $workspace && chmod 1777 $workspace" in dockerfile, "the image's directory is the volume's mount")
        assertEquals(listOf("workspace:"), block("volumes", 0).map { it.trim() }, "the named volume is declared, and is the only one")

        val alias = block("aliases", 8, storeCompose).map { it.trim().removePrefix("- ") }.single()
        assertEquals("jdbc:postgresql://$alias:5432/anubis", environment().getValue("ANUBIS_STORE_URL"))
        assertTrue(storeCompose.any { "POSTGRES_PASSWORD: anubis" in it }, "the CLI's built-in password is the store's")
        assertTrue(compose.none { "anubis-store" in it && "ANUBIS_STORE_URL" !in it }, "the store is named in one place")
    }

    @Test
    fun `the one-off container of baseline and store-prune has the runner's store address and hardening, and the store's network only`() {
        val storeUrl = Regex("""^store_url=(\S+)$""", RegexOption.MULTILINE).find(script)?.groupValues?.get(1)
        assertEquals(environment().getValue("ANUBIS_STORE_URL"), storeUrl, "the script and the compose file name the store alike")
        val body = script.substringAfter("\none_off() {").substringBefore("\ndown() {").lines()
            .filterNot { it.trimStart().startsWith("#") }.joinToString("\n")
        listOf(
            "--read-only", "--cap-drop ALL", "--security-opt no-new-privileges:true", "--tmpfs /tmp:size=128m", "--memory 1g",
            "--pids-limit 256", "--dns-search .", "--dns-option ndots:0", "--rm", "--entrypoint /app/bin/anubis",
            "--network \"\${store_project}_default\"", "--env \"ANUBIS_STORE_URL=\$store_url\"",
        ).forEach { assertTrue(it in body, "the one-off container has $it") }
        listOf("toadie", "secret", "key_file", "token_file", "--volume", "--mount", "--publish", "--user", "docker.sock", "--privileged")
            .forEach { assertFalse(it in body.lowercase(), "the one-off container has no $it") }
        assertEquals(1, Regex("""--network""").findAll(body).count(), "one network: the store's")
        val text = compose.joinToString("\n")
        listOf("    mem_limit: 1g", "    pids_limit: 256", "- /tmp:size=128m").forEach { assertTrue(it in text, "the runner has $it") }
    }

    @Test
    fun `both networks are external ones, the service has no other, and the build target is a stage of the Dockerfile`() {
        assertEquals(listOf("- store", "- toadie"), block("networks", 4).map { it.trim() })
        val top = compose.drop(compose.indexOfFirst { it == "networks:" } + 1).takeWhile { it.startsWith(" ") }
        assertEquals(listOf("store:", "toadie:"), top.filter { Regex("^ {2}\\S").containsMatchIn(it) }.map { it.trim() })
        assertEquals(2, top.count { it.trim() == "external: true" })
        assertTrue(top.any { "name: \${ANUBIS_STORE_PROJECT:-anubis}_default" in it }, "the store's network follows the store's project")
        assertTrue(top.any { "name: \${ANUBIS_SCHEDULE_TOADIE_NETWORK:?" in it })
        assertFalse(top.any { it.trim() == "default:" }, "no network of its own")

        val build = block("build", 4).map { it.trim() }
        assertTrue("target: runner" in build && "dockerfile: Dockerfile" in build && "context: ../.." in build, build.toString())
        assertTrue(dockerfile.any { it.startsWith("FROM ") && it.endsWith(" AS runner") }, "the Dockerfile has the runner stage")
    }
}

/** The sweep setting compose gives the loop when the caller's environment has none: the loop's own default. */
private const val SWEEP_HOURS_DEFAULT = "24"
