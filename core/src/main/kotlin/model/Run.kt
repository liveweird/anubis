package ch.nokillswit.anubis.model

import java.time.Instant

/**
 * The verdict per (pack, repo) (DESIGN.md C6), the one Toadie receives. A threshold that breaks makes it [FAIL]; a threshold
 * that could not be measured (its check failed, or it yielded no such measurement) makes it [ERROR] — unless another threshold
 * broke: a known failure is reported as [FAIL] even when part of the pack could not run. A threshold of a check that does not
 * apply to the repo (`appliesTo`) counts for nothing; a pack none of whose thresholds applies is [NOT_APPLICABLE], which
 * Toadie receives too (`conformance/v1` 6.9, A-CR-1) and shows as the status of that name.
 */
enum class Verdict { PASS, FAIL, ERROR, NOT_APPLICABLE }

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
enum class ThresholdOutcome { HOLDS, BREAKS, UNMEASURED, NOT_APPLICABLE }

/**
 * One threshold of a pack against one repo: the [value] it saw, or `null` when it could not be measured. [notApplicable] says
 * why the threshold's check does not apply to the repo (then there is no value, and the threshold counts for nothing). [limit]
 * is the bound the value is judged against: the pack's own for `min` and `max`, and for a ratchet the baseline made into a bound,
 * or `null` when the ratchet has no baseline yet (it holds). [unreadable] says why the baselines could not be read: the ratchet
 * is then unmeasured.
 */
data class ThresholdResult(
    val threshold: Threshold,
    val value: Double?,
    val notApplicable: String? = null,
    val limit: Bound.Fixed? = threshold.bound as? Bound.Fixed,
    val unreadable: String? = null,
) {
    init {
        require(notApplicable == null || value == null) { "a threshold that does not apply has no value" }
    }

    /** How far the value is inside the limit ([Bound.Fixed.margin]); `null` when unmeasured, not applicable or without a limit. */
    val margin: Double? get() = value?.let { limit?.margin(it) }

    /** The accepted baseline a ratchet was judged against; `null` for a bound of the pack's and for a ratchet without one. */
    val baseline: Double? get() = if (threshold.bound is Bound.Ratchet) limit?.limit else null

    val outcome: ThresholdOutcome
        get() = when {
            notApplicable != null -> ThresholdOutcome.NOT_APPLICABLE
            value == null || unreadable != null -> ThresholdOutcome.UNMEASURED
            else -> margin.let { if (it != null && it < 0) ThresholdOutcome.BREAKS else ThresholdOutcome.HOLDS }
        }
}

/**
 * The result per (pack, repo): the [verdict], the [score] and every threshold with its margin. The score (C7) is a convenience,
 * never the source of truth: the share of the thresholds that apply which hold, 0–100, rounded down; `null` when none applies.
 * [checks] are the results of the checks that apply; [notApplicable] says why each of the others does not. [commit] is the commit
 * of the snapshot the repo's files were read at, when the run opened it (a git snapshot has one); `null` when the run never
 * needed the repo's files, or read a plain directory.
 */
data class PackResult(
    val repo: RepoRef,
    val pack: PackId,
    val verdict: Verdict,
    val score: Int?,
    val thresholds: List<ThresholdResult>,
    val checks: List<CheckResult>,
    val notApplicable: Map<CheckId, String> = emptyMap(),
    val commit: String? = null,
)

/** One execution of one or more packs over one or more repos (DESIGN.md C8); it produces one report. */
data class Run(
    val id: RunId,
    val anubisVersion: String,
    val startedAt: Instant,
    val finishedAt: Instant,
    val results: List<PackResult>,
)
