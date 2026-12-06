package ch.nokillswit.anubis.toadie

import ch.nokillswit.anubis.model.PackId
import ch.nokillswit.anubis.model.PackResult
import ch.nokillswit.anubis.model.Run
import ch.nokillswit.anubis.model.ThresholdOutcome
import ch.nokillswit.anubis.model.Verdict

/** How a run's results fared in Toadie: one line per row that was not simply stored, and whether any row went wrong. */
data class ReportSummary(val stored: Int, val lines: List<String>, val failed: Boolean)

/**
 * Turns a run into 6.9 rows, one per (rule, entity) a result is due to, and reports them in batches of at most 200 under the
 * run's id (one `runId` per run: a retried POST is a `DUPLICATE`, DESIGN.md §10.1).
 */
object ToadieReport {
    /** The longest `message` 6.9 accepts. */
    const val MAX_MESSAGE = 500

    /** Line and paragraph separators, which are not ISO control characters but break a line all the same. */
    private val LINE_BREAKS = setOf('\u2028', '\u2029')

    fun report(toadie: Toadie, run: Run, targets: Map<Pair<String, PackId>, List<Target>>): ReportSummary {
        // The contract has no NOT_APPLICABLE verdict (6.9: PASS, FAIL, ERROR): such a result gets no row, and its records stay
        // UNKNOWN in Toadie until it has one. The run says so, so it is not mistaken for a lost report.
        val (skipped, reportable) = run.results.partition { it.verdict == Verdict.NOT_APPLICABLE }
        val notReported = skipped.sumOf { targets[it.repo.address to it.pack].orEmpty().size }
        val rows = reportable.flatMap { result ->
            targets[result.repo.address to result.pack].orEmpty().map { target ->
                target to ResultRow(
                    rule = target.rule,
                    checkId = result.pack,
                    entity = EntityRef.ById(target.entityId),
                    verdict = result.verdict,
                    // The run's start, not its end: a re-check flagged after a repo was measured must not be cleared (6.10).
                    checkedAt = run.startedAt,
                    message = message(result),
                )
            }
        }
        var stored = 0
        var sent = 0
        val lines = mutableListOf<String>()
        if (notReported > 0) lines += "$notReported result(s) not reported: not applicable (no such verdict in conformance/v1 yet)"
        var failed = false
        for (batch in rows.chunked(Toadie.MAX_ROWS)) {
            val outcomes = try {
                toadie.report(run.id, batch.map { it.second })
            } catch (e: ToadieException) {
                lines += "${rows.size - sent} row(s) not reported: ${e.message}"
                failed = true
                break
            }
            sent += batch.size
            batch.zip(outcomes).forEach { (pair, outcome) ->
                val handling = outcome.status.handling
                if (handling == RowStatus.Handling.STORED) stored++ else lines += line(pair.first, pair.second, outcome)
                if (handling == RowStatus.Handling.REFUSED) failed = true
            }
        }
        return ReportSummary(stored, lines, failed)
    }

    /** "ADR-1 buildtime.v0 entity 23: skipped, NOT_IN_SCOPE (Toadie's detail)". */
    private fun line(target: Target, row: ResultRow, outcome: RowOutcome): String {
        val detail = outcome.detail
        val head = "${target.rule} ${row.checkId} entity ${target.entityId}: ${outcome.status.handling.name.lowercase()}, ${outcome.status}"
        return if (detail == null) head else "$head ($detail)"
    }

    /**
     * The row's `message` (DESIGN.md §10.1): the score and what decided the verdict, one line of at most 500 characters, and
     * the checks that did not apply to the repo, if any. The score's change since the last run arrives with the history (M3).
     */
    fun message(result: PackResult): String {
        val applicable = result.thresholds.count { it.outcome != ThresholdOutcome.NOT_APPLICABLE }
        val broken = result.thresholds.filter { it.outcome == ThresholdOutcome.BREAKS }.map { it.threshold.measurement }
        val unmeasured = result.thresholds.filter { it.outcome == ThresholdOutcome.UNMEASURED }.map { it.threshold.measurement }
        val why = when {
            broken.isNotEmpty() -> "${broken.size} of $applicable thresholds break: ${broken.joinToString()}"
            unmeasured.isNotEmpty() -> "${unmeasured.size} of $applicable thresholds not measured: ${unmeasured.joinToString()}" +
                firstError(result)
            applicable == 0 -> "no threshold applies"
            else -> "all $applicable thresholds hold"
        }
        val score = result.score?.let { "score $it · " }.orEmpty()
        val skipped = result.notApplicable.entries.joinToString { "${it.key} (${it.value})" }
        val rest = if (skipped.isEmpty()) "" else " · not applicable: $skipped"
        val text = "$score$why$rest".map { if (it.isISOControl() || it in LINE_BREAKS) ' ' else it }.joinToString("")
        if (text.length <= MAX_MESSAGE) return text
        // Never split a surrogate pair: a lone half is not text.
        val cut = if (text[MAX_MESSAGE - 2].isHighSurrogate()) MAX_MESSAGE - 2 else MAX_MESSAGE - 1
        return text.take(cut) + "…"
    }

    /** The first check error of a result, as " (error)", or "" when no check failed. */
    private fun firstError(result: PackResult): String {
        val error = result.checks.mapNotNull { it.outcome.error }.firstOrNull()
        return if (error == null) "" else " ($error)"
    }
}
