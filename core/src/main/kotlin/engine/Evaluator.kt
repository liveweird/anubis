package ch.nokillswit.anubis.engine

import ch.nokillswit.anubis.model.BaselineKey
import ch.nokillswit.anubis.model.Baselines
import ch.nokillswit.anubis.model.Bound
import ch.nokillswit.anubis.model.CheckId
import ch.nokillswit.anubis.model.CheckResult
import ch.nokillswit.anubis.model.Measurement
import ch.nokillswit.anubis.model.Pack
import ch.nokillswit.anubis.model.PackResult
import ch.nokillswit.anubis.model.RepoRef
import ch.nokillswit.anubis.model.Threshold
import ch.nokillswit.anubis.model.ThresholdOutcome
import ch.nokillswit.anubis.model.ThresholdResult
import ch.nokillswit.anubis.model.Verdict

/**
 * Applies a pack's thresholds to the measurements (DESIGN.md §4.2, component 5). Deterministic: the same measurements always
 * give the same verdict and score, whoever measured them, an LLM included.
 */
object Evaluator {
    private const val FULL_SCORE = 100

    /**
     * The result of [pack] for [repo], from the results of the pack's checks that apply. [notApplicable] says why each of the
     * others does not (`appliesTo`): their thresholds are left out of the verdict and the score, and a pack with nothing left
     * is `NOT_APPLICABLE`, without a score. A ratchet threshold is judged against [baselines] (M2-2): with no baseline yet it
     * holds, and when the baselines could not be read it is unmeasured.
     */
    fun evaluate(
        repo: RepoRef,
        pack: Pack,
        results: List<CheckResult>,
        notApplicable: Map<CheckId, String> = emptyMap(),
        baselines: Baselines = Baselines.NONE,
    ): PackResult {
        val byCheck = results.associateBy { it.check }
        val missing = pack.checks.filterNot { it in byCheck || it in notApplicable }
        require(missing.isEmpty()) { "no result for the checks of pack ${pack.id}: ${missing.joinToString()}" }
        val thresholds = pack.thresholds.map { threshold ->
            val reason = notApplicable[threshold.measurement.check]
            if (reason != null) {
                ThresholdResult(threshold, value = null, notApplicable = reason)
            } else {
                val measured = byCheck.getValue(threshold.measurement.check).measurement(threshold.measurement.name)
                judge(threshold, measured, baselines, BaselineKey(repo.address, pack.id, threshold.measurement))
            }
        }
        val outcomes = thresholds.map { it.outcome }.filter { it != ThresholdOutcome.NOT_APPLICABLE }
        val verdict = when {
            outcomes.isEmpty() -> Verdict.NOT_APPLICABLE
            ThresholdOutcome.BREAKS in outcomes -> Verdict.FAIL
            ThresholdOutcome.UNMEASURED in outcomes -> Verdict.ERROR
            else -> Verdict.PASS
        }
        // Rounded down, so only a pack whose every threshold holds scores 100.
        val score = if (outcomes.isEmpty()) null else FULL_SCORE * outcomes.count { it == ThresholdOutcome.HOLDS } / outcomes.size
        val checks = pack.checks.filterNot { it in notApplicable }.map(byCheck::getValue)
        return PackResult(repo, pack.id, verdict, score, thresholds, checks, notApplicable)
    }

    /** One threshold against its measurement; a ratchet's limit is its baseline made into a bound, in the measurement's direction. */
    private fun judge(threshold: Threshold, measured: Measurement?, baselines: Baselines, key: BaselineKey): ThresholdResult {
        val bound = threshold.bound
        if (bound !is Bound.Ratchet) return ThresholdResult(threshold, measured?.value)
        return when (baselines) {
            is Baselines.Unreadable -> ThresholdResult(threshold, measured?.value, unreadable = baselines.reason)
            is Baselines.Known -> {
                val accepted = baselines.accepted[key]
                val limit = if (measured != null && accepted != null) bound.against(accepted, measured.direction) else null
                ThresholdResult(threshold, measured?.value, limit = limit)
            }
        }
    }
}
