package ch.nokillswit.anubis.toadie

import ch.nokillswit.anubis.model.PackId
import ch.nokillswit.anubis.model.PackResult
import ch.nokillswit.anubis.model.PairKey
import ch.nokillswit.anubis.model.Run
import ch.nokillswit.anubis.model.ThresholdOutcome

/**
 * How a run's results fared in Toadie: one line per row that was not simply stored, and whether any row went wrong. Whichever batch
 * they were in, and only for the batches Toadie answered (a request that failed as a whole answered no row): [tried] are the pairs
 * Toadie gave a row-level answer of any status but [gone], [accepted] the pairs it stored a row for (`ACCEPTED`, or a `DUPLICATE`
 * of one; they are in [tried] too), and [gone] the pairs whose row says the pair no longer exists (`NOT_IN_SCOPE`,
 * `RULE_NOT_ACTIVE`, `UNKNOWN_ENTITY`, `UNKNOWN_RULE`: §7.2, the record is no longer Anubis's to assess). [failure] is the line of the
 * FIRST thing that went wrong (a row Toadie refused, or the request that failed as a whole), null when nothing did: [failed].
 */
data class ReportSummary(
    val stored: Int,
    val lines: List<String>,
    val failure: String?,
    val tried: List<PairKey> = emptyList(),
    val accepted: List<PairKey> = emptyList(),
    val gone: List<PairKey> = emptyList(),
) {
    /** Whether any row went wrong: refused, or a request that failed as a whole. */
    val failed: Boolean get() = failure != null
}

/**
 * Turns a run into 6.9 rows, one per (rule, entity) a result is due to, and reports them in batches of at most 200 under the
 * run's id (one `runId` per run: a retried POST is a `DUPLICATE`, DESIGN.md §10.1).
 */
object ToadieReport {
    /** The longest `message` 6.9 accepts. */
    const val MAX_MESSAGE = 500

    /** Line and paragraph separators, which are not ISO control characters but break a line all the same. */
    private val LINE_BREAKS = setOf('\u2028', '\u2029')

    /**
     * Reports [run] to the records [targets] names. [previous] holds, per (repo address, pack id), the score the result had
     * last time (the store's `Recorded.previous`); each message tells the change from it. It is empty without a store. With
     * [links] (given only for a run the store kept, and only when a report URL is configured) each row but a `NOT_APPLICABLE` one
     * carries the link of its result in the report app as `evidenceUrl`.
     */
    fun report(
        toadie: Toadie,
        run: Run,
        targets: Map<Pair<String, PackId>, List<Target>>,
        previous: Map<Pair<String, PackId>, Int> = emptyMap(),
        links: EvidenceLinks? = null,
    ): ReportSummary {
        val rows = run.results.flatMap { result ->
            targets[result.repo.address to result.pack].orEmpty().map { target ->
                target to ResultRow(
                    rule = target.rule,
                    checkId = result.pack,
                    entity = EntityRef.ById(target.entityId),
                    verdict = result.verdict,
                    // The run's start, not its end: a re-check flagged after a repo was measured must not be cleared (6.10).
                    checkedAt = run.startedAt,
                    evidenceUrl = links?.of(run.id, result),
                    message = message(result, previous[result.repo.address to result.pack]),
                )
            }
        }
        val tally = Tally()
        var sent = 0
        for (batch in rows.chunked(Toadie.MAX_ROWS)) {
            val outcomes = try {
                toadie.report(run.id, batch.map { it.second })
            } catch (e: ToadieException) {
                val line = "${rows.size - sent} row(s) not reported: ${e.message}"
                tally.lines += line
                tally.failure = tally.failure ?: line
                break
            }
            sent += batch.size
            batch.zip(outcomes).forEach { (pair, outcome) -> tally.take(pair.first, pair.second, outcome) }
        }
        return ReportSummary(tally.stored, tally.lines, tally.failure, tally.tried, tally.accepted, tally.gone)
    }

