package ch.nokillswit.anubis.server

import ch.nokillswit.anubis.store.AttemptFacts
import ch.nokillswit.anubis.store.RunAttempt
import ch.nokillswit.anubis.store.RunKind
import ch.nokillswit.anubis.store.RunnerAttempts
import io.ktor.client.call.body
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

/** The runner's health (`GET /api/v1/runner`) and the judgement behind it: the thresholds, and every state they make. */
class RunnerRoutesTest {
    private val now = Instant.parse("2026-12-08T12:00:00Z")

    private fun ago(minutes: Long): Instant = now.minus(Duration.ofMinutes(minutes))

    private fun attempt(
        kind: RunKind,
        minutesAgo: Long,
        exitCode: Int = 0,
        kept: Pair<Int, String>? = null,
        note: String? = null,
    ) = RunAttempt(kind, ago(minutesAgo), ago(minutesAgo).plusSeconds(3), exitCode, kept?.first ?: 0, kept?.second, note)

    private fun facts(newest: RunAttempt?, errors: Int = 0, kept: RunAttempt? = null) = AttemptFacts(newest, errors, kept)

    private fun healthy() = RunnerAttempts(
        due = facts(attempt(RunKind.DUE, 12, note = "nothing due")),
        sweep = facts(
            attempt(RunKind.SWEEP, 12, note = "sweep skipped: the last kept sweep is 3 h old"),
            kept = attempt(RunKind.SWEEP, 180, kept = 40 to "sweep-1"),
        ),
    )

    private fun judged(attempts: RunnerAttempts) = judge(attempts, now).let { statusOf(attempts, it) to it }

    private fun codes(reasons: List<RunnerReason>) = reasons.map { it.code to it.kind }

    // the judgement

    @Test
    fun `recent attempts of both kinds and a sweep kept within the day are OK, with no reason`() {
        assertEquals(RunnerStatus.OK to emptyList(), judged(healthy()).let { it.first to codes(it.second) })
    }

    @Test
    fun `no attempt at all is UNKNOWN, with no reason`() {
        assertEquals(RunnerStatus.UNKNOWN, judged(RunnerAttempts.NONE).first)
        assertEquals(emptyList(), judge(RunnerAttempts.NONE, now))
    }

    @Test
    fun `a kind that was never seen is not judged, so a runner with its sweep switched off is OK`() {
        val dueOnly = RunnerAttempts(facts(attempt(RunKind.DUE, 5)), AttemptFacts.NONE)
        assertEquals(RunnerStatus.OK, judged(dueOnly).first)
        val sweepOnly = RunnerAttempts(AttemptFacts.NONE, facts(attempt(RunKind.SWEEP, 5)))
        assertEquals(RunnerStatus.OK, judged(sweepOnly).first)
    }

    @Test
    fun `a due attempt is stale after two hours, not at two hours`() {
        val onTheEdge = healthy().copy(due = facts(attempt(RunKind.DUE, 120)))
        assertEquals(RunnerStatus.OK, judged(onTheEdge).first)

        val over = healthy().copy(due = facts(attempt(RunKind.DUE, 121)))
        val (status, reasons) = judged(over)
        assertEquals(RunnerStatus.STALE, status)
        assertEquals(listOf(ReasonCode.NO_RECENT_ATTEMPT to RunKind.DUE), codes(reasons))
        assertEquals(ago(121).plusSeconds(3), reasons.single().at)
    }

