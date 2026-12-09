package ch.nokillswit.anubis.server

import ch.nokillswit.anubis.model.Bound
import ch.nokillswit.anubis.model.CheckId
import ch.nokillswit.anubis.model.Direction
import ch.nokillswit.anubis.model.Finding
import ch.nokillswit.anubis.model.PackId
import ch.nokillswit.anubis.model.Provenance
import ch.nokillswit.anubis.model.RepoRef
import ch.nokillswit.anubis.model.RunId
import ch.nokillswit.anubis.model.Severity
import ch.nokillswit.anubis.model.ThresholdOutcome
import ch.nokillswit.anubis.model.Verdict
import ch.nokillswit.anubis.store.History
import ch.nokillswit.anubis.store.KeptAcceptance
import ch.nokillswit.anubis.store.KeptCheck
import ch.nokillswit.anubis.store.KeptDetail
import ch.nokillswit.anubis.store.KeptLatest
import ch.nokillswit.anubis.store.KeptMeasurement
import ch.nokillswit.anubis.store.KeptOverview
import ch.nokillswit.anubis.store.KeptPairTrend
import ch.nokillswit.anubis.store.KeptResultSummary
import ch.nokillswit.anubis.store.KeptRun
import ch.nokillswit.anubis.store.KeptRunHeader
import ch.nokillswit.anubis.store.KeptRunItem
import ch.nokillswit.anubis.store.KeptRuns
import ch.nokillswit.anubis.store.KeptThreshold
import ch.nokillswit.anubis.store.RunKind
import ch.nokillswit.anubis.store.RunnerAttempts
import ch.nokillswit.anubis.store.ScorePoint
import ch.nokillswit.anubis.store.StoreException
import ch.nokillswit.anubis.store.TrendPoint
import java.time.Instant

/** The store address a [StoreException] of the fakes names: it must never reach a response. */
const val FAKE_STORE_ADDRESS = "jdbc:postgresql://anubis-store:5432/anubis"

/** An in-process [History] over fixed data; it records every call and the thread of the last, for tests that watch how routes read. */
class FakeHistory(
    var schema: Int? = 3,
    val runs: List<KeptRunItem> = emptyList(),
    val kept: Map<RunId, KeptRun> = emptyMap(),
    val details: Map<Long, KeptDetail> = emptyMap(),
    val trends: Map<Long, List<TrendPoint>> = emptyMap(),
) : History {
    /** The overview's cells in store order (set by a test: the constructor is at detekt's parameter limit). */
    var overview: List<KeptLatest> = emptyList()

    /** The results of each (repo address, pack), newest first. */
    var pairs: Map<Pair<String, PackId>, List<ScorePoint>> = emptyMap()

    /** The rules each pack is adopted by (the known pairs' distinct rules), packs in id order. */
    var adopted: Map<PackId, List<String>> = emptyMap()

    /** The acceptances of each (repo address, pack), newest first. */
    var acceptances: Map<Pair<String, PackId>, List<KeptAcceptance>> = emptyMap()

    /** The runner's attempts (V5), none until a test sets them. */
    var attempts: RunnerAttempts = RunnerAttempts.NONE

    /** When set, every read throws a [StoreException] with this message. */
    var failure: String? = null

    /** When set, every read but the schema version throws a [StoreException] with this message (an older schema's reads fail). */
    var readFailure: String? = null
    val calls = mutableListOf<String>()
    var thread: String? = null

    private fun <T> read(call: String, answer: () -> T): T {
        calls += call
        thread = Thread.currentThread().name
        failure?.let { throw StoreException(it, IllegalStateException("driver says no")) }
        return answer()
    }

    override fun schemaVersion(): Int? = read("schemaVersion") { schema }

    private fun <T> data(call: String, answer: () -> T): T =
        read(call) {
            readFailure?.let { throw StoreException(it, IllegalStateException("column does not exist")) }
            answer()
        }

    override fun runs(offset: Long, limit: Int): KeptRuns =
        data("runs($offset,$limit)") {
            KeptRuns(runs.drop(offset.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()).take(limit), runs.size.toLong())
        }

    override fun run(id: RunId): KeptRun? = data("run($id)") { kept[id] }

    override fun result(id: Long): KeptDetail? = data("result($id)") { details[id] }

    override fun trend(id: Long, limit: Int): List<TrendPoint> =
        data("trend($id,$limit)") { trends[id].orEmpty().takeLast(limit) }

    override fun overview(limit: Int): KeptOverview =
        data("overview($limit)") { KeptOverview(overview.take(limit), truncated = overview.size > limit) }

    override fun pairTrend(repo: RepoRef, pack: PackId, offset: Long, limit: Int): KeptPairTrend =
        data("pairTrend(${repo.address},${pack.value},$offset,$limit)") {
            val all = pairs[repo.address to pack].orEmpty()
            KeptPairTrend(all.drop(offset.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()).take(limit), all.size.toLong())
        }

    override fun adoptions(): Map<PackId, List<String>> = data("adoptions") { adopted }

    override fun acceptances(repo: RepoRef, pack: PackId, limit: Int): List<KeptAcceptance> =
        data("acceptances(${repo.address},${pack.value},$limit)") { acceptances[repo.address to pack].orEmpty().take(limit) }

    override fun runnerAttempts(): RunnerAttempts = data("runnerAttempts") { attempts }
}

