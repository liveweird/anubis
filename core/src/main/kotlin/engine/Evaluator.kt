package ch.nokillswit.anubis.engine

import ch.nokillswit.anubis.model.CheckId
import ch.nokillswit.anubis.model.CheckResult
import ch.nokillswit.anubis.model.Pack
import ch.nokillswit.anubis.model.PackResult
import ch.nokillswit.anubis.model.RepoRef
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
     * is `NOT_APPLICABLE`, without a score.
     */
    fun evaluate(repo: RepoRef, pack: Pack, results: List<CheckResult>, notApplicable: Map<CheckId, String> = emptyMap()): PackResult {
        val byCheck = results.associateBy { it.check }
        val missing = pack.checks.filterNot { it in byCheck || it in notApplicable }
        require(missing.isEmpty()) { "no result for the checks of pack ${pack.id}: ${missing.joinToString()}" }
        val thresholds = pack.thresholds.map { threshold ->
            val reason = notApplicable[threshold.measurement.check]
            if (reason != null) {
                ThresholdResult(threshold, value = null, notApplicable = reason)
            } else {
                ThresholdResult(threshold, byCheck.getValue(threshold.measurement.check).measurement(threshold.measurement.name)?.value)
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
}