    @Test
    fun `a sweep attempt is stale after two hours too, and a sweep kept 26 hours ago is, but not at 26`() {
        val quiet = healthy().copy(sweep = facts(attempt(RunKind.SWEEP, 130), kept = attempt(RunKind.SWEEP, 180, kept = 0 to "s")))
        assertEquals(listOf(ReasonCode.NO_RECENT_ATTEMPT to RunKind.SWEEP), codes(judged(quiet).second))

        val edge = healthy().copy(sweep = facts(attempt(RunKind.SWEEP, 5), kept = attempt(RunKind.SWEEP, 26 * 60, kept = 0 to "s")))
        assertEquals(RunnerStatus.OK, judged(edge).first)

        val unkept = healthy().copy(sweep = facts(attempt(RunKind.SWEEP, 5), kept = attempt(RunKind.SWEEP, 26 * 60 + 1, kept = 0 to "s")))
        val (status, reasons) = judged(unkept)
        assertEquals(RunnerStatus.STALE, status)
        assertEquals(listOf(ReasonCode.NO_RECENT_KEPT_SWEEP to RunKind.SWEEP), codes(reasons))
        assertEquals(ago(26 * 60 + 1).plusSeconds(3), reasons.single().at)
    }

    @Test
    fun `a sweep switched off is not judged at all, whatever its old attempts say, and a sweep every 48 hours is late only after 50`() {
        val off = RunnerAttempts(
            due = facts(attempt(RunKind.DUE, 5)),
            sweep = facts(attempt(RunKind.SWEEP, 300, 3), errors = 9, kept = attempt(RunKind.SWEEP, 30 * 60, kept = 0 to "s")),
            sweepHours = RunAttempt.SWEEP_OFF,
        )
        assertEquals(RunnerStatus.OK to emptyList(), judged(off).let { it.first to codes(it.second) })

        fun every48(keptMinutesAgo: Long) = RunnerAttempts(
            due = facts(attempt(RunKind.DUE, 5)),
            sweep = facts(attempt(RunKind.SWEEP, 5), kept = attempt(RunKind.SWEEP, keptMinutesAgo, kept = 0 to "s")),
            sweepHours = 48,
        )
        assertEquals(RunnerStatus.OK, judged(every48(50 * 60)).first)
        assertEquals(listOf(ReasonCode.NO_RECENT_KEPT_SWEEP to RunKind.SWEEP), codes(judged(every48(50 * 60 + 1)).second))

        // A due attempt that records no setting (an older row) keeps the 26 hours, and a setting of 24 is 26 too.
        val old = RunnerAttempts(
            due = facts(attempt(RunKind.DUE, 5)),
            sweep = facts(attempt(RunKind.SWEEP, 5), kept = attempt(RunKind.SWEEP, 27 * 60, kept = 0 to "s")),
        )
        assertEquals(RunnerStatus.STALE, judged(old).first)
        val daily = old.copy(sweepHours = 24)
        assertEquals(RunnerStatus.STALE, judged(daily).first)
        val fresh = daily.copy(sweep = facts(attempt(RunKind.SWEEP, 5), kept = attempt(RunKind.SWEEP, 25 * 60, kept = 0 to "s")))
        assertEquals(RunnerStatus.OK, judged(fresh).first)
    }

    @Test
    fun `the interval the runner recorded sets how late it may be, twice it and never under two hours`() {
        fun every(seconds: Int?, dueMinutesAgo: Long) = healthy().copy(
            due = facts(attempt(RunKind.DUE, dueMinutesAgo)),
            sweep = facts(attempt(RunKind.SWEEP, dueMinutesAgo)),
            intervalSeconds = seconds,
        )
        val threeHours = 3 * 3600
        assertEquals(RunnerStatus.OK, judged(every(threeHours, 4 * 60)).first)
        assertEquals(RunnerStatus.OK, judged(every(threeHours, 6 * 60)).first)
        val late = judged(every(threeHours, 6 * 60 + 1))
        assertEquals(RunnerStatus.STALE, late.first)
        assertEquals(listOf(ReasonCode.NO_RECENT_ATTEMPT to RunKind.DUE, ReasonCode.NO_RECENT_ATTEMPT to RunKind.SWEEP), codes(late.second))
        // Not known, or a short interval: the two hours of the default.
        assertEquals(RunnerStatus.STALE, judged(every(null, 121)).first)
        assertEquals(RunnerStatus.OK, judged(every(null, 120)).first)
        assertEquals(RunnerStatus.STALE, judged(every(60, 121)).first)
        assertEquals(RunnerStatus.OK, judged(every(1800, 120)).first)

        // The kept sweep's slack is the same limit: a 24 hour sweep of a three hour runner is late after 24 + 6 hours.
        fun keptAgo(minutes: Long) = healthy().copy(
            sweep = facts(attempt(RunKind.SWEEP, 5), kept = attempt(RunKind.SWEEP, minutes, kept = 0 to "s")),
            intervalSeconds = threeHours,
        )
        assertEquals(RunnerStatus.OK, judged(keptAgo(30 * 60)).first)
        assertEquals(RunnerStatus.STALE, judged(keptAgo(30 * 60 + 1)).first)
    }

