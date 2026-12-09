package ch.nokillswit.anubis

import ch.nokillswit.anubis.engine.Evaluator
import ch.nokillswit.anubis.model.BaselineKey
import ch.nokillswit.anubis.model.Baselines
import ch.nokillswit.anubis.model.CheckId
import ch.nokillswit.anubis.model.CheckOutcome
import ch.nokillswit.anubis.model.CheckResult
import ch.nokillswit.anubis.model.Direction
import ch.nokillswit.anubis.model.Finding
import ch.nokillswit.anubis.model.KnownPair
import ch.nokillswit.anubis.model.Measurement
import ch.nokillswit.anubis.model.MeasurementRef
import ch.nokillswit.anubis.model.PackId
import ch.nokillswit.anubis.model.PairKey
import ch.nokillswit.anubis.model.PackResult
import ch.nokillswit.anubis.model.Provenance
import ch.nokillswit.anubis.model.RepoRef
import ch.nokillswit.anubis.model.Run
import ch.nokillswit.anubis.model.RunId
import ch.nokillswit.anubis.model.Severity
import ch.nokillswit.anubis.store.AcceptanceOutcome
import ch.nokillswit.anubis.store.BaselineAcceptance
import ch.nokillswit.anubis.store.PostgresStore
import ch.nokillswit.anubis.store.RunAttempt
import ch.nokillswit.anubis.store.RunKind
import ch.nokillswit.anubis.store.StoreUrl
import java.time.Duration
import java.time.Instant
import kotlin.system.exitProcess

/**
 * Seeds a THROWAWAY store for the browser suite (`e2e/`, `.claude/docs/testing.md`): `./gradlew :core:seedStore --args="<store URL>"`,
 * run by the suite's global setup against its own store project, never against the real one (a URL on port 5441, the real store's,
 * is refused: with the store's fixed local password one mistyped URL would seed demo runs into the real history). Four runs of two
 * repos, kept through [PostgresStore.record] as the CLI keeps them (baselines read first, so the ratchet is judged and advanced):
 *
 * - `widgets` `docs.v1`: a FALLING score, 100, 75, 50, 25 (a coverage measurement 92, 85, 70, 65 with it);
 * - `widgets` `api.v1`: no score at all (the pack applies to nothing), in every run;
 * - `odd name` `tests.v1` (the name has a space: a deep link carries it percent-encoded): a RISING score, 50, 75, 100;
 * - `odd name` `conv.v1`: a ratchet on the suppression count (9, 8, 10: the baseline moves to 8, then the last run breaks it), a
 *   score that stays 50, and findings (3, 1, 2); the user then re-accepts it at 10 (one row of `baseline_acceptances`).
 *
 * The shipped packs' catalogue pages show "adopted by" from the known pairs, so the seed remembers four pairs (the rules a Toadie would
 * list): `docs.v1` under ADR-0007 (two entities) and ADR-0031, `deps.v1` under ADR-0012; `buildtime.v1` stays with none.
 *
 * The run ids are `e2e-run-1` to `e2e-run-4`, started a day apart, so the newest is the last. The fourth is a PARTIAL due run, as
 * `--due` keeps one: it keeps only `widgets` `docs.v1` (score 25, down from 50), so the other three pairs' latest results stay in
 * run 3 and the overview shows every arrow state (down, up, no change, none) with the newest run not holding them all. It lives in
 * `src/test` and is not measured: it is a script that happens to be Kotlin.
 */
fun main(args: Array<String>) {
    if (args.size != 1) {
        System.err.println("usage: seedStore <store URL>")
        exitProcess(2)
    }
    val url = StoreUrl.parse(args[0])
    if (url.jdbc.substringAfterLast(':').substringBefore('/') == REAL_STORE_PORT) {
        System.err.println("seedStore: the seed is for a throwaway store, never the real one on port $REAL_STORE_PORT")
        exitProcess(2)
    }
    val store = PostgresStore.connect(url, PostgresStore.LOCAL_PASSWORD)
    val first = Instant.parse("2026-12-01T10:00:00Z")
    for (index in 0 until SEED_RUNS) {
        val started = first.plusSeconds(index * SECONDS_PER_DAY)
        val results = seedResults(index) { keys -> store.baselines(keys) }
        val kind = if (index == 1) RunKind.SWEEP else RunKind.DUE
        store.record(Run(RunId("e2e-run-${index + 1}"), "0.16.0", started, started.plusMillis(RUN_MILLIS), results), kind)
    }
    acceptSuppressions(store)
    store.rememberPairs(seedPairs, first)
    seedAttempts(store, Instant.now())
    println("seeded $SEED_RUNS runs, ${seedPairs.size} known pairs, one accepted baseline and the runner's attempts")
}

