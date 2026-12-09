package ch.nokillswit.anubis.cli

import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.io.path.exists
import kotlin.io.path.readLines
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * `ops/schedule/anubis-due`, the loop the runner container runs (M1-2b). Real bash and real processes, offline: the script is
 * copied next to a stub `bin/anubis`, a stub `timeout` (first on PATH) records its arguments and runs the command, the lock is in
 * a temporary directory, and the loop looks at the clock every 0.1 s. Waits poll up to a deadline; nothing sleeps for a guess,
 * except to show that something did not happen yet.
 */
class DueLoopTest {
    private val tmp: Path = Files.createTempDirectory("anubis-due").toRealPath()
    private val app = Files.createDirectories(tmp.resolve("app"))
    private val lock = tmp.resolve("due.lock")
    private val calls = tmp.resolve("calls.txt")
    private val started = tmp.resolve("started.txt")
    private val processes = mutableListOf<Process>()

    init {
        val repo = File(System.getProperty("repo.root"))
        val script = app.resolve("anubis-due")
        Files.copy(repo.resolve("ops/schedule/anubis-due").toPath(), script)
        script.toFile().setExecutable(true)
        stub(
            app.resolve("bin/anubis"),
            """
            echo "anubis ${'$'}*" >> "${'$'}STUB_CALLS"
            echo "the run's output"
            hold="${'$'}{STUB_HOLD:-}"
            code="${'$'}{STUB_EXIT:-0}"
            if [ "${'$'}{1:-} ${'$'}{2:-}" = "run --all" ]; then
              hold="${'$'}{STUB_HOLD_SWEEP:-}"
              code="${'$'}{STUB_EXIT_SWEEP:-${'$'}code}"
            fi
            if [ -n "${'$'}hold" ]; then
              echo "${'$'}${'$'}" > "${'$'}STUB_STARTED"
              exec sleep 60
            fi
            exit "${'$'}code"
            """,
        )
        stub(
            tmp.resolve("path/timeout"),
            """
            echo "timeout ${'$'}*" >> "${'$'}STUB_CALLS"
            shift 5
            exec "${'$'}@"
            """,
        )
    }

    @AfterTest
    fun `end every process the test started and remove the temporary directory`() {
        processes.forEach { process ->
            process.descendants().forEach { it.destroyForcibly() }
            process.destroyForcibly()
        }
        tmp.toFile().deleteRecursively()
    }

    private fun stub(file: Path, body: String) {
        Files.createDirectories(file.parent)
        file.writeText("#!/bin/bash\n" + body.trimIndent() + "\n")
        file.toFile().setExecutable(true)
    }

    private class Started(val process: Process, val out: Path, val err: Path) {
        fun text() = if (out.exists()) out.readText() else ""
        fun errors() = if (err.exists()) err.readText() else ""
    }

    private var launched = 0

    private fun start(vararg args: String, env: Map<String, String> = emptyMap()): Started {
        launched += 1
        val out = tmp.resolve("out-$launched.txt")
        val err = tmp.resolve("err-$launched.txt")
        val process = ProcessBuilder("bash", app.resolve("anubis-due").toString(), *args)
            .redirectOutput(out.toFile()).redirectError(err.toFile()).apply {
                environment().apply {
                    put("PATH", "${tmp.resolve("path")}:${System.getenv("PATH")}")
                    put("ANUBIS_DUE_LOCK", lock.toString())
                    put("ANUBIS_DUE_TICK", "0.1")
                    put("STUB_CALLS", calls.toString())
                    put("STUB_STARTED", started.toString())
                    putAll(env)
                }
            }.start()
        processes += process
        return Started(process, out, err)
    }

    private fun finish(started: Started): Int {
        assertTrue(started.process.waitFor(20, TimeUnit.SECONDS), "did not finish: ${started.text()}")
        return started.process.exitValue()
    }

    private fun once(vararg args: String, env: Map<String, String> = emptyMap()): Pair<Int, String> {
        val run = start("once", *args, env = env)
        return finish(run) to run.text()
    }

    private fun await(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
        while (!condition()) {
            assertTrue(System.nanoTime() < deadline, "timed out waiting for $what")
            Thread.sleep(50)
        }
    }

