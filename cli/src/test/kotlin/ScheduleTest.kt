package ch.nokillswit.anubis.cli

import org.w3c.dom.Element
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.io.path.exists
import kotlin.io.path.isExecutable
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * `scripts/schedule.sh` and the wrapper launchd runs, `ops/launchd/anubis-due` (M1-2a). Offline: a stub launcher stands in for
 * Anubis, a stub `launchctl` (first on PATH for every call) for launchd, and every path points into a temporary directory.
 */
class ScheduleTest {
    private val repo = File(System.getProperty("repo.root"))
    private val tmp: Path = Files.createTempDirectory("anubis-schedule")
    private val home = tmp.resolve("share/anubis")
    private val agents = tmp.resolve("LaunchAgents")
    private val logs = tmp.resolve("Logs")
    private val releases = home.resolve("releases")
    private val launchctlCalls = tmp.resolve("launchctl.calls")

    @AfterTest
    fun `remove the temporary directory`() {
        tmp.toFile().deleteRecursively()
    }

    private data class Result(val code: Int, val out: String, val err: String)

    private fun run(vararg command: String, extra: Map<String, String> = emptyMap()): Result {
        val out = tmp.resolve("out.txt").toFile()
        val err = tmp.resolve("err.txt").toFile()
        val process = ProcessBuilder(*command).directory(repo).redirectOutput(out).redirectError(err).apply {
            environment().apply {
                put("HOME", tmp.toString())
                put("JAVA_HOME", "/opt/jdk & co")
                put("ANUBIS_HOME", home.toString())
                put("LAUNCH_AGENTS", agents.toString())
                put("ANUBIS_LOG_DIR", logs.toString())
                put("ANUBIS_DIST", stubDist().toString())
                put("PATH", "${stubLaunchctl()}:${System.getenv("PATH")}")
                putAll(extra)
            }
        }.start()
        assertTrue(process.waitFor(30, TimeUnit.SECONDS), "${command.toList()} did not finish")
        return Result(process.exitValue(), out.readText(), err.readText())
    }

    private fun schedule(vararg args: String, extra: Map<String, String> = emptyMap()) =
        run("bash", "scripts/schedule.sh", *args, extra = extra)

    /** A launcher that prints its version, or its arguments and JAVA_HOME and exits with STUB_EXIT. */
    private fun stubDist(): Path {
        val dist = tmp.resolve("dist")
        val bin = dist.resolve("bin/anubis")
        if (!bin.exists()) {
            Files.createDirectories(bin.parent)
            bin.writeText(
                """
                #!/bin/bash
                if [ "${'$'}1" = --version ]; then echo "anubis ${'$'}{STUB_VERSION:-9.9.9}"; exit 0; fi
                echo "args: ${'$'}*"
                echo "java: ${'$'}JAVA_HOME"
                exit "${'$'}{STUB_EXIT:-0}"
                """.trimIndent() + "\n",
            )
            bin.toFile().setExecutable(true)
        }
        return dist
    }

    /** The top-level dict of a plist, as key to element; the DTD is never fetched. */
    private fun plist(text: String): Map<String, Element> {
        val factory = DocumentBuilderFactory.newInstance()
        factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
        val dict = factory.newDocumentBuilder().parse(text.byteInputStream()).documentElement.getElementsByTagName("dict").item(0)
        val children = (0 until dict.childNodes.length).map { dict.childNodes.item(it) }.filterIsInstance<Element>()
        return children.chunked(2).associate { (key, value) -> key.textContent to value }
    }

    @Test
    fun `the agent runs the installed wrapper hourly, in the background, with the JDK written in`() {
        val result = schedule("render")
        assertEquals(0, result.code, result.err)
        val dict = plist(result.out)
        assertEquals("ch.nokillswit.anubis.due", dict.getValue("Label").textContent)
        assertEquals("$home/current/anubis-due", dict.getValue("ProgramArguments").textContent.trim())
        assertEquals("3600", dict.getValue("StartInterval").textContent)
        assertEquals("false", dict.getValue("RunAtLoad").tagName)
        assertEquals("Background", dict.getValue("ProcessType").textContent)
        val environment = dict.getValue("EnvironmentVariables").getElementsByTagName("string")
        assertEquals("/opt/jdk & co", environment.item(0).textContent)
        assertEquals(logs.toString(), environment.item(1).textContent)
        assertEquals("$logs/launchd.log", dict.getValue("StandardErrorPath").textContent)
    }

