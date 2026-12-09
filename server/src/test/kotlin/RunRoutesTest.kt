package ch.nokillswit.anubis.server

import ch.nokillswit.anubis.model.RunId
import ch.nokillswit.anubis.model.Verdict
import ch.nokillswit.anubis.store.KeptRun
import ch.nokillswit.anubis.store.RunKind
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.request.get
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class RunRoutesTest {
    /** Every read route; the pair's trend names a repo and pack because a 400 would answer before the store is asked. */
    private val readPaths = listOf(
        "/api/v1/runs",
        "/api/v1/runs/run-46",
        "/api/v1/results/7",
        "/api/v1/results/7/history",
        "/api/v1/overview",
        "/api/v1/runner",
        "/api/v1/trend?repo=https%3A%2F%2Fgithub.com%2Facme%2Fwidgets&pack=docs.v1",
    )

    private val runs = (1..45).map { Samples.runItem("run-%02d".format(46 - it)) }
    private val kept = mapOf(
        RunId("run-46") to KeptRun(Samples.header("run-46", RunKind.SWEEP), listOf(Samples.summary(7), Samples.summary(8, null, 0))),
    )
    private val history = FakeHistory(
        runs = runs,
        kept = kept,
        details = mapOf(7L to Samples.detail),
        trends = mapOf(7L to (1L..30L).map { Samples.point(it, it.toInt()) }),
    )

    private suspend fun problem(response: HttpResponse): ProblemDetail {
        assertEquals("application/problem+json", response.contentType()?.withoutParameters().toString())
        return Json.decodeFromString(ProblemDetail.serializer(), response.bodyAsText())
    }

    private suspend fun ApplicationTestBuilder.client(): HttpClient {
        appOver(history)
        return signedInClient()
    }

    // ready

    @Test
    fun `ready says ok and nothing else once the store is migrated`() = testApplication {
        val response = client().get("/api/v1/ready")

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(ReadyResponse("ok"), response.body())
        assertEquals("""{"status":"ok"}""", response.bodyAsText())
    }

    @Test
    fun `ready has a bucket of its own, 60 a minute, that health does not share`() = testApplication {
        appOver(history, TestSignIn().signIn)
        val client = jsonClient()

        repeat(READY_PER_MINUTE) { assertEquals(HttpStatusCode.OK, client.get("/api/v1/ready").status, "$it") }
        val throttled = client.get("/api/v1/ready")

        assertEquals(HttpStatusCode.TooManyRequests, throttled.status)
        assertTrue(assertNotNull(throttled.headers[HttpHeaders.RetryAfter]).toLong() in 1..60)
        assertEquals("Rate limit exceeded - retry later", problem(throttled).detail)
        assertEquals(HttpStatusCode.OK, client.get("/api/v1/health").status)
    }

    @Test
    fun `ready names a store it cannot reach, without the store's words`() = testApplication {
        history.failure = "the store at $FAKE_STORE_ADDRESS could not read the schema version: Connection refused"

        val response = client().get("/api/v1/ready")

        assertEquals(HttpStatusCode.ServiceUnavailable, response.status)
        assertEquals("The store cannot be reached", problem(response).detail)
        assertFalse("jdbc" in response.bodyAsText() || "refused" in response.bodyAsText())
    }

    @Test
    fun `ready names a schema nobody migrated or the role cannot read`() = testApplication {
        history.schema = null

        val response = client().get("/api/v1/ready")

        assertEquals(HttpStatusCode.ServiceUnavailable, response.status)
        assertEquals("The store's schema is not migrated or not readable", problem(response).detail)
    }

    @Test
    fun `ready names a schema older than the app needs`() = testApplication {
        history.schema = 1

        val response = client().get("/api/v1/ready")

        assertEquals(HttpStatusCode.ServiceUnavailable, response.status)
        assertEquals("The store's schema is older than this app needs", problem(response).detail)
    }

    // runs

    @Test
    fun `the runs list is a page of the newest first with the default size`() = testApplication {
        val response = client().get("/api/v1/runs")

        assertEquals(HttpStatusCode.OK, response.status)
        val page = response.body<PageResponse<RunSummaryDto>>()
        assertEquals(1, page.page)
        assertEquals(DEFAULT_PAGE_SIZE, page.pageSize)
        assertEquals(45L, page.total)
        assertEquals(20, page.items.size)
        assertEquals("run-45", page.items.first().id)
        assertEquals(listOf("runs(0,20)"), history.calls)
    }

    @Test
    fun `a run in the list carries RFC 3339 UTC instants, its kind and the verdict counts in verdict order`() = testApplication {
        val item = client().get("/api/v1/runs").body<PageResponse<RunSummaryDto>>().items.first()

        assertEquals(
            RunSummaryDto(
                "run-45", "DUE", "0.16.0", "2026-12-07T10:00:00Z", "2026-12-07T10:04:30.250Z", 3, mapOf("PASS" to 2, "FAIL" to 1),
            ),
            item,
        )
        assertEquals(listOf("PASS", "FAIL"), item.verdicts.keys.toList())
    }

    @Test
    fun `a later page and a page size map to the offset the store reads`() = testApplication {
        val page = client().get("/api/v1/runs?page=3&pageSize=10").body<PageResponse<RunSummaryDto>>()

        assertEquals(listOf("runs(20,10)"), history.calls)
        assertEquals(3, page.page)
        assertEquals(10, page.pageSize)
        assertEquals("run-25", page.items.first().id)
    }

    @Test
    fun `the largest page size is 100, and a page past the end is empty with the total`() = testApplication {
        val http = client()

        val biggest = http.get("/api/v1/runs?pageSize=100").body<PageResponse<RunSummaryDto>>()
        val past = http.get("/api/v1/runs?page=2147483647&pageSize=100").body<PageResponse<RunSummaryDto>>()

        assertEquals(45, biggest.items.size)
        assertEquals(emptyList(), past.items)
        assertEquals(45L, past.total)
        assertEquals(listOf("runs(0,100)", "runs(214748364600,100)"), history.calls)
    }

    @Test
    fun `bad paging is a 400 that names the rule and never reads the store`() = testApplication {
        val http = client()
        val bad = mapOf(
            "page=0" to "page must be an integer of 1 or more",
            "page=-3" to "page must be an integer of 1 or more",
            "page=two" to "page must be an integer of 1 or more",
            "page=" to "page must be an integer of 1 or more",
            "pageSize=0" to "pageSize must be an integer from 1 to 100",
            "pageSize=101" to "pageSize must be an integer from 1 to 100",
            "pageSize=lots" to "pageSize must be an integer from 1 to 100",
            "page=1&page=2" to "page must not be repeated",
        )

        for ((query, detail) in bad) {
            val response = http.get("/api/v1/runs?$query")
            assertEquals(HttpStatusCode.BadRequest, response.status, query)
            assertEquals(detail, problem(response).detail, query)
        }
        assertEquals(emptyList(), history.calls)
    }

    // a run

    @Test
    fun `a run answers its header and the summaries of its results`() = testApplication {
        val response = client().get("/api/v1/runs/run-46")

        assertEquals(HttpStatusCode.OK, response.status)
        val run = response.body<RunDto>()
        assertEquals("SWEEP", run.kind)
        assertEquals("2026-12-07T10:04:30.250Z", run.finishedAt)
        assertEquals(listOf(7L, 8L), run.results.map { it.id })
        val first = run.results.first()
        assertEquals(
            ResultSummaryDto(7, "github.com/example/hammurabi", "hammurabi", "buildtime.v0", "FAIL", 82, 85, "0123abc", true, 2, 1),
            first,
        )
        assertFalse(run.results.last().detailed)
        assertEquals(null, run.results.last().previousScore)
    }

    @Test
    fun `an unknown run is a 404`() = testApplication {
        val response = client().get("/api/v1/runs/nothing")

        assertEquals(HttpStatusCode.NotFound, response.status)
        assertEquals("Resource not found", problem(response).detail)
        assertEquals("/api/v1/runs/nothing", problem(response).instance)
    }

    @Test
    fun `a run id that cannot be one is a 400`() = testApplication {
        val http = client()

        for (id in listOf("a%20b", "x".repeat(129), "caf%C3%A9")) {
            val response = http.get("/api/v1/runs/$id")
            assertEquals(HttpStatusCode.BadRequest, response.status, id)
            assertEquals("runId must be 1 to 128 printable ASCII characters, no space", problem(response).detail)
        }
        assertEquals(emptyList(), history.calls)
    }

    // a result

    @Test
    fun `a result answers its thresholds, checks with findings, and measurements`() = testApplication {
        val response = client().get("/api/v1/results/7")

        assertEquals(HttpStatusCode.OK, response.status)
        val detail = response.body<ResultDetailDto>()
        assertEquals(7L, detail.result.id)
        assertEquals(listOf("RATCHET", "AT_MOST"), detail.thresholds.map { it.kind })
        val unmeasured = ThresholdDto(1, "ci.p90", "jobs", "AT_MOST", null, null, null, "UNMEASURED", "no baselines", null)
        assertEquals(unmeasured, detail.thresholds.last())
        val accepted = AcceptanceDto(
            3, "ci.p90", "p90_seconds", 540.0, 600.0, "a slower runner, on purpose\n**not** markdown <b>", "2026-12-05T09:30:00.500Z",
        )
        assertEquals(accepted, detail.thresholds.first().acceptance)
        val check = detail.checks.first()
        assertEquals(ProvenanceDto("github", "v3"), check.provenance)
        assertEquals(3, check.findingCount)
        val findings = listOf(FindingDto("ci.yml", 12, "HIGH", "job build is slow"), FindingDto("ci.yml", null, "LOW", "no timeout"))
        assertEquals(findings, check.findings)
        assertEquals("not a CI repo", detail.checks[1].notApplicable)
        assertEquals("boom", detail.checks[2].error)
        assertEquals(600.0, detail.measurements.first().baseline)
        assertEquals("LOWER_IS_BETTER", detail.measurements.first().direction)
        assertEquals(null, detail.measurements.last().provenance)
    }

    @Test
    fun `an unknown result is a 404`() = testApplication {
        val response = client().get("/api/v1/results/99")

        assertEquals(HttpStatusCode.NotFound, response.status)
        assertEquals("Resource not found", problem(response).detail)
    }

    @Test
    fun `a result id that is not a positive integer is a 400`() = testApplication {
        val http = client()

        for (id in listOf("0", "-1", "abc", "9223372036854775808")) {
            val response = http.get("/api/v1/results/$id")
            assertEquals(HttpStatusCode.BadRequest, response.status, id)
            assertEquals("id must be an integer of 1 or more", problem(response).detail)
        }
        assertEquals(HttpStatusCode.BadRequest, http.get("/api/v1/results/abc/history").status)
        assertEquals(emptyList(), history.calls)
    }

    // the history of a result

    @Test
    fun `a history is oldest first, up to 20 points unless the caller says`() = testApplication {
        val http = client()

        val default = http.get("/api/v1/results/7/history").body<HistoryDto>()
        val three = http.get("/api/v1/results/7/history?limit=3").body<HistoryDto>()

        assertEquals((11L..30L).toList(), default.items.map { it.resultId })
        assertEquals(listOf(28L, 29L, 30L), three.items.map { it.resultId })
        assertEquals(listOf("trend(7,20)", "trend(7,3)"), history.calls)
        val point = three.items.first()
        assertEquals("run-28", point.runId)
        assertEquals("2026-12-07T10:04:30.250Z", point.at)
        assertEquals("PASS", point.verdict)
        assertEquals(28, point.score)
        assertEquals(null, point.commit)
        assertEquals(612.5, point.measurements.single().value)
    }

    @Test
    fun `a history takes at most 100 points`() = testApplication {
        val http = client()

        assertEquals(HttpStatusCode.OK, http.get("/api/v1/results/7/history?limit=100").status)
        for (limit in listOf("0", "101", "many", "1&limit=2")) {
            val response = http.get("/api/v1/results/7/history?limit=$limit")
            assertEquals(HttpStatusCode.BadRequest, response.status, limit)
        }
        assertEquals("limit must be an integer from 1 to 100", problem(http.get("/api/v1/results/7/history?limit=0")).detail)
        assertEquals("limit must not be repeated", problem(http.get("/api/v1/results/7/history?limit=1&limit=2")).detail)
    }

    @Test
    fun `the history of an unknown result is a 404`() = testApplication {
        val response = client().get("/api/v1/results/99/history")

        assertEquals(HttpStatusCode.NotFound, response.status)
        assertEquals("Resource not found", problem(response).detail)
    }

    // the store failing, and how the store is read

    @Test
    fun `a store that cannot answer is a 503 with fixed words on every read route`() = testApplication {
        history.failure = "the store at $FAKE_STORE_ADDRESS could not read the runs: password authentication failed"
        val http = client()

        for (path in readPaths) {
            val response = http.get(path)
            assertEquals(HttpStatusCode.ServiceUnavailable, response.status, path)
            assertEquals("The store cannot answer", problem(response).detail, path)
            val text = response.bodyAsText()
            assertFalse("jdbc" in text || "password" in text || "driver" in text, path)
        }
    }

    @Test
    fun `a read that fails on a store whose schema is older says so, in the fixed words of the readiness probe`() = testApplication {
        history.readFailure = "the store at $FAKE_STORE_ADDRESS could not read the runs: column \"detail\" does not exist"
        history.schema = 1
        val http = client()

        for (path in readPaths) {
            val response = http.get(path)
            assertEquals(HttpStatusCode.ServiceUnavailable, response.status, path)
            assertEquals("The store's schema is older than this app needs", problem(response).detail, path)
            assertFalse("column" in response.bodyAsText() || "jdbc" in response.bodyAsText(), path)
        }
    }

    @Test
    fun `a read that fails on a current, unmigrated or unreadable schema stays the plain 503`() = testApplication {
        history.readFailure = "the store at $FAKE_STORE_ADDRESS could not read the runs: boom"
        val http = client()

        history.schema = 3
        assertEquals("The store cannot answer", problem(http.get("/api/v1/runs")).detail)
        history.schema = null
        assertEquals("The store cannot answer", problem(http.get("/api/v1/runs")).detail)
    }

    @Test
    fun `the store is read off the request thread`() = testApplication {
        client().get("/api/v1/runs")

        assertTrue(history.thread.orEmpty().startsWith("DefaultDispatcher-worker"), "read on ${history.thread}")
    }

    @Test
    fun `the verdict counts of a run name every verdict, in the verdicts' order`() {
        val item = Samples.runItem("r", Verdict.entries.associateWith { 1 }).toDto()

        assertEquals(listOf("PASS", "FAIL", "ERROR", "NOT_APPLICABLE"), item.verdicts.keys.toList())
        assertEquals(4, item.results)
    }
}
