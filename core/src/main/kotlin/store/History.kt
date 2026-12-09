package ch.nokillswit.anubis.store

import ch.nokillswit.anubis.model.Bound
import ch.nokillswit.anubis.model.CheckId
import ch.nokillswit.anubis.model.Direction
import ch.nokillswit.anubis.model.Finding
import ch.nokillswit.anubis.model.PackId
import ch.nokillswit.anubis.model.Provenance
import ch.nokillswit.anubis.model.RepoRef
import ch.nokillswit.anubis.model.RunId
import ch.nokillswit.anubis.model.ThresholdOutcome
import ch.nokillswit.anubis.model.Verdict
import java.time.Instant

/**
 * The history the report app reads (M3-2b, §3.4 of the M3-2 plan): what [Store] kept, read-only. It never migrates and never
 * writes: [PostgresHistory] connects as the SELECT-only role of `ops/postgres/report-role.sql`. Synchronous and bounded like
 * [Store]: every method answers or throws a [StoreException]. A result kept by 0.15.0 has no detail (no thresholds, no checks, no
 * findings); it is still listed and still has its measurements.
 */
interface History {
    /** The newest applied migration's version, or `null` when the database was never migrated (no schema history, or none applied). */
    fun schemaVersion(): Int?

    /** One page of the kept runs, newest first, with how many there are in all. [offset] is at least 0 and [limit] at least 1. */
    fun runs(offset: Long, limit: Int): KeptRuns

    /** The run [id] with its results in the order they were kept; `null` when no such run was kept. */
    fun run(id: RunId): KeptRun?

    /** The result [id] with what it was made of; `null` when there is no such result. */
    fun result(id: Long): KeptDetail?

    /**
     * Up to [limit] (at least 1) kept results of the same repo and pack as result [id], the newest being [id] itself, oldest first.
     * Empty when there is no such result.
     */
    fun trend(id: Long, limit: Int): List<TrendPoint>

    /**
     * The newest kept result of every (repo address, pack id) that ever had one, ordered by repo address, then pack id: at most
     * [limit] (at least 1) pairs, [KeptOverview.truncated] when more are kept. Empty when nothing was kept.
     */
    fun overview(limit: Int): KeptOverview

    /**
     * One page of the kept results of [repo] and [pack], newest first, with how many there are in all ([offset] at least 0, [limit]
     * at least 1). An unknown pair is an empty page with a total of 0.
     */
    fun pairTrend(repo: RepoRef, pack: PackId, offset: Long, limit: Int): KeptPairTrend

    /**
     * The rules (ADR keys) each pack is adopted by, as Toadie's due work last showed them (M2-9b, DESIGN.md §5.5): the distinct
     * `rule` of the known pairs (V4) per pack, rules sorted, packs in id order. A pack no pair names is absent. Needs schema V4.
     */
    fun adoptions(): Map<PackId, List<String>>

    /**
     * Up to [limit] (at least 1) of the re-acceptances of a ratchet's baseline (`anubis baseline accept`, V3) of [repo] and [pack], newest
     * first: who-what-why, minus who (the store does not keep it). Empty for a pair nobody re-accepted. Needs schema V3.
     */
    fun acceptances(repo: RepoRef, pack: PackId, limit: Int): List<KeptAcceptance>

    /**
     * What the runner's attempts (V5, 0.26.0) say for each kind of run: the newest attempt, how many of the newest in a row ended in an
     * `ERROR` (any exit but 0 and 1) and the newest that kept a run. [RunnerAttempts.NONE] for a store with no attempt yet, and for one
     * older than V5, which has no `run_attempts` table (not a failure: the runner's health is then unknown).
     */
    fun runnerAttempts(): RunnerAttempts
}

/** A page of runs: [items] newest first, and [total], how many runs were kept in all. */
data class KeptRuns(val items: List<KeptRunItem>, val total: Long)

/** What a run is: its id, kind, version of Anubis and the times it started and finished. */
data class KeptRunHeader(
    val id: RunId,
    val kind: RunKind,
    val anubisVersion: String,
    val startedAt: Instant,
    val finishedAt: Instant,
)

/** A run in a listing: its header and how many results of each verdict it kept (a verdict with none is absent). */
data class KeptRunItem(val header: KeptRunHeader, val verdicts: Map<Verdict, Int>) {
    val results: Int get() = verdicts.values.sum()
}

