package ch.nokillswit.anubis.cli

import java.util.concurrent.TimeUnit
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * `ops/schedule/anubis-due`'s lock (M1-2b) and the takeover of a stale one (0.28.0): a guard, `$lock.takeover`, taken by a hard link of
 * the taker's own pid file, under which the lock is read and judged again. [hook] is the script's test seam: a command run once the
 * guard is held, with the lock's path, to hold a takeover open or to change the lock under it.
 */
class DueLockTakeoverTest : DueLoopBase() {
    /** A process that has ended: its pid is not a live one. */
    private fun deadPid(): Long = ProcessBuilder("true").start().also { it.waitFor() }.pid()

    private val guard = tmp.resolve("due.lock.takeover")

    /**
     * A hook for ANUBIS_DUE_TAKEOVER_HOOK: [body] runs as the guard's holder, with the lock's path as `$1` and the stage as `$2`
     * (`held`: the guard is held, the lock not looked at; `checked`: looked at, nothing removed or made). With a [stage] the body
     * runs at that stage only; with none it runs at both and tells them apart itself.
     */
    private fun hook(body: String, stage: String? = "held"): Map<String, String> {
        val file = tmp.resolve("hook.sh")
        stub(file, if (stage == null) body else "[ \"${'$'}2\" = $stage ] || exit 0\n$body")
        return mapOf("ANUBIS_DUE_TAKEOVER_HOOK" to file.toString())
    }