    private fun callLines() = if (calls.exists()) calls.readLines() else emptyList()

    private fun headers(text: String) = text.lines().filter { it.startsWith("=== ") && " anubis run --due" in it }

    /** The loop's lines that are headers or exit lines, the stamps cut off: what ran, in which order, and how it ended. */
    private fun log(text: String) = text.lines().filter { it.startsWith("=== ") && "started" !in it }
        .map { it.replace(Regex("^=== $stamp "), "=== ") }

    private val stamp = "\\d{4}-\\d\\d-\\d\\dT\\d\\d:\\d\\d:\\d\\dZ"

    @Test
    fun `once prints the header and the exit code and runs the launcher under the time limit`() {
        val (code, text) = once()
        assertEquals(0, code, text)
        val lines = text.lines()
        assertTrue(Regex("=== $stamp anubis run --due ${settings()}").matches(lines[0]), text)
        assertEquals("the run's output", lines[1])
        assertEquals("=== exit 0", lines[2])
        assertEquals(
            listOf("timeout -s TERM -k 30 3000 $app/bin/anubis run --due ${settings()}", "anubis run --due ${settings()}"),
            callLines(),
        )
        assertFalse(lock.exists(), "the lock is given back")
    }

    @Test
    fun `the tick and the time limit are positive numbers, decimals allowed, and anything else is refused before anything runs`() {
        listOf(
            "ANUBIS_DUE_TICK" to "0", "ANUBIS_DUE_TICK" to "0.0", "ANUBIS_DUE_TICK" to "soon",
            "ANUBIS_DUE_TICK" to "-1", "ANUBIS_DUE_TICK" to "1e3", "ANUBIS_DUE_TICK" to ".5", "ANUBIS_DUE_TICK" to "5.",
            "ANUBIS_DUE_TICK" to "1.2.3",
            "ANUBIS_DUE_TICK" to "1234567890", "ANUBIS_DUE_TICK" to "0.1234567890",
            "ANUBIS_DUE_MAX_SECONDS" to "0", "ANUBIS_DUE_MAX_SECONDS" to "0.00", "ANUBIS_DUE_MAX_SECONDS" to "1h",
            "ANUBIS_DUE_MAX_SECONDS" to "-5", "ANUBIS_DUE_MAX_SECONDS" to "1234567890",
        ).forEach { (name, value) ->
            val loop = start(env = mapOf(name to value))
            assertEquals(64, finish(loop), "$name=$value")
            assertEquals("anubis-due: $name must be a positive number of seconds\n", loop.errors(), "$name=$value")
            assertEquals("", loop.text())
        }
        // The time limit also guards a single run; the tick does not matter to it.
        val single = start("once", env = mapOf("ANUBIS_DUE_MAX_SECONDS" to "0"))
        assertEquals(64, finish(single))
        assertEquals("anubis-due: ANUBIS_DUE_MAX_SECONDS must be a positive number of seconds\n", single.errors())
        assertEquals(0, once(env = mapOf("ANUBIS_DUE_TICK" to "nonsense")).first)
        listOf("1", "0.5", "0.1", "30", "000.100", "123456789.123456789").forEach {
            assertEquals(0, once(env = mapOf("ANUBIS_DUE_MAX_SECONDS" to it)).first, it)
        }
        assertEquals(emptyList(), callLines().filter { it == "anubis run --due ${settings()}" }.drop(7), "only the accepted runs ran")
    }

    @Test
    fun `the time limit is a setting`() {
        once(env = mapOf("ANUBIS_DUE_MAX_SECONDS" to "7"))
        assertEquals("timeout -s TERM -k 30 7 $app/bin/anubis run --due ${settings()}", callLines().first())
    }

    @Test
    fun `arguments go to the run and its exit code is the exit code`() {
        val (code, text) = once("--no-report-to-toadie", "--pack", "docs.v1", env = mapOf("STUB_EXIT" to "3"))
        assertEquals(3, code, text)
        assertTrue(Regex("=== $stamp anubis run --due ${settings()} --no-report-to-toadie --pack docs.v1").containsMatchIn(text), text)
        assertTrue(text.trimEnd().endsWith("=== exit 3"), text)
        assertEquals("anubis run --due ${settings()} --no-report-to-toadie --pack docs.v1", callLines().last())
        assertFalse(lock.exists())
    }