    @Test
    fun `install copies the launcher out of the repo, keeps only that release, and writes the plist`() {
        val first = schedule("install", "--no-load")
        assertEquals(0, first.code, first.err)
        assertTrue(first.out.contains("anubis 9.9.9 installed in $releases/9.9.9"), first.out)
        assertTrue(first.out.contains("not loaded (--no-load)"), first.out)
        assertTrue(first.err.contains("no Toadie report key at ~/.config/anubis/toadie-report.key"), first.err)
        assertTrue(first.err.contains("no GitHub token at ~/.config/anubis/github.token"), first.err)
        assertTrue(
            first.err.contains("no store password at ~/.config/anubis/store.password: runs are not kept (scripts/store.sh up)"),
            first.err,
        )
        assertTrue(home.resolve("current/anubis-due").isExecutable())
        assertEquals("releases/9.9.9", Files.readSymbolicLink(home.resolve("current")).toString())
        assertEquals(schedule("render").out, agents.resolve("ch.nokillswit.anubis.due.plist").readText())
        assertEquals(listOf("print"), calls())

        Files.createDirectories(tmp.resolve(".config/anubis"))
        listOf("toadie-report.key", "github.token", "store.password").forEach { Files.writeString(tmp.resolve(".config/anubis/$it"), "x") }
        val store = Files.createDirectories(home.resolve("store")).resolve("history.jsonl").also { it.writeText("{}") }
        val second = schedule("install", "--no-load", extra = mapOf("STUB_VERSION" to "9.9.10"))
        assertEquals(0, second.code, second.err)
        assertEquals("", second.err)
        assertEquals(listOf("9.9.10"), releases.toFile().list()!!.toList())
        assertTrue(store.exists(), "install touches nothing outside releases/ and current")
    }

    @Test
    fun `a loaded agent is unloaded before its files change and loaded again after, and status and run-now see it`() {
        val notLoaded = schedule("run-now")
        assertEquals(1, notLoaded.code)
        assertEquals("schedule: agent ch.nokillswit.anubis.due is not loaded: scripts/schedule.sh install\n", notLoaded.err)
        Files.delete(launchctlCalls)
        val first = schedule("install")
        assertEquals(0, first.code, first.err)
        assertTrue(first.out.contains("agent ch.nokillswit.anubis.due loaded"), first.out)
        assertEquals(listOf("print", "bootstrap"), calls())

        val again = schedule("install")
        assertEquals(0, again.code, again.err)
        assertEquals(listOf("print", "bootstrap", "print", "bootout", "print", "bootstrap"), calls())

        val status = schedule("status")
        assertEquals(0, status.code, status.err)
        assertTrue(status.out.contains("installed: releases/9.9.9 in $home"), status.out)
        assertTrue(status.out.contains("agent: state = not running\nagent: last exit code = 3\nagent: runs = 2"), status.out)

        val runNow = schedule("run-now")
        assertEquals(0, runNow.code, runNow.err)
        assertEquals("kickstart", calls().last())

        val parked = schedule("install", "--no-load")
        assertTrue(parked.out.contains("unloaded for the install and left unloaded (--no-load)"), parked.out)
        assertTrue(schedule("status").out.contains("agent: not loaded"))
    }

    @Test
    fun `uninstall unloads the agent and removes only what install made`() {
        assertEquals(0, schedule("install").code)
        Files.createDirectories(logs).resolve("due.log").writeText("kept")
        val store = Files.createDirectories(home.resolve("store")).resolve("history.jsonl").also { it.writeText("{}") }
        val result = schedule("uninstall")
        assertEquals(0, result.code, result.err)
        assertEquals("bootout", calls().dropLast(1).last())
        assertFalse(releases.exists())
        assertFalse(home.resolve("current").exists())
        assertFalse(agents.resolve("ch.nokillswit.anubis.due.plist").exists())
        assertTrue(store.exists())
        assertEquals("kept", logs.resolve("due.log").readText())
        assertTrue(schedule("status").out.contains("plist: none (not installed)"))
        Files.delete(store)
        Files.delete(store.parent)
        assertEquals(0, schedule("uninstall").code)
        assertFalse(home.exists(), "an empty install root goes too")
    }

