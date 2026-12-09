package ch.nokillswit.anubis.server

import ch.nokillswit.anubis.model.PackId
import ch.nokillswit.anubis.model.RunId
import ch.nokillswit.anubis.model.Verdict
import ch.nokillswit.anubis.store.KeptLatest
import ch.nokillswit.anubis.store.ScorePoint
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.request.get
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.http.parseQueryString
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class OverviewRoutesTest {
    private val widgets = "https://github.com/acme/widgets"
    private val oddName = "https://github.com/acme/odd name"

    // `--due` stored RepoRef.of("https://h.example/acme/x.git.git"), and RepoRef.of does not make that address canonical again.
    private val dotGit = "https://h.example/acme/x.git"
    private val docs = PackId("docs.v1")

    private fun cell(id: Long, runId: String, previousScore: Int?) = KeptLatest(
        RunId(runId),
        Instant.parse("2026-12-04T10:00:09.250Z"),
        Samples.summary(id, previousScore).copy(repo = widgets, name = "widgets", pack = docs),
    )

    private fun point(id: Long, score: Int?, commit: String? = "1f0c2a9") = ScorePoint(
        id, RunId("run-$id"), Instant.parse("2026-12-0${id}T10:00:09Z"), Verdict.PASS, score, commit,
    )

    private val history = FakeHistory().apply {
        overview = listOf(cell(13, "run-4", 40), cell(8, "run-3", null))
        pairs = mapOf(
            (widgets to docs) to listOf(point(4, 25), point(3, null, null), point(2, 60), point(1, 50)),
            (oddName to docs) to listOf(point(2, 70)),
            (dotGit to docs) to listOf(point(1, 10)),
            (widgets to PackId("many.v1")) to (1L..150L).map { ScorePoint(it, RunId("r$it"), Samples.finished, Verdict.FAIL, 1, null) },
        )
    }

    private suspend fun ApplicationTestBuilder.client(): HttpClient {
        appOver(history)
        return signedInClient()
    }

    private suspend fun problem(response: HttpResponse): ProblemDetail {
        assertEquals("application/problem+json", response.contentType()?.withoutParameters().toString())
        return Json.decodeFromString(ProblemDetail.serializer(), response.bodyAsText())
    }

    private suspend fun HttpClient.trend(repo: String?, pack: String?, extra: String = ""): HttpResponse =
        get("/api/v1/trend") {
            url {
                repo?.let { parameters.append("repo", it) }
                pack?.let { parameters.append("pack", it) }
                if (extra.isNotEmpty()) encodedParameters.appendAll(parseQueryString(extra))
            }
        }

    // the overview

    @Test
    fun `the overview answers its cells in store order, each with the run, its finish time and the nested summary`() = testApplication {
        val response = client().get("/api/v1/overview")

        assertEquals(HttpStatusCode.OK, response.status)
        val overview = response.body<OverviewDto>()
        assertFalse(overview.truncated)
        assertEquals(listOf("run-4", "run-3"), overview.items.map { it.runId })
        val first = overview.items.first()
        assertEquals("2026-12-04T10:00:09.250Z", first.at)
        assertEquals(
            ResultSummaryDto(13, widgets, "widgets", "docs.v1", "FAIL", 82, 40, "0123abc", true, 2, 1),
            first.result,
        )
        assertEquals(null, overview.items.last().result.previousScore)
        assertEquals(listOf("overview(500)"), history.calls)
    }

    @Test
    fun `the overview says when more pairs are kept than it holds`() = testApplication {
        history.overview = (1L..501L).map { cell(it, "run-4", null) }

        val overview = client().get("/api/v1/overview").body<OverviewDto>()

        assertEquals(MAX_OVERVIEW_CELLS, overview.items.size)
        assertTrue(overview.truncated)
    }

    @Test
    fun `an empty store is an empty overview`() = testApplication {
        history.overview = emptyList()

        val response = client().get("/api/v1/overview")

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals("""{"items":[],"truncated":false}""", response.bodyAsText())
    }

    // a pair's trend

    @Test
    fun `a pair's trend is its results newest first with the repo, its name, the pack and the paging envelope`() = testApplication {
        val response = client().trend(widgets, "docs.v1")

        assertEquals(HttpStatusCode.OK, response.status)
        val trend = response.body<PairTrendDto>()
        assertEquals(listOf("pairTrend($widgets,docs.v1,0,20)", "acceptances($widgets,docs.v1,50)"), history.calls)
        assertEquals(PairTrendDto(widgets, "widgets", "docs.v1", trend.items, trend.acceptances, 1, DEFAULT_PAGE_SIZE, 4), trend)
        assertEquals(emptyList(), trend.acceptances)
        assertEquals(listOf(4L, 3L, 2L, 1L), trend.items.map { it.resultId })
        assertEquals(ScorePointDto(4, "run-4", "2026-12-04T10:00:09Z", "PASS", 25, "1f0c2a9"), trend.items.first())
        assertEquals(ScorePointDto(3, "run-3", "2026-12-03T10:00:09Z", "PASS", null, null), trend.items[1])
    }

    @Test
    fun `a pair's trend lists its acceptances newest first, whatever the page, with the reason as written`() = testApplication {
        val older = Samples.acceptance.copy(id = 2, oldValue = null, newValue = 540.0, resultId = 3)
        history.acceptances = mapOf((widgets to docs) to listOf(Samples.acceptance, older))
        val http = client()

        val first = http.trend(widgets, "docs.v1").body<PairTrendDto>()
        val later = http.trend(widgets, "docs.v1", "page=9").body<PairTrendDto>()

        assertEquals(listOf(3L, 2L), first.acceptances.map { it.id })
        assertEquals(first.acceptances, later.acceptances)
        assertEquals("a slower runner, on purpose\n**not** markdown <b>", first.acceptances.first().reason)
        assertEquals("2026-12-05T09:30:00.500Z", first.acceptances.first().acceptedAt)
        assertEquals(null, first.acceptances.last().oldValue)
        assertEquals(emptyList(), http.trend(oddName, "docs.v1").body<PairTrendDto>().acceptances)
    }

    @Test
    fun `a later page and a page size map to the offset the store reads`() = testApplication {
        val trend = client().trend(widgets, "many.v1", "page=2&pageSize=100").body<PairTrendDto>()

        assertEquals(listOf("pairTrend($widgets,many.v1,100,100)", "acceptances($widgets,many.v1,50)"), history.calls)
        assertEquals(2, trend.page)
        assertEquals(100, trend.pageSize)
        assertEquals(150L, trend.total)
        assertEquals(50, trend.items.size)
    }

    @Test
    fun `a page past the end is a 200 with no items and the total`() = testApplication {
        val response = client().trend(widgets, "docs.v1", "page=9")

        assertEquals(HttpStatusCode.OK, response.status)
        val trend = response.body<PairTrendDto>()
        assertEquals(emptyList(), trend.items)
        assertEquals(4L, trend.total)
        assertEquals(9, trend.page)
    }

    @Test
    fun `an address with a space round-trips`() = testApplication {
        val response = client().trend(oddName, "docs.v1")

        assertEquals(HttpStatusCode.OK, response.status)
        val trend = response.body<PairTrendDto>()
        assertEquals(oddName, trend.repo)
        assertEquals("odd name", trend.name)
        assertEquals(listOf(2L), trend.items.map { it.resultId })
    }

    @Test
    fun `a stored address that is not canonical is asked for as written and answered as written`() = testApplication {
        val response = client().trend(dotGit, "docs.v1")

        assertEquals(HttpStatusCode.OK, response.status)
        val trend = response.body<PairTrendDto>()
        assertEquals(listOf("pairTrend($dotGit,docs.v1,0,20)", "acceptances($dotGit,docs.v1,50)"), history.calls)
        assertEquals(dotGit, trend.repo)
        assertEquals("x", trend.name)
    }

    @Test
    fun `an address the store does not hold as written is a 404 problem, however close to a stored one`() = testApplication {
        val http = client()
        val misses = listOf("$widgets/", "$widgets.git", "$widgets ", "https://GitHub.com/acme/widgets", "$dotGit.git")

        for ((index, repo) in misses.withIndex()) {
            val response = http.trend(repo, "docs.v1")
            assertEquals(HttpStatusCode.NotFound, response.status, "case $index")
            assertEquals("Resource not found", problem(response).detail, "case $index")
        }
        assertEquals(misses.size, history.calls.size)
    }

    @Test
    fun `a pair nobody kept is a 404 problem`() = testApplication {
        val response = client().trend("https://github.com/acme/gadgets", "docs.v1")

        assertEquals(HttpStatusCode.NotFound, response.status)
        assertEquals("Resource not found", problem(response).detail)
        assertEquals("/api/v1/trend", problem(response).instance)
    }

    @Test
    fun `a repo or pack that is not what the operation takes is a 400 with fixed words and never reads the store`() = testApplication {
        val http = client()
        val repoRule = "repo must be an https:// repository address of at most 512 characters"
        val packRule = "pack must be 1 to 64 characters of a-z 0-9 . _ -, starting with a letter or digit"
        val bad = listOf(
            http.trend(null, "docs.v1") to "repo is required",
            http.trend(null, "docs.v1", "repo=$widgets&repo=$widgets") to "repo must not be repeated",
            http.trend("/home/me/widgets", "docs.v1") to repoRule,
            http.trend("http://github.com/acme/widgets", "docs.v1") to repoRule,
            http.trend("HTTPS://github.com/acme/widgets", "docs.v1") to repoRule,
            http.trend("github.com/acme/widgets", "docs.v1") to repoRule,
            http.trend("", "docs.v1") to repoRule,
            http.trend("https://", "docs.v1") to repoRule,
            http.trend("https://github.com", "docs.v1") to repoRule,
            http.trend("$widgets\u0000", "docs.v1") to repoRule,
            http.trend("$widgets\t", "docs.v1") to repoRule,
            http.trend("$widgets\n", "docs.v1") to repoRule,
            http.trend("$widgets\u00a0", "docs.v1") to repoRule,
            http.trend("$widgets?x=1", "docs.v1") to repoRule,
            http.trend("$widgets#top", "docs.v1") to repoRule,
            http.trend("https://me@github.com/acme/widgets", "docs.v1") to repoRule,
            http.trend("https://github.com/" + "a".repeat(MAX_REPO_ADDRESS), "docs.v1") to repoRule,
            http.trend(widgets, null) to "pack is required",
            http.trend(widgets, null, "pack=docs.v1&pack=docs.v1") to "pack must not be repeated",
            http.trend(widgets, "Docs.v1") to packRule,
            http.trend(widgets, ".docs") to packRule,
            http.trend(widgets, "") to packRule,
            http.trend(widgets, "a/b") to packRule,
            http.trend(widgets, "a".repeat(65)) to packRule,
            http.trend(widgets, "docs.v1", "page=0") to "page must be an integer of 1 or more",
            http.trend(widgets, "docs.v1", "pageSize=101") to "pageSize must be an integer from 1 to 100",
        )

        for ((index, case) in bad.withIndex()) {
            val (response, detail) = case
            assertEquals(HttpStatusCode.BadRequest, response.status, "case $index")
            val text = response.bodyAsText()
            assertEquals(detail, Json.decodeFromString(ProblemDetail.serializer(), text).detail, "case $index")
            assertFalse("github" in text || "home" in text, "case $index echoes its input")
        }
        assertEquals(emptyList(), history.calls)
    }

    @Test
    fun `an address of exactly 512 characters is within the bound`() = testApplication {
        val repo = "https://github.com/" + "a".repeat(MAX_REPO_ADDRESS - "https://github.com/".length)

        val response = client().trend(repo, "docs.v1")

        assertEquals(HttpStatusCode.NotFound, response.status)
        assertEquals(1, history.calls.size)
    }
}
