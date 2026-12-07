package ch.nokillswit.anubis.report

import ch.nokillswit.anubis.model.CheckResult
import ch.nokillswit.anubis.model.PackResult
import ch.nokillswit.anubis.model.RepoRef
import ch.nokillswit.anubis.model.Run
import ch.nokillswit.anubis.model.ThresholdOutcome
import ch.nokillswit.anubis.model.ThresholdResult
import ch.nokillswit.anubis.model.Verdict
import ch.nokillswit.anubis.model.display
import ch.nokillswit.anubis.model.plain
import java.time.Duration

/**
 * The console report of a local run (DESIGN.md §4.2, component 7): per (repo, pack) the verdict and score, every threshold with
 * its value and margin, the checks that could not measure, and the first findings. Plain text, no colour: it is also what a
 * Claude Code session reads.
 */
object TextReport {
    /** Findings shown per check; the JSON report carries all of them. */
    const val FINDINGS_SHOWN = 5

    /** The characters of the assessed commit shown after the repo; the JSON report carries all of it. */
    const val COMMIT_SHOWN = 12

    /** A breaking value that rounds onto its bound is shown with 3 to 15 decimals, or exactly when even 15 hide it. */
    private const val EXACT_FROM = 3
    private const val MAX_DECIMALS = 15

    fun render(run: Run): String = buildString {
        val took = Duration.between(run.startedAt, run.finishedAt).toMillis()
        appendLine("anubis ${run.anubisVersion} · run ${run.id} · ${run.startedAt} · ${took} ms")
        run.results.forEach { result ->
            appendLine()
            renderPack(result)
        }
        appendLine()
        // NOT_APPLICABLE is shown only when a result has it: a run without `appliesTo` reads as it always did.
        val counted = Verdict.entries.filter { it != Verdict.NOT_APPLICABLE || run.results.any { r -> r.verdict == it } }
        val counts = counted.joinToString(" · ") { verdict -> "${run.results.count { it.verdict == verdict }} $verdict" }
        appendLine("${run.results.size} result(s): $counts")
    }

    /** One check tried on its own (`anubis try <check>`): every measurement it reported, its error, and all its findings. */
    fun renderCheck(repo: RepoRef, result: CheckResult): String = buildString {
        appendLine("${repo.name}  check ${result.check}  ${result.durationMs} ms")
        result.outcome.error?.let { appendLine("  could not measure: $it") }
        if (!result.failed) {
            result.outcome.measurements.forEach { appendLine("  ${it.name} = ${it.value.display()} ${it.unit}") }
        }
        result.outcome.findings.forEach { appendLine("  $it") }
        result.outcome.provenance?.let { appendLine("  measured by ${it.source} ${it.version}") }
    }

    private fun StringBuilder.renderPack(result: PackResult) {
        val at = result.commit?.let { " @ ${it.take(COMMIT_SHOWN)}" }.orEmpty()
        appendLine("${result.repo}$at  ${result.pack}  ${result.verdict}${result.score?.let { "  score $it" }.orEmpty()}")
        result.thresholds.forEach { appendLine("  ${line(it)}") }
        result.checks.forEach { renderCheck(it) }
    }

    private fun line(result: ThresholdResult): String {
        val value = result.value
        return when {
            result.notApplicable != null -> "NOT_APPLICABLE  ${result.threshold}  (${result.notApplicable})"
            value == null -> "UNMEASURED  ${result.threshold}  (no value)"
            else -> {
                val breaks = result.outcome == ThresholdOutcome.BREAKS
                val (shownValue, shownMargin) = shown(value, result.threshold.bound.margin(value), breaks)
                "${result.outcome.name.padEnd(UNMEASURED_WIDTH)}  ${result.threshold}  value $shownValue, margin $shownMargin"
            }
        }
    }

    /**
     * The value and the margin as shown. A value that breaks its bound never reads as sitting on it: when the margin would round
     * to `0`, both get the fewest decimals (up to [MAX_DECIMALS]) that show it, and past that they are exact.
     */
    private fun shown(value: Double, margin: Double, breaks: Boolean): Pair<String, String> {
        if (!breaks || margin.display() != "0") return value.display() to margin.display()
        val decimals = (EXACT_FROM..MAX_DECIMALS).firstOrNull { margin.display(it) != "0" }
        return if (decimals == null) value.plain() to margin.plain() else value.display(decimals) to margin.display(decimals)
    }

    private fun StringBuilder.renderCheck(result: CheckResult) {
        result.outcome.error?.let { appendLine("  check ${result.check} could not measure: $it") }
        val findings = result.outcome.findings
        findings.take(FINDINGS_SHOWN).forEach { appendLine("  ${result.check}: $it") }
        if (findings.size > FINDINGS_SHOWN) appendLine("  ${result.check}: … ${findings.size - FINDINGS_SHOWN} more finding(s)")
    }

    private val UNMEASURED_WIDTH = ThresholdOutcome.UNMEASURED.name.length
}