    @Test
    fun `a run that holds the lock keeps a second one out, with exit 75 and no run`() {
        val holder = ProcessHandle.current().pid()
        lock.writeText("$holder\n")
        val (code, text) = once()
        assertEquals(75, code, text)
        assertTrue(Regex("=== $stamp skipped: run $holder is still going").containsMatchIn(text), text)
        assertEquals(emptyList(), callLines())
        assertEquals("$holder", lock.readText().trim(), "the holder's lock is left alone")
        assertEquals(listOf("due.lock"), tmp.toFile().list()!!.filter { it.startsWith("due.lock") }, "no file of the taker's is left")
    }

    @Test
    fun `a lock whose process is gone is taken over`() {
        val gone = ProcessBuilder("true").start()
        gone.waitFor()
        lock.writeText("${gone.pid()}\n")
        val (code, text) = once()
        assertEquals(0, code, text)
        assertEquals(2, callLines().size)
        assertFalse(lock.exists(), "the taken-over lock is given back")
        assertEquals(emptyList(), tmp.toFile().list()!!.filter { it.startsWith("due.lock") }, "nothing of the takeover is left")
    }

    @Test
    fun `a lock with no pid in it, or a leftover of the old directory kind, is no owner and is taken over`() {
        lock.writeText("")
        assertEquals(0, once().first)
        lock.writeText("not a pid\n")
        assertEquals(0, once().first)
        Files.createDirectories(lock)
        lock.resolve("pid").writeText("${ProcessHandle.current().pid()}\n")
        val (code, text) = once()
        assertEquals(0, code, text)
        assertEquals(6, callLines().size)
        assertFalse(lock.exists())
        assertEquals(emptyList(), tmp.toFile().list()!!.filter { it.startsWith("due.lock") }, "nothing of the takeovers is left")
    }

    @Test
    fun `the lock never exists without its owner's pid in it`() {
        val run = start("once", env = mapOf("STUB_HOLD" to "1"))
        await("the lock") { lock.exists() }
        assertEquals("${run.process.pid()}", lock.readText().trim())
    }

    @Test
    fun `of many runs started at once on a free lock exactly one runs, and the others are skipped`() {
        val runs = List(8) { start("once", env = mapOf("STUB_HOLD" to "1")) }
        val skipped = runs.filter { it.process.waitFor(20, TimeUnit.SECONDS) && it.process.exitValue() == 75 }
        assertEquals(7, skipped.size, runs.map { it.text() }.toString())
        val holder = runs.single { it.process.isAlive }
        assertEquals("${holder.process.pid()}", lock.readText().trim())
        assertEquals(1, callLines().count { it.startsWith("timeout ") })
        holder.process.destroy()
        assertEquals(143, finish(holder))
        assertFalse(lock.exists())
        assertEquals(emptyList(), tmp.toFile().list()!!.filter { it.startsWith("due.lock") }, "no file of a taker's is left")
    }

    @Test
    fun `the loop waits for the first delay, runs, and runs again an interval later`() {
        val loop = start(env = mapOf("ANUBIS_DUE_FIRST_DELAY" to "3", "ANUBIS_DUE_INTERVAL" to "2"))
        await("the banner") { loop.text().contains("anubis-due started: the first run in 3s, then every 2s") }
        Thread.sleep(1000)
        assertEquals(emptyList(), callLines(), "nothing runs before the first delay")
        // Two rounds of a due run and its sweep.
        await("the second round to end") { loop.text().lines().count { it == "=== exit 0" } >= 4 }
        assertEquals(2, headers(loop.text()).take(2).size)
        assertTrue(callLines().count { it.startsWith("timeout ") } >= 4, callLines().toString())
    }