object Samples {
    val started: Instant = Instant.parse("2026-12-07T10:00:00Z")
    val finished: Instant = Instant.parse("2026-12-07T10:04:30.250Z")

    fun header(id: String, kind: RunKind = RunKind.DUE) = KeptRunHeader(RunId(id), kind, "0.16.0", started, finished)

    fun runItem(id: String, verdicts: Map<Verdict, Int> = mapOf(Verdict.FAIL to 1, Verdict.PASS to 2)) =
        KeptRunItem(header(id), verdicts)

    fun summary(id: Long, previousScore: Int? = 85, thresholds: Int = 2) = KeptResultSummary(
        id = id,
        repo = "github.com/example/hammurabi",
        name = "hammurabi",
        pack = PackId("buildtime.v0"),
        verdict = Verdict.FAIL,
        score = 82,
        previousScore = previousScore,
        commit = "0123abc",
        thresholds = thresholds,
        breaking = 1,
    )

    val measurement = KeptMeasurement(
        check = CheckId("ci.p90"),
        name = "p90_seconds",
        value = 612.5,
        unit = "s",
        direction = Direction.LOWER_IS_BETTER,
        baseline = 600.0,
        provenance = Provenance("github", "v3"),
    )

    val acceptance = KeptAcceptance(
        id = 3,
        check = CheckId("ci.p90"),
        measurement = "p90_seconds",
        oldValue = 540.0,
        newValue = 600.0,
        reason = "a slower runner, on purpose\n**not** markdown <b>",
        acceptedAt = Instant.parse("2026-12-05T09:30:00.500Z"),
        resultId = 5,
    )

    val detail = KeptDetail(
        result = summary(7),
        thresholds = listOf(
            KeptThreshold(
                0, CheckId("ci.p90"), "p90_seconds", Bound.Kind.RATCHET, 600.0, 612.5, -12.5, ThresholdOutcome.BREAKS, null, acceptance,
            ),
            KeptThreshold(
                1, CheckId("ci.p90"), "jobs", Bound.Kind.AT_MOST, null, null, null, ThresholdOutcome.UNMEASURED, "no baselines",
            ),
        ),
        checks = listOf(
            KeptCheck(
                CheckId("ci.p90"),
                1200L,
                null,
                null,
                Provenance("github", "v3"),
                3,
                listOf(Finding("ci.yml", 12, Severity.HIGH, "job build is slow"), Finding("ci.yml", null, Severity.LOW, "no timeout")),
            ),
            KeptCheck(CheckId("ci.timeouts"), null, null, "not a CI repo", null, 0, emptyList()),
            KeptCheck(CheckId("ci.broken"), 10L, "boom", null, null, 0, emptyList()),
        ),
        measurements = listOf(
            measurement,
            measurement.copy(name = "jobs", value = 4.0, unit = "count", baseline = null, provenance = null),
        ),
    )

    fun point(resultId: Long, score: Int?) = TrendPoint(
        resultId, RunId("run-$resultId"), finished, Verdict.PASS, score, null, listOf(measurement),
    )
}
