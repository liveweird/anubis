package ch.nokillswit.anubis.model

import java.time.Instant

/**
 * The verdict per (pack, repo) (DESIGN.md C6), the one Toadie receives. A threshold that breaks makes it [FAIL]; a threshold
 * that could not be measured (its check failed, or it yielded no such measurement) makes it [ERROR] — unless another threshold
 * broke: a known failure is reported as [FAIL] even when part of the pack could not run.
 */
enum class Verdict { PASS, FAIL, ERROR }

/** The id of a run (C8): it becomes the `runId` of every 6.9 request the run makes, so it follows that grammar. */
@JvmInline
value class RunId(val value: String) {
    init {
        require(value.length in 1..MAX_LENGTH && value.all { it in '!'..'~' }) { "a run id is 1–128 printable ASCII characters, no space" }
    }

    override fun toString(): String = value

    private companion object {
        const val MAX_LENGTH = 128
    }
}

/** One check's run against one repo, as the runtime saw it. */
data class CheckResult(val check: CheckId, val outcome: CheckOutcome, val durationMs: Long) {
    val failed: Boolean get() = outcome.error != null

    /** The measurement called [name], or `null` when the check failed or did not yield it. */
    fun measurement(name: String): Measurement? = if (failed) null else outcome.measurements.firstOrNull { it.name == name }
}

/** How one threshold came out. */
enum class ThresholdOutcome { HOLDS, BREAKS, UNMEASURED }

/** One threshold of a pack against one repo: the [value] it saw, or `null` when it could not be measured. */
data class ThresholdResult(val threshold: Threshold, val value: Double?) {
    /** How far the value is inside the bound ([Bound.margin]); `null` when unmeasured. */
    val margin: Double? get() = value?.let(threshold.bound::margin)

    val outcome: ThresholdOutcome
        get() = when (val m = margin) {
            null -> ThresholdOutcome.UNMEASURED
            else -> if (m >= 0) ThresholdOutcome.HOLDS else ThresholdOutcome.BREAKS
        }
}

/**
 * The result per (pack, repo): the [verdict], the [score] and every threshold with its margin. The score (C7) is a convenience,
 * never the source of truth: the share of the pack's thresholds that hold, 0–100, rounded down.
 */
data class PackResult(
    val repo: RepoRef,
    val pack: PackId,
    val verdict: Verdict,
    val score: Int,
    val thresholds: List<ThresholdResult>,
    val checks: List<CheckResult>,
)

/** One execution of one or more packs over one or more repos (DESIGN.md C8); it produces one report. */
data class Run(
    val id: RunId,
    val anubisVersion: String,
    val startedAt: Instant,
    val finishedAt: Instant,
    val results: List<PackResult>,
)