    @Test
    fun `every run of the loop adds the known pairs older than the setting's days, and a run by hand only what it is given`() {
        val loop = start(env = mapOf("ANUBIS_DUE_FIRST_DELAY" to "0", "ANUBIS_DUE_INTERVAL" to "1"))
        await("a run") { loop.text().lines().any { it == "=== exit 0" } }
        assertTrue(Regex("=== $stamp anubis run --due ${settings(1)} --known-older-than 7").containsMatchIn(loop.text()), loop.text())
        assertEquals("timeout -s TERM -k 30 3000 $app/bin/anubis run --due ${settings(1)} --known-older-than 7", callLines().first())
        assertEquals("anubis run --due ${settings(1)} --known-older-than 7", callLines()[1])
        loop.process.destroy()
        assertEquals(0, finish(loop))

        // The days are a setting, 0 meaning every known pair every run; leading zeros are no octal (012 is 12, not 10).
        listOf("0" to "0", "30" to "30", "012" to "12").forEach { (given, passed) ->
            val tuned = start(env = mapOf("ANUBIS_DUE_FIRST_DELAY" to "0", "ANUBIS_DUE_KNOWN_DAYS" to given))
            await("a run with $given days") { callLines().any { it == "anubis run --due ${settings()} --known-older-than $passed" } }
            tuned.process.destroy()
            assertEquals(0, finish(tuned))
        }

        // `once` is the user's run: no flag of the loop's, and a setting only the loop reads is not looked at.
        val before = callLines().size
        val (code, text) = once(env = mapOf("ANUBIS_DUE_KNOWN_DAYS" to "soon"))
        assertEquals(0, code, text)
        assertEquals(listOf("anubis run --due ${settings()}"), callLines().drop(before).filterNot { it.startsWith("timeout ") })
        val (_, withArgs) = once("--known-older-than", "3")
        assertTrue(Regex("=== $stamp anubis run --due ${settings()} --known-older-than 3").containsMatchIn(withArgs), withArgs)
    }

    private val sweepArgs = "run --all --since-last 24"

    /** What the loop tells every due run to record with its attempt: the sweep setting and the interval (V6). */
    private fun settings(interval: Int = 3600) = "--sweep-hours 24 --interval-seconds $interval"

    private fun dueArgs(interval: Int = 3600) = "run --due ${settings(interval)} --known-older-than 7"

    @Test
    fun `after each due run the loop runs the daily sweep under the same lock, with its own header, time limit and exit line`() {
        val loop = start(
            env = mapOf(
                "ANUBIS_DUE_FIRST_DELAY" to "0", "ANUBIS_DUE_INTERVAL" to "100", "ANUBIS_DUE_MAX_SECONDS" to "7", "STUB_EXIT_SWEEP" to "1",
            ),
        )
        await("both runs to end") { loop.text().lines().count { it.startsWith("=== exit") } >= 2 }
        loop.process.destroy()
        assertEquals(0, finish(loop))
        val text = loop.text()
        assertEquals(
            listOf(
                "=== anubis run --due ${settings(100)} --known-older-than 7", "=== exit 0",
                "=== anubis $sweepArgs", "=== exit 1",
            ),
            log(text).take(4),
            text,
        )
        // The run's output sits between its header and its exit line, and each run is a launch of its own under the time limit.
        assertEquals(
            listOf(
                "timeout -s TERM -k 30 7 $app/bin/anubis ${dueArgs(100)}", "anubis ${dueArgs(100)}",
                "timeout -s TERM -k 30 7 $app/bin/anubis $sweepArgs", "anubis $sweepArgs",
            ),
            callLines(),
        )
        assertEquals(2, text.lines().count { it == "the run's output" })
        assertFalse(lock.exists(), "the lock is given back")
    }

    @Test
    fun `the sweep takes the lock the due run takes, so a holder keeps both out`() {
        val holder = ProcessHandle.current().pid()
        lock.writeText("$holder\n")
        val loop = start(env = mapOf("ANUBIS_DUE_FIRST_DELAY" to "0", "ANUBIS_DUE_INTERVAL" to "100"))
        await("both runs to be skipped") { loop.text().lines().count { it.contains("skipped: run $holder is still going") } >= 2 }
        loop.process.destroy()
        assertEquals(0, finish(loop))
        assertEquals(emptyList(), callLines())
        assertEquals("$holder", lock.readText().trim(), "the holder's lock is left alone")
    }