/**
 * What `anubis baseline accept` writes (V3): after the four runs, the user re-accepts `odd name` `conv.v1`'s suppression count at 10,
 * the value run 3 broke the baseline of 8 with, so the pair's trend page lists one accepted baseline (8 to 10, with its reason). It
 * comes after every run, so no seeded result was judged against it: the run report's cards are as they were.
 */
private fun acceptSuppressions(store: PostgresStore) {
    val measurement = MeasurementRef(id("suppressions"), "count")
    val acceptance = BaselineAcceptance(oddName.address, conventions.id, measurement, ACCEPTED_COUNT, ACCEPTED_REASON)
    val outcome = store.accept(acceptance, ACCEPTED_AT)
    check(outcome is AcceptanceOutcome.Accepted) { "the seeded acceptance was refused: $outcome" }
}

private const val ACCEPTED_COUNT = 10.0
private const val ACCEPTED_REASON = "two new suppressions in src/D.kt and src/E.kt, each with its comment"
private val ACCEPTED_AT = Instant.parse("2026-12-05T09:30:00.500Z")

/**
 * The runner's attempts (V5), told against [now] so that the overview's runner line is `OK` whenever the suite runs: the last due run
 * 35 minutes ago with nothing due, the last sweep attempt 30 minutes ago skipped, and the sweep that kept `e2e-run-2` (four results)
 * 3 hours ago. The seeded runs themselves are days old and fixed; the attempts are the only part of the seed that moves with the clock.
 */
private fun seedAttempts(store: PostgresStore, now: Instant) {
    fun attempt(kind: RunKind, ago: Duration, results: Int, runId: String?, note: String?) {
        val started = now.minus(ago)
        val finished = started.plusMillis(RUN_MILLIS)
        store.recordAttempt(RunAttempt(kind, started, finished, 0, results, runId, note, false, SWEEP_SETTING_HOURS, INTERVAL_SECONDS))
    }
    attempt(RunKind.SWEEP, Duration.ofHours(SWEEP_KEPT_HOURS), 4, "e2e-run-2", null)
    attempt(RunKind.DUE, Duration.ofMinutes(DUE_MINUTES), 0, null, "nothing due")
    attempt(RunKind.SWEEP, Duration.ofMinutes(SWEEP_MINUTES), 0, null, "sweep skipped: the last kept sweep is 3 h old")
}

private const val SWEEP_KEPT_HOURS = 3L
private const val DUE_MINUTES = 35L
private const val SWEEP_MINUTES = 30L

private const val SEED_RUNS = 4
private const val REAL_STORE_PORT = "5441"

/** The 0-based index of the partial due run: it keeps one result. */
private const val PARTIAL_RUN = 3
private const val SECONDS_PER_DAY = 86_400L
private const val RUN_MILLIS = 9_250L
private const val SWEEP_SETTING_HOURS = 24
private const val INTERVAL_SECONDS = 3600

private val widgets = RepoRef.of("https://github.com/acme/widgets")
private val oddName = RepoRef.of("https://github.com/acme/odd name")

private fun id(value: String) = CheckId(value)

private val seedPairs = listOf(
    KnownPair(PairKey("ADR-0007", PackId("docs.v1"), 21), widgets.address),
    KnownPair(PairKey("ADR-0007", PackId("docs.v1"), 22), oddName.address),
    KnownPair(PairKey("ADR-0031", PackId("docs.v1"), 21), widgets.address),
    KnownPair(PairKey("ADR-0012", PackId("deps.v1"), 21), widgets.address),
)

private val docs = pack(
    "docs.v1",
    atLeast("docs", "coverage_pct", 80.0),
    atLeast("docs", "link_pct", 90.0),
    atMost("docs", "broken_links", 0.0),
    atMost("docs", "stale_docs", 5.0),
)
private val api = pack("api.v1", atLeast("openapi", "coverage_pct", 1.0))
private val tests = pack(
    "tests.v1",
    atLeast("tests", "line_pct", 80.0),
    atLeast("tests", "branch_pct", 70.0),
    atMost("tests", "flaky", 0.0),
    atMost("tests", "slow_tests", 3.0),
)
private val conventions = pack(
    "conv.v1",
    ratchet("suppressions", "count"),
    atMost("suppressions", "unjustified", 0.0),
)

