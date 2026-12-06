package ch.nokillswit.anubis.engine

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

    /** The result of [pack] for [repo], from the results of (at least) the pack's checks. */
    fun evaluate(repo: RepoRef, pack: Pack, results: List<CheckResult>): PackResult {
        val byCheck = results.associateBy { it.check }
        val missing = pack.checks.filterNot { it in byCheck }
        require(missing.isEmpty()) { "no result for the checks of pack ${pack.id}: ${missing.joinToString()}" }
        val thresholds = pack.thresholds.map { threshold ->
            ThresholdResult(threshold, byCheck.getValue(threshold.measurement.check).measurement(threshold.measurement.name)?.value)
        }
        val outcomes = thresholds.map { it.outcome }
        val verdict = when {
            ThresholdOutcome.BREAKS in outcomes -> Verdict.FAIL
            ThresholdOutcome.UNMEASURED in outcomes -> Verdict.ERROR
            else -> Verdict.PASS
        }
        // Rounded down, so only a pack whose every threshold holds scores 100.
        val score = FULL_SCORE * outcomes.count { it == ThresholdOutcome.HOLDS } / outcomes.size
        return PackResult(repo, pack.id, verdict, score, thresholds, pack.checks.map(byCheck::getValue))
    }
}