    @Test
    fun `a stale lock is taken over under a guard that holds the taker's pid and is given back with the lock made`() {
        val gone = deadPid()
        lock.writeText("$gone\n")
        val seen = tmp.resolve("seen.txt")
        val run = start(
            "once",
            env = hook("""echo "guard=${'$'}(cat "${'$'}1.takeover") lock=${'$'}(cat "${'$'}1")" > "${'$'}SEEN"""") +
                mapOf("SEEN" to seen.toString()),
        )
        assertEquals(0, finish(run), run.text())
        assertEquals("guard=${run.process.pid()} lock=$gone", seen.readText().trim(), "under the guard the stale lock is still there")
        assertEquals(2, callLines().size)
        assertEquals(emptyList(), leftovers(), "the guard, the lock and the taker's file are all gone")
    }

    @Test
    fun `a taker that finds a live takeover in progress skips with 75, runs nothing and leaves the guard and the lock alone`() {
        val gone = deadPid()
        val taker = ProcessHandle.current().pid()
        lock.writeText("$gone\n")
        guard.writeText("$taker\n")
        val (code, text) = once()
        assertEquals(75, code, text)
        assertTrue(Regex("=== $stamp skipped: run $taker is taking over a stale lock").containsMatchIn(text), text)
        assertEquals(emptyList(), callLines())
        assertEquals("$taker", guard.readText().trim(), "the live guard is not ours to remove")
        assertEquals("$gone", lock.readText().trim())
        assertEquals(listOf("due.lock", "due.lock.takeover"), leftovers(), "no file of the taker's is left")
    }

    @Test
    fun `a guard that is empty is no dead holder, it is tried again and never removed, and the taker is skipped`() {
        val gone = deadPid()
        lock.writeText("$gone\n")
        guard.writeText("")
        val (code, text) = once()
        assertEquals(75, code, text)
        assertTrue(Regex("=== $stamp skipped: another run is taking over a stale lock").containsMatchIn(text), text)
        assertEquals(emptyList(), callLines())
        assertTrue(guard.exists() && guard.readText().isEmpty(), "the empty guard is left as it was")
        assertEquals("$gone", lock.readText().trim())
        assertEquals(listOf("due.lock", "due.lock.takeover"), leftovers())
    }

    @Test
    fun `a lock that is absent under the guard is never removed, so a fresh run's lock that appears after the look is respected`() {
        val other = ProcessHandle.current().pid()
        lock.writeText("${deadPid()}\n")
        // The holder has finished (the lock is gone) when the look is made, and a fresh run makes its lock right after it.
        val fresh = "echo \"$other\" > \"${'$'}1.new\"; mv \"${'$'}1.new\" \"${'$'}1\""
        val body = "case \"${'$'}2\" in held) rm -f \"${'$'}1\";; checked) $fresh;; esac"
        val (code, text) = once(env = hook(body, stage = null))
        assertEquals(75, code, text)
        assertTrue(Regex("=== $stamp skipped: run $other is still going").containsMatchIn(text), text)
        assertEquals(emptyList(), callLines(), "no run, so no two at once")
        assertEquals("$other", lock.readText().trim(), "the fresh lock is intact")
        assertEquals(listOf("due.lock"), leftovers(), "the guard is given back")
    }

    @Test
    fun `a taker that cannot write its pid file says so and is skipped`() {
        val (code, text) = once(env = mapOf("ANUBIS_DUE_LOCK" to tmp.resolve("no-such-directory/due.lock").toString()))
        assertEquals(75, code, text)
        val cannot = "=== $stamp skipped: cannot write \\S+no-such-directory/due\\.lock\\.\\d+, so the lock cannot be taken"
        assertTrue(Regex(cannot).containsMatchIn(text), text)
        assertEquals(emptyList(), callLines())
    }

    @Test
    fun `a guard whose holder is gone, or holds no live process, is removed and the stale lock taken over`() {
        listOf("${deadPid()}\n", "not a pid\n").forEach { content ->
            lock.writeText("${deadPid()}\n")
            guard.writeText(content)
            val (code, text) = once()
            assertEquals(0, code, "guard [$content]: $text")
            assertEquals(emptyList(), leftovers(), "nothing of the takeover is left (guard [$content])")
        }
        assertEquals(4, callLines().size)
    }

    @Test
    fun `a lock that is not what the taker judged when it holds the guard is left alone, the guard is given back and the run is skipped`() {
        val gone = deadPid()
        val other = ProcessHandle.current().pid()
        lock.writeText("$gone\n")
        // Somebody (a run that is alive) made the lock again between the judgement and the guard.
        val (code, text) = once(env = hook("""echo "$other" > "${'$'}1.new"; mv "${'$'}1.new" "${'$'}1""""))
        assertEquals(75, code, text)
        assertTrue(Regex("=== $stamp skipped: run $other is still going").containsMatchIn(text), text)
        assertEquals(emptyList(), callLines())
        assertEquals("$other", lock.readText().trim(), "the new holder's lock is not removed")
        assertEquals(listOf("due.lock"), leftovers(), "the guard is given back")
    }

    @Test
    fun `a lock that another dead holder's has replaced is no lock the taker judged, and a lock that is gone is taken`() {
        lock.writeText("${deadPid()}\n")
        val (code, text) = once(env = hook("""echo "${deadPid()}" > "${'$'}1.new"; mv "${'$'}1.new" "${'$'}1""""))
        assertEquals(75, code, text)
        assertTrue(Regex("=== $stamp skipped: run \\d+ is still going").containsMatchIn(text), text)
        assertEquals(emptyList(), callLines())
        assertEquals(listOf("due.lock"), leftovers())

        lock.writeText("${deadPid()}\n")
        val (taken, takenText) = once(env = hook("""rm -f "${'$'}1""""))
        assertEquals(0, taken, takenText)
        assertEquals(2, callLines().size, "the holder had finished: the lock is made")
        assertEquals(emptyList(), leftovers())
    }

    @Test
    fun `while one taker holds a takeover open another is skipped, and the first then runs, so one stale lock gives exactly one run`() {
        val gone = deadPid()
        lock.writeText("$gone\n")
        val reached = tmp.resolve("hook-reached")
        val go = tmp.resolve("hook-go")
        val first = start(
            "once",
            env = hook("""touch "${'$'}REACHED"; while [ ! -e "${'$'}GO" ]; do sleep 0.05; done""") +
                mapOf("REACHED" to reached.toString(), "GO" to go.toString()),
        )
        await("the first taker to hold the guard") { reached.exists() }
        assertEquals("${first.process.pid()}", guard.readText().trim())

        val (code, text) = once()
        assertEquals(75, code, text)
        assertTrue(Regex("=== $stamp skipped: run ${first.process.pid()} is taking over a stale lock").containsMatchIn(text), text)
        assertEquals(emptyList(), callLines(), "the second taker ran nothing")

        go.writeText("go")
        assertEquals(0, finish(first), first.text())
        assertEquals(1, callLines().count { it.startsWith("timeout ") }, "one run in all")
        assertEquals(emptyList(), leftovers())
    }

    @Test
    fun `a taker that is stopped during a takeover gives the guard back, and leaves the stale lock for the next one`() {
        val gone = deadPid()
        lock.writeText("$gone\n")
        val reached = tmp.resolve("hook-reached")
        val go = tmp.resolve("hook-go")
        val taker = start(
            "once",
            env = hook("""touch "${'$'}REACHED"; while [ ! -e "${'$'}GO" ]; do sleep 0.05; done""") +
                mapOf("REACHED" to reached.toString(), "GO" to go.toString()),
        )
        await("the taker to hold the guard") { reached.exists() }
        taker.process.destroy()
        go.writeText("go") // bash handles the TERM once the hook it is waiting for ends
        assertEquals(143, finish(taker), taker.text())
        assertEquals(listOf("due.lock"), leftovers(), "the guard and the taker's file are gone, the stale lock is not ours")
        assertEquals("$gone", lock.readText().trim())
        assertEquals(emptyList(), callLines())
    }

    @Test
    fun `of many runs started at once on a stale lock exactly one runs, and the others are skipped`() {
        lock.writeText("${deadPid()}\n")
        val runs = List(8) { start("once", env = mapOf("STUB_HOLD" to "1")) }
        val skipped = runs.filter { it.process.waitFor(20, TimeUnit.SECONDS) && it.process.exitValue() == 75 }
        assertEquals(7, skipped.size, runs.map { it.text() }.toString())
        val holder = runs.single { it.process.isAlive }
        assertEquals("${holder.process.pid()}", lock.readText().trim())
        assertEquals(1, callLines().count { it.startsWith("timeout ") }, "one run in all")
        assertFalse(guard.exists(), "the takeover is over")
        holder.process.destroy()
        assertEquals(143, finish(holder))
        assertEquals(emptyList(), leftovers())
    }

    @Test
    fun `a lock holding 0 or a number with a leading zero is no live process, whatever kill makes of it`() {
        listOf("0\n", "00\n", "-1\n", "${ProcessHandle.current().pid()}x\n").forEach { content ->
            lock.writeText(content)
            val (code, text) = once()
            assertEquals(0, code, "lock [$content]: $text")
        }
        assertEquals(8, callLines().size)
        assertEquals(emptyList(), leftovers())
    }
}