    @Test
    fun `an attempt is as old as its finish, so a long sweep is not late for it`() {
        val kept = healthy().sweep.newestKept
        val long = healthy().copy(sweep = facts(attempt(RunKind.SWEEP, 125).copy(finishedAt = ago(75)), kept = kept))
        assertEquals(RunnerStatus.OK, judged(long).first)
        val late = healthy().copy(sweep = facts(attempt(RunKind.SWEEP, 125).copy(finishedAt = ago(121)), kept = kept))
        assertEquals(listOf(ReasonCode.NO_RECENT_ATTEMPT to RunKind.SWEEP), codes(judged(late).second))
        assertEquals(ago(121), judged(late).second.single().at)
    }

    @Test
    fun `a sweep that kept nothing yet is not judged by the 26 hours`() {
        val fresh = healthy().copy(sweep = facts(attempt(RunKind.SWEEP, 5, note = "sweep skipped")))
        assertEquals(RunnerStatus.OK, judged(fresh).first)
    }

    @Test
    fun `three errors in a row are FAILING for either kind, two are not, and the reason carries the count and the newest note`() {
        val two = healthy().copy(due = facts(attempt(RunKind.DUE, 5, 3), errors = 2))
        assertEquals(RunnerStatus.OK, judged(two).first)

        val due = healthy().copy(due = facts(attempt(RunKind.DUE, 5, 3, note = "store: connection refused"), errors = 3))
        val (status, reasons) = judged(due)
        assertEquals(RunnerStatus.FAILING, status)
        val reason = reasons.single()
        assertEquals(listOf(ReasonCode.CONSECUTIVE_ERRORS to RunKind.DUE), codes(reasons))
        assertEquals(3, reason.count)
        assertEquals("store: connection refused", reason.note)
        assertNull(reason.at)

        val sweepKept = attempt(RunKind.SWEEP, 60, kept = 0 to "s")
        val sweep = healthy().copy(sweep = facts(attempt(RunKind.SWEEP, 5, 124), errors = 7, kept = sweepKept))
        val (sweepStatus, sweepReasons) = judged(sweep)
        assertEquals(RunnerStatus.FAILING, sweepStatus)
        assertEquals(listOf(ReasonCode.CONSECUTIVE_ERRORS to RunKind.SWEEP), codes(sweepReasons))
        assertNull(sweepReasons.single().note)
    }

    @Test
    fun `errors in a row without a newest attempt carry no note, and FAILING outranks STALE, every reason listed due first`() {
        val both = RunnerAttempts(
            due = facts(attempt(RunKind.DUE, 300, 3, note = "toadie: down"), errors = 4),
            sweep = facts(null, errors = 3, kept = attempt(RunKind.SWEEP, 30 * 60, kept = 0 to "s")),
        )
        val (status, reasons) = judged(both)
        assertEquals(RunnerStatus.FAILING, status)
        assertEquals(
            listOf(
                ReasonCode.NO_RECENT_ATTEMPT to RunKind.DUE,
                ReasonCode.NO_RECENT_KEPT_SWEEP to RunKind.SWEEP,
                ReasonCode.CONSECUTIVE_ERRORS to RunKind.DUE,
                ReasonCode.CONSECUTIVE_ERRORS to RunKind.SWEEP,
            ),
            codes(reasons),
        )
        assertEquals("toadie: down", reasons[2].note)
        assertNull(reasons[3].note)
    }