    @Test
    fun `neither run's exit code stops the other or the loop, a time limit included`() {
        val loop = start(
            env = mapOf(
                "ANUBIS_DUE_FIRST_DELAY" to "0", "ANUBIS_DUE_INTERVAL" to "1", "STUB_EXIT" to "1", "STUB_EXIT_SWEEP" to "124",
            ),
        )
        await("two rounds") { loop.text().lines().count { it == "=== exit 124" } >= 2 }
        assertTrue(loop.process.isAlive, "the loop is still going")
        // The sweep ran after a due run that failed, and the due run after a sweep that was stopped.
        assertEquals(
            listOf("=== exit 1", "=== exit 124", "=== exit 1", "=== exit 124"),
            log(loop.text()).filter { it.startsWith("=== exit") }.take(4),
        )
    }

    @Test
    fun `ANUBIS_SWEEP_HOURS sets the hours the CLI is asked for, leading zeros are no octal, and off runs no sweep`() {
        listOf("1" to "1", "6" to "6", "012" to "12", "000000009" to "9").forEach { (given, passed) ->
            val tuned = start(env = mapOf("ANUBIS_DUE_FIRST_DELAY" to "0", "ANUBIS_SWEEP_HOURS" to given))
            await("a sweep with $given hours") { callLines().any { it == "anubis run --all --since-last $passed" } }
            tuned.process.destroy()
            assertEquals(0, finish(tuned))
        }

        val before = callLines().size
        val off = start(env = mapOf("ANUBIS_DUE_FIRST_DELAY" to "0", "ANUBIS_DUE_INTERVAL" to "1", "ANUBIS_SWEEP_HOURS" to "off"))
        await("two due runs") { off.text().lines().count { it == "=== exit 0" } >= 2 }
        off.process.destroy()
        assertEquals(0, finish(off))
        assertEquals(emptyList(), callLines().drop(before).filter { "--all" in it }, "off runs no sweep")
        assertEquals(emptyList(), headers(off.text()).filter { "--all" in it })
        assertTrue(callLines().drop(before).isNotEmpty(), "the due runs went on")
    }

    @Test
    fun `a run by hand never sweeps, tells the run the settings to record, and refuses a wrong one before anything runs`() {
        val (code, text) = once(env = mapOf("ANUBIS_SWEEP_HOURS" to "off", "ANUBIS_DUE_INTERVAL" to "10800"))
        assertEquals(0, code, text)
        val byHand = listOf("anubis run --due --sweep-hours off --interval-seconds 10800")
        assertEquals(byHand, callLines().filterNot { it.startsWith("timeout ") })

        val (soon, soonText) = once(env = mapOf("ANUBIS_SWEEP_HOURS" to "soon"))
        assertEquals(64, soon, soonText)
        val (never, neverText) = once(env = mapOf("ANUBIS_DUE_INTERVAL" to "often"))
        assertEquals(64, never, neverText)
        assertEquals(1, callLines().filterNot { it.startsWith("timeout ") }.size, "the refused runs ran nothing")
    }

    @Test
    fun `an interval of zero is told as one second, and a setting of the caller's own arguments wins`() {
        val (_, zero) = once(env = mapOf("ANUBIS_DUE_INTERVAL" to "0"))
        assertTrue(Regex("(?m)=== $stamp anubis run --due --sweep-hours 24 --interval-seconds 1$").containsMatchIn(zero), zero)
        once("--interval-seconds", "5")
        assertEquals("anubis run --due --sweep-hours 24 --interval-seconds 3600 --interval-seconds 5", callLines().last())
    }

    @Test
    fun `the sweep's hours are off or a whole number of at least one, and anything else is refused before anything runs`() {
        listOf("soon", "0", "000", "-1", "1.5", "24h", "1234567890", "OFF").forEach { value ->
            val loop = start(env = mapOf("ANUBIS_SWEEP_HOURS" to value))
            assertEquals(64, finish(loop), value)
            assertEquals("anubis-due: ANUBIS_SWEEP_HOURS must be off or a whole number of hours, at least 1\n", loop.errors(), value)
            assertEquals("", loop.text(), value)
        }
        assertEquals(emptyList(), callLines())
    }

