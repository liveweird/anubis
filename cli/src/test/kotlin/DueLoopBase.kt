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
import kotlin.test.assertTrue

/**
 * What the tests of `ops/schedule/anubis-due`, the loop the runner container runs (M1-2b), share. Real bash and real processes,
 * offline: the script is copied next to a stub `bin/anubis`, a stub `timeout` and a stub `git` (first on PATH) record or answer, the
 * lock is in a temporary directory, and the loop looks at the clock every 0.1 s. Waits poll up to a deadline; nothing sleeps for a
 * guess, except to show that something did not happen yet.
 */
abstract class DueLoopBase {
    protected val tmp: Path = Files.createTempDirectory("anubis-due").toRealPath()
    protected val app = Files.createDirectories(tmp.resolve("app"))
    protected val lock = tmp.resolve("due.lock")
    protected val calls = tmp.resolve("calls.txt")
    protected val started = tmp.resolve("started.txt")
    protected val processes = mutableListOf<Process>()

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
        // The git the loop asks for its version: a stub, so that what the Mac has does not decide a test. The floor is 2.43.0.
        stub(
            tmp.resolve("path/git"),
            """
            echo "${'$'}{STUB_GIT_VERSION-git version 2.43.0}"
            exit "${'$'}{STUB_GIT_EXIT:-0}"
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

    protected fun stub(file: Path, body: String) {
        Files.createDirectories(file.parent)
        file.writeText("#!/bin/bash\n" + body.trimIndent() + "\n")
        file.toFile().setExecutable(true)
    }

    protected class Started(val process: Process, val out: Path, val err: Path) {
        fun text() = if (out.exists()) out.readText() else ""
        fun errors() = if (err.exists()) err.readText() else ""
    }

    protected var launched = 0

    protected fun start(vararg args: String, env: Map<String, String> = emptyMap()): Started {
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

    protected fun finish(started: Started): Int {
        assertTrue(started.process.waitFor(20, TimeUnit.SECONDS), "did not finish: ${started.text()}")
        return started.process.exitValue()
    }

    protected fun once(vararg args: String, env: Map<String, String> = emptyMap()): Pair<Int, String> {
        val run = start("once", *args, env = env)
        return finish(run) to run.text()
    }

    protected fun await(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
        while (!condition()) {
            assertTrue(System.nanoTime() < deadline, "timed out waiting for $what")
            Thread.sleep(50)
        }
    }

    protected fun leftovers() = tmp.toFile().list()!!.filter { it.startsWith("due.lock") }.sorted()

    protected fun callLines() = if (calls.exists()) calls.readLines() else emptyList()

    protected fun headers(text: String) = text.lines().filter { it.startsWith("=== ") && " anubis run --due" in it }

    /** The loop's lines that are headers or exit lines, the stamps cut off: what ran, in which order, and how it ended. */
    protected fun log(text: String) = text.lines().filter { it.startsWith("=== ") && "started" !in it }
        .map { it.replace(Regex("^=== $stamp "), "=== ") }

    protected val stamp = "\\d{4}-\\d\\d-\\d\\dT\\d\\d:\\d\\d:\\d\\dZ"
}