    // the route

    private fun ApplicationTestBuilder.client(history: FakeHistory) = run {
        appOver(history, sources = ReportSources(clock = Clock.fixed(now, ZoneOffset.UTC)))
    }

    @Test
    fun `the route answers the facts, the status and the clock it judged by`() = testApplication {
        val history = FakeHistory().apply { attempts = healthy() }
        client(history)
        val dto = signedInClient().get("/api/v1/runner").body<RunnerHealthDto>()

        assertEquals("OK", dto.status)
        assertEquals(emptyList(), dto.reasons)
        assertEquals("2026-12-08T12:00:00Z", dto.now)
        assertEquals(
            RunnerAttemptDto("2026-12-08T11:48:00Z", "2026-12-08T11:48:03Z", 0, 0, null, "nothing due", false, null, null),
            dto.due.newest,
        )
        assertEquals(0, dto.due.consecutiveErrors)
        assertNull(dto.due.newestKept)
        assertEquals(
            RunnerAttemptDto("2026-12-08T09:00:00Z", "2026-12-08T09:00:03Z", 0, 40, "sweep-1", null, false, null, null),
            dto.sweep.newestKept,
        )
        assertEquals(listOf("runnerAttempts"), history.calls)
    }

    @Test
    fun `a failing runner's reasons are on the wire as codes, so the app words them in its own languages`() = testApplication {
        client(
            FakeHistory().apply {
                attempts = healthy().copy(due = facts(attempt(RunKind.DUE, 5, 3, note = "store: connection refused"), errors = 3))
            },
        )
        val dto = signedInClient().get("/api/v1/runner").body<RunnerHealthDto>()

        assertEquals("FAILING", dto.status)
        assertEquals(listOf(RunnerReasonDto("CONSECUTIVE_ERRORS", "DUE", null, 3, "store: connection refused")), dto.reasons)
    }

    @Test
    fun `a stale runner's reason names the instant it is old by`() = testApplication {
        client(FakeHistory().apply { attempts = healthy().copy(due = facts(attempt(RunKind.DUE, 300))) })
        val dto = signedInClient().get("/api/v1/runner").body<RunnerHealthDto>()

        assertEquals("STALE", dto.status)
        assertEquals(listOf(RunnerReasonDto("NO_RECENT_ATTEMPT", "DUE", "2026-12-08T07:00:03Z", null, null)), dto.reasons)
    }

    @Test
    fun `a store with no attempt, or older than V5, is a 200 UNKNOWN with null facts and no reason`() = testApplication {
        client(FakeHistory())
        val response = signedInClient().get("/api/v1/runner")

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(
            """{"status":"UNKNOWN","reasons":[],"now":"2026-12-08T12:00:00Z",""" +
                """"due":{"newest":null,"consecutiveErrors":0,"newestKept":null},""" +
                """"sweep":{"newest":null,"consecutiveErrors":0,"newestKept":null},""" +
                """"sweepHours":null,"intervalSeconds":null}""",
            response.bodyAsText(),
        )
    }

    @Test
    fun `a store that cannot answer is a 503 with fixed words that name nothing of the store`() = testApplication {
        client(FakeHistory().apply { failure = "the store at $FAKE_STORE_ADDRESS could not read the runner's attempts: refused" })
        val response = signedInClient().get("/api/v1/runner")

        assertEquals(HttpStatusCode.ServiceUnavailable, response.status)
        assertFalse("jdbc" in response.bodyAsText() || "refused" in response.bodyAsText())
    }
}