    @Test
    fun `a stopped loop ends a sweep in progress, gives the lock back, says so and exits 0`() {
        val loop = start(env = mapOf("ANUBIS_DUE_FIRST_DELAY" to "0", "STUB_HOLD_SWEEP" to "1"))
        await("the sweep to start") { started.exists() && started.readText().isNotBlank() }
        val sweepPid = started.readText().trim().toLong()
        assertTrue(lock.exists())
        assertEquals(listOf("=== anubis ${dueArgs()}", "=== exit 0", "=== anubis $sweepArgs"), log(loop.text()))
        loop.process.destroy()
        assertEquals(0, finish(loop), loop.text())
        assertTrue(loop.text().trimEnd().endsWith("stopped"), loop.text())
        assertFalse(lock.exists(), "the lock is given back")
        await("the sweep to end") { ProcessHandle.of(sweepPid).map { !it.isAlive }.orElse(true) }
    }

    @Test
    fun `a number of days that is not a whole number is refused before anything runs`() {
        listOf("week", "-1", "7.5", "1d", "1234567890").forEach { value ->
            val loop = start(env = mapOf("ANUBIS_DUE_KNOWN_DAYS" to value))
            assertEquals(64, finish(loop), value)
            assertEquals("anubis-due: ANUBIS_DUE_KNOWN_DAYS must be a whole number of days\n", loop.errors(), value)
            assertEquals("", loop.text(), value)
        }
        assertEquals(emptyList(), callLines())
    }

    @Test
    fun `a run the ceiling ends is logged and the loop goes on`() {
        val loop = start(env = mapOf("ANUBIS_DUE_FIRST_DELAY" to "0", "ANUBIS_DUE_INTERVAL" to "1", "STUB_EXIT" to "124"))
        await("two ended runs") { loop.text().lines().count { it == "=== exit 124" } >= 2 }
        assertTrue(loop.process.isAlive, "the loop is still going")
    }

    @Test
    fun `a stopped loop ends its run, gives the lock back, says so and exits 0`() {
        val loop = start(env = mapOf("ANUBIS_DUE_FIRST_DELAY" to "0", "STUB_HOLD" to "1"))
        await("the run to start") { started.exists() && started.readText().isNotBlank() }
        val runPid = started.readText().trim().toLong()
        assertTrue(lock.exists())
        loop.process.destroy()
        assertEquals(0, finish(loop), loop.text())
        assertTrue(loop.text().trimEnd().endsWith("stopped"), loop.text())
        assertFalse(lock.exists(), "the lock is given back")
        await("the run to end") { ProcessHandle.of(runPid).map { !it.isAlive }.orElse(true) }
    }

    @Test
    fun `a stopped loop between runs says so and exits 0`() {
        val loop = start(env = mapOf("ANUBIS_DUE_FIRST_DELAY" to "100"))
        await("the banner") { loop.text().contains("anubis-due started") }
        loop.process.destroy()
        assertEquals(0, finish(loop), loop.text())
        assertTrue(loop.text().trimEnd().endsWith("stopped"), loop.text())
        assertEquals(emptyList(), callLines())
    }

    @Test
    fun `a stopped single run ends the run, gives the lock back and exits 143`() {
        val run = start("once", env = mapOf("STUB_HOLD" to "1"))
        await("the run to start") { started.exists() && started.readText().isNotBlank() }
        val runPid = started.readText().trim().toLong()
        run.process.destroy()
        assertEquals(143, finish(run), run.text())
        assertTrue(run.text().trimEnd().endsWith("stopped"), run.text())
        assertFalse(lock.exists())
        await("the run to end") { ProcessHandle.of(runPid).map { !it.isAlive }.orElse(true) }
    }

    @Test
    fun `a setting that is not a whole number of seconds is refused before anything runs`() {
        listOf(
            "ANUBIS_DUE_FIRST_DELAY" to "soon",
            "ANUBIS_DUE_INTERVAL" to "1h",
            "ANUBIS_DUE_FIRST_DELAY" to "1234567890",
        ).forEach { (name, value) ->
            val loop = start(env = mapOf(name to value))
            assertEquals(64, finish(loop), "$name=$value")
            assertEquals("anubis-due: $name must be a whole number of seconds\n", loop.errors())
            assertEquals("", loop.text())
        }
        assertEquals(emptyList(), callLines())
    }

    @Test
    fun `an unknown argument is a usage error`() {
        val run = start("now")
        assertEquals(64, finish(run))
        assertEquals("usage: anubis-due [once [ARGS...]]\n", run.errors())
        assertEquals(emptyList(), callLines())
    }
}