/** A run with all its results. */
data class KeptRun(val header: KeptRunHeader, val results: List<KeptResultSummary>)

/**
 * One kept result without its detail. [repo] is the repo's address and [name] what the reports call it (`RepoRef.of(repo).name`);
 * [previousScore] is the score of the newest earlier kept result of the same repo and pack that has one (the "last time" of the
 * 6.9 message, `lastScore`), `null` on the first. [thresholds] is how many thresholds it kept and [breaking] how many broke: a
 * result with no thresholds was kept by 0.15.0, before the detail was kept ([detailed] is false).
 */
data class KeptResultSummary(
    val id: Long,
    val repo: String,
    val name: String,
    val pack: PackId,
    val verdict: Verdict,
    val score: Int?,
    val previousScore: Int?,
    val commit: String?,
    val thresholds: Int,
    val breaking: Int,
) {
    val detailed: Boolean get() = thresholds > 0
}

/** A result with what it was made of: its thresholds in the pack's order, its checks and its measurements. */
data class KeptDetail(
    val result: KeptResultSummary,
    val thresholds: List<KeptThreshold>,
    val checks: List<KeptCheck>,
    val measurements: List<KeptMeasurement>,
)

/**
 * One threshold as the JSON report maps it. [limit] is null for a ratchet with no baseline to judge against, and [reason] says
 * why the threshold does not apply, or why the baselines could not be read. [acceptance] is, for a ratchet, the newest re-acceptance
 * made before the result was kept whose value is the [limit] it was judged against (the baseline is still the one a person accepted,
 * no run having moved it since); null for any other threshold, and for a ratchet whose baseline a run set.
 */
data class KeptThreshold(
    val ordinal: Int,
    val check: CheckId,
    val measurement: String,
    val kind: Bound.Kind,
    val limit: Double?,
    val value: Double?,
    val margin: Double?,
    val outcome: ThresholdOutcome,
    val reason: String?,
    val acceptance: KeptAcceptance? = null,
)

/**
 * One re-acceptance of a ratchet's baseline: the measurement ([check], [measurement]), the baseline before ([oldValue], null when the
 * pair had none) and after ([newValue]), why the regression is justified ([reason], user text, at most 500 characters), when
 * ([acceptedAt]) and the kept result whose value became the baseline ([resultId]).
 */
data class KeptAcceptance(
    val id: Long,
    val check: CheckId,
    val measurement: String,
    val oldValue: Double?,
    val newValue: Double,
    val reason: String,
    val acceptedAt: Instant,
    val resultId: Long,
)

/**
 * One check of a result. A check that does not apply to the repo has no [durationMs] and says why in [notApplicable]. A check
 * that could not measure has an [error]. [findings] are the first ones kept (at most [MAX_FINDINGS_KEPT]); [findingCount] is how
 * many the check reported.
 */
data class KeptCheck(
    val id: CheckId,
    val durationMs: Long?,
    val error: String?,
    val notApplicable: String?,
    val provenance: Provenance?,
    val findingCount: Int,
    val findings: List<Finding>,
)

/** One measurement of a check; [baseline] is the accepted value a ratchet judged it against, if any. */
data class KeptMeasurement(
    val check: CheckId,
    val name: String,
    val value: Double,
    val unit: String,
    val direction: Direction,
    val baseline: Double?,
    val provenance: Provenance?,
)

/** One kept result of a repo and pack, as a point of its history: [at] is when its run finished. */
data class TrendPoint(
    val resultId: Long,
    val runId: RunId,
    val at: Instant,
    val verdict: Verdict,
    val score: Int?,
    val commit: String?,
    val measurements: List<KeptMeasurement>,
)

/** The overview: [items] ordered by repo address, then pack id, and whether more pairs are kept than [items] holds. */
data class KeptOverview(val items: List<KeptLatest>, val truncated: Boolean)

/** The newest kept result of a repo and pack, with the run that kept it and when that run finished ([at]). */
data class KeptLatest(val runId: RunId, val at: Instant, val result: KeptResultSummary)

/** A page of a pair's results, newest first, and [total], how many were kept in all. */
data class KeptPairTrend(val items: List<ScorePoint>, val total: Long)

/** One kept result of a repo and pack without its measurements: [at] is when its run finished. */
data class ScorePoint(
    val resultId: Long,
    val runId: RunId,
    val at: Instant,
    val verdict: Verdict,
    val score: Int?,
    val commit: String?,
)