    /** What Toadie's answers add up to, row by row, over every batch of a report. */
    private class Tally {
        var stored = 0
        var failure: String? = null
        val lines = mutableListOf<String>()
        val tried = mutableListOf<PairKey>()
        val accepted = mutableListOf<PairKey>()
        val gone = mutableListOf<PairKey>()

        fun take(target: Target, row: ResultRow, outcome: RowOutcome) {
            val handling = outcome.status.handling
            val key = PairKey(target.rule, row.checkId, target.entityId)
            if (handling == RowStatus.Handling.STORED) {
                stored++
                accepted += key
            } else {
                val text = line(target, row, outcome)
                lines += text
                if (handling == RowStatus.Handling.REFUSED) failure = failure ?: text
            }
            if (outcome.status in PAIR_GONE) gone += key else tried += key
        }
    }

    /**
     * The answers that say the pair no longer exists (§7.2): the entity is out of the rule's scope or is no longer an active entity
     * (an id is stable, so 6.8 lists the pair again once a record of it is due), or the rule is not active or no longer exists. The
     * other row statuses are about the row, not the pair: a mode mismatch, an ambiguous entity (never answered to an id) and an
     * invalid row.
     */
    private val PAIR_GONE = setOf(RowStatus.NOT_IN_SCOPE, RowStatus.RULE_NOT_ACTIVE, RowStatus.UNKNOWN_ENTITY, RowStatus.UNKNOWN_RULE)

    /** "ADR-1 buildtime.v0 entity 23: skipped, NOT_IN_SCOPE (Toadie's detail)". */
    private fun line(target: Target, row: ResultRow, outcome: RowOutcome): String {
        val detail = outcome.detail
        val head = "${target.rule} ${row.checkId} entity ${target.entityId}: ${outcome.status.handling.name.lowercase()}, ${outcome.status}"
        return if (detail == null) head else "$head ($detail)"
    }

    /**
     * The row's `message` (DESIGN.md §10.1): the score and what decided the verdict, one line of at most 500 characters, and
     * the checks that did not apply to the repo, if any. A pack that applies to nothing (`NOT_APPLICABLE`, A-CR-1) has no score
     * and says why: "no threshold applies · not applicable: e2e (needs react)". After the score comes its change since the last
     * kept result, when there is one ([previous]): "score 82 (−3 since last)" (U+2212 for a drop), "(+3 since last)" or "(no change
     * since last)"; a first result and a result without a score say nothing of it.
     */
    fun message(result: PackResult, previous: Int? = null): String {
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
        val score = result.score?.let { "score $it${change(it, previous)} · " }.orEmpty()
        val skipped = result.notApplicable.entries.joinToString { "${it.key} (${it.value})" }
        val rest = if (skipped.isEmpty()) "" else " · not applicable: $skipped"
        val text = "$score$why$rest".map { if (it.isISOControl() || it in LINE_BREAKS) ' ' else it }.joinToString("")
        if (text.length <= MAX_MESSAGE) return text
        // Never split a surrogate pair: a lone half is not text.
        val cut = if (text[MAX_MESSAGE - 2].isHighSurrogate()) MAX_MESSAGE - 2 else MAX_MESSAGE - 1
        return text.take(cut) + "…"
    }

    /** The score's change since [previous] as " (−3 since last)", or "" when there is no previous score. */
    private fun change(score: Int, previous: Int?): String = when {
        previous == null -> ""
        score > previous -> " (+${score - previous} since last)"
        score < previous -> " (\u2212${previous - score} since last)"
        else -> " (no change since last)"
    }

    /** The first check error of a result, as " (error)", or "" when no check failed. */
    private fun firstError(result: PackResult): String {
        val error = result.checks.mapNotNull { it.outcome.error }.firstOrNull()
        return if (error == null) "" else " ($error)"
    }
}