    /** A `launchctl` that records its calls and keeps one agent's loaded state in a file, like launchd would. */
    private fun stubLaunchctl(): Path {
        val dir = tmp.resolve("stub-bin")
        val script = dir.resolve("launchctl")
        if (!script.exists()) {
            Files.createDirectories(dir)
            val state = tmp.resolve("launchctl.loaded")
            script.writeText(
                """
                #!/bin/bash
                echo "${'$'}*" >> "$launchctlCalls"
                case "${'$'}1" in
                  print) [ -f "$state" ] || exit 113; printf '\tstate = not running\n\tlast exit code = 3\n\truns = 2\n' ;;
                  bootout) rm -f "$state" ;;
                  bootstrap) touch "$state" ;;
                esac
                """.trimIndent() + "\n",
            )
            script.toFile().setExecutable(true)
        }
        return dir
    }

    private fun calls(): List<String> =
        if (!launchctlCalls.exists()) {
            emptyList()
        } else {
            launchctlCalls.readText().lines().filter { it.isNotEmpty() }.map { it.substringBefore(" gui/") }
        }

    @Test
    fun `the wrapper logs each run with a header and its exit code, and passes it on`() {
        assertEquals(0, schedule("install", "--no-load").code)
        val wrapper = home.resolve("current/anubis-due").toString()
        val failed = run(wrapper, "--no-report-to-toadie", extra = mapOf("STUB_EXIT" to "3"))
        assertEquals(3, failed.code)
        assertEquals("", failed.out + failed.err)
        val passed = run(wrapper)
        assertEquals(0, passed.code)
        val log = logs.resolve("due.log").readText().lines()
        assertTrue(Regex("""=== \d{4}-\d\d-\d\dT\d\d:\d\d:\d\dZ anubis run --due --no-report-to-toadie""").matches(log[0]), log[0])
        assertEquals(listOf("args: run --due --no-report-to-toadie", "java: /opt/jdk & co", "=== exit 3"), log.subList(1, 4))
        assertTrue(log[4].endsWith(" anubis run --due"), log[4])
        assertEquals(listOf("args: run --due", "java: /opt/jdk & co", "=== exit 0", ""), log.subList(5, 9))
    }

    @Test
    fun `a log past 1 MiB moves aside before the next run`() {
        assertEquals(0, schedule("install", "--no-load").code)
        Files.createDirectories(logs)
        val old = "x".repeat(1_048_577)
        logs.resolve("due.log").writeText(old)
        assertEquals(0, run(home.resolve("current/anubis-due").toString()).code)
        assertEquals(old, logs.resolve("due.log.1").readText())
        assertTrue(logs.resolve("due.log").readText().startsWith("=== "))
        logs.resolve("due.log").writeText("y".repeat(1_048_576))
        assertEquals(0, run(home.resolve("current/anubis-due").toString()).code)
        assertTrue(logs.resolve("due.log").readText().startsWith("y"), "exactly 1 MiB stays where it is")
    }

    @Test
    fun `a log that cannot be written stops the run with exit 74, never a silent success`() {
        assertEquals(0, schedule("install", "--no-load").code)
        Files.createDirectories(logs.resolve("due.log"))
        val result = run(home.resolve("current/anubis-due").toString())
        assertEquals(74, result.code)
        assertTrue(result.err.contains("anubis-due: cannot write $logs/due.log"), result.err)
    }

    @Test
    fun `a run started while another is going is skipped, and a lock left by a killed run is taken over`() {
        assertEquals(0, schedule("install", "--no-load").code)
        val wrapper = home.resolve("current/anubis-due").toString()
        val lock = Files.createDirectories(logs.resolve("due.lock"))
        lock.resolve("pid").writeText("${ProcessHandle.current().pid()}\n")
        assertEquals(75, run(wrapper).code)
        assertTrue(logs.resolve("due.log").readText().endsWith("skipped: run ${ProcessHandle.current().pid()} is still going\n"))
        lock.resolve("pid").writeText("2147483646\n")
        assertEquals(0, run(wrapper).code)
        assertFalse(lock.exists(), "the lock goes with the run")
    }

    @Test
    fun `a wrong command line or a missing launcher is refused`() {
        listOf(arrayOf(), arrayOf("bogus"), arrayOf("render", "x"), arrayOf("install", "--load")).forEach { args ->
            val result = schedule(*args)
            assertEquals(2, result.code, args.toList().toString())
            assertTrue(result.err.startsWith("usage: scripts/schedule.sh"), result.err)
        }
        val missing = schedule("install", extra = mapOf("ANUBIS_DIST" to tmp.resolve("nowhere").toString()))
        assertEquals(1, missing.code)
        assertEquals("schedule: no launcher at ${tmp.resolve("nowhere")}: build it first (scripts/gates.sh)\n", missing.err)
        assertFalse(home.exists())
    }
}
