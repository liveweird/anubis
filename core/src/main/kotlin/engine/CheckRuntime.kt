package ch.nokillswit.anubis.engine

import ch.nokillswit.anubis.model.Check
import ch.nokillswit.anubis.model.CheckContext
import ch.nokillswit.anubis.model.CheckOutcome
import ch.nokillswit.anubis.model.CheckResult
import java.time.Duration
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ThreadFactory
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger

/**
 * Runs checks (DESIGN.md §4.2, component 4) with bounded parallelism and a time-out per check. Anything that stops a check
 * from measuring — a time-out, an exception, an outcome with an error — becomes a [CheckResult] whose outcome carries the
 * error, which the evaluator turns into `ERROR`, never `FAIL`.
 *
 * Each check runs on its own daemon thread, and the time-out counts from the moment it starts, not from when it was queued.
 * A timed-out check is interrupted; one that ignores the interrupt is abandoned on its daemon thread, so it never holds the
 * process open. Such a check keeps running beside the slot that replaced it, so in a long-lived process (the hourly `--due`
 * poll, M1-5) more threads than [parallelism] can be busy; a check must honour interrupts.
 */
class CheckRuntime(
    private val timeout: Duration,
    private val parallelism: Int = DEFAULT_PARALLELISM,
    private val nanoTime: () -> Long = System::nanoTime,
) {
    init {
        require(timeout >= MIN_TIMEOUT && timeout <= MAX_TIMEOUT) { "a check time-out is between 1 ms and 1 day" }
        require(parallelism >= 1) { "parallelism must be at least 1" }
    }

    /** Runs [checks] against [context]; the results are in the order of [checks]. */
    fun runAll(context: CheckContext, checks: List<Check>): List<CheckResult> {
        val slots = Executors.newFixedThreadPool(parallelism.coerceAtMost(checks.size.coerceAtLeast(1)), daemonThreads("anubis-slot"))
        val runners = Executors.newCachedThreadPool(daemonThreads("anubis-check"))
        try {
            val futures = checks.map { check -> slots.submit<CheckResult> { runOne(runners, context, check) } }
            return futures.map { it.get() }
        } finally {
            slots.shutdownNow()
            runners.shutdownNow()
        }
    }

    private fun runOne(runners: ExecutorService, context: CheckContext, check: Check): CheckResult {
        val start = nanoTime()
        // runCatching on purpose: whatever a check throws (a StackOverflowError included) is that check's ERROR, never the run's.
        val future = runners.submit<CheckOutcome> { runCatching { check.run(context) }.getOrElse { CheckOutcome.failed(describe(it)) } }
        val outcome = try {
            future.get(timeout.toMillis(), TimeUnit.MILLISECONDS)
        } catch (_: TimeoutException) {
            future.cancel(true)
            CheckOutcome.failed("timed out after ${timeout.toMillis()} ms")
        }
        return CheckResult(check.id, outcome, TimeUnit.NANOSECONDS.toMillis(nanoTime() - start))
    }

    private fun describe(error: Throwable): String {
        val message = error.message.orEmpty().lineSequence().map(String::trim).firstOrNull(String::isNotEmpty)
        return if (message == null) "failed: ${error.javaClass.name}" else "failed: ${error.javaClass.simpleName}: $message"
    }

    companion object {
        const val DEFAULT_PARALLELISM = 4
        private val MIN_TIMEOUT: Duration = Duration.ofMillis(1)
        private val MAX_TIMEOUT: Duration = Duration.ofDays(1)
        val DEFAULT_TIMEOUT: Duration = Duration.ofMinutes(10)
    }
}

/** A thread factory whose threads are daemons named `<prefix>-1`, `<prefix>-2`, …: work abandoned on one never holds the process open. */
internal fun daemonThreads(prefix: String): ThreadFactory {
    val counter = AtomicInteger()
    return ThreadFactory { task -> Thread(task, "$prefix-${counter.incrementAndGet()}").apply { isDaemon = true } }
}