private fun lower(name: String, value: Double) = measurement(name, value, Direction.LOWER_IS_BETTER)

private fun percent(name: String, value: Double) = Measurement(name, value, "pct", Direction.HIGHER_IS_BETTER)

private fun checked(check: String, outcome: CheckOutcome) = CheckResult(id(check), outcome, CHECK_MILLIS)

private const val CHECK_MILLIS = 12L

private fun finding(path: String, line: Int, severity: Severity, message: String) = Finding(path, line, severity, message)

/**
 * `widgets` `docs.v1` of run number [index] (0-based). Thresholds: coverage at least 80, links at least 90, no broken link, at most 5
 * stale: the score is the share that holds (100, 75, 50, and 25 in the partial run: coverage 65, links 88 and 3 broken break).
 */
private fun docsResult(index: Int): PackResult {
    val outcome = CheckOutcome(
        listOf(
            percent("coverage_pct", listOf(92.0, 85.0, 70.0, 65.0)[index]),
            percent("link_pct", listOf(97.0, 93.0, 93.0, 88.0)[index]),
            lower("broken_links", listOf(0.0, 2.0, 3.0, 3.0)[index]),
            lower("stale_docs", listOf(2.0, 4.0, 4.0, 4.0)[index]),
        ),
        provenance = Provenance("docs-scan", "1.0"),
    )
    return Evaluator.evaluate(widgets, docs, listOf(checked("docs", outcome))).copy(commit = COMMITS[0])
}

/** The results run number [index] (0-based) keeps, the ratchet judged against what [baselines] reads for it. */
private fun seedResults(index: Int, baselines: (Set<BaselineKey>) -> Map<BaselineKey, Double>): List<PackResult> {
    if (index == PARTIAL_RUN) return listOf(docsResult(index))
    val testsOutcome = CheckOutcome(
        listOf(
            percent("line_pct", listOf(70.0, 82.0, 88.0)[index]),
            percent("branch_pct", listOf(60.0, 60.0, 74.0)[index]),
            lower("flaky", 0.0),
            lower("slow_tests", listOf(2.0, 2.0, 1.0)[index]),
        ),
    )
    val suppressions = listOf(
        listOf(
            finding("src/A.kt", 3, Severity.HIGH, "an unexplained suppression"),
            finding("src/B.kt", 17, Severity.HIGH, "an unexplained suppression"),
            finding("web/c.ts", 40, Severity.MEDIUM, "an unexplained suppression"),
        ),
        listOf(finding("src/B.kt", 17, Severity.HIGH, "an unexplained suppression")),
        listOf(
            finding("src/D.kt", 8, Severity.LOW, "a suppression added since the baseline"),
            finding("src/E.kt", 21, Severity.LOW, "a suppression added since the baseline"),
        ),
    )[index]
    val conventionsOutcome = CheckOutcome(
        listOf(lower("count", listOf(9.0, 8.0, 10.0)[index]), lower("unjustified", listOf(3.0, 1.0, 0.0)[index])),
        suppressions,
        Provenance("suppressions-scan", "1.2"),
    )
    val ratchet = BaselineKey(oddName.address, conventions.id, MeasurementRef(id("suppressions"), "count"))
    return listOf(
        docsResult(index),
        Evaluator.evaluate(widgets, api, emptyList(), notApplicable = mapOf(id("openapi") to "no OpenAPI file")),
        Evaluator.evaluate(oddName, tests, listOf(checked("tests", testsOutcome))).copy(commit = COMMITS[1]),
        Evaluator.evaluate(
            oddName,
            conventions,
            listOf(checked("suppressions", conventionsOutcome)),
            baselines = Baselines.Known(baselines(setOf(ratchet))),
        ).copy(commit = COMMITS[1]),
    )
}

private val COMMITS = listOf("1f0c2a9d3b5e7a8c4d6f9e0b1a2c3d4e5f6a7b8c", "9a8b7c6d5e4f30211203f4e5d6c7b8a9f0e1d2c3")
