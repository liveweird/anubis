package ch.nokillswit.anubis

import ch.nokillswit.anubis.github.GitHubApi
import ch.nokillswit.anubis.github.GitHubException
import ch.nokillswit.anubis.github.GitHubRepo
import ch.nokillswit.anubis.github.KtorGitHubArtifacts
import ch.nokillswit.anubis.github.RunDetails
import ch.nokillswit.anubis.github.WorkflowArtifact
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandler
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.HttpRequestTimeoutException
import io.ktor.client.request.HttpRequestData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.utils.io.ByteReadChannel
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.time.Instant
import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull

/** The three calls of an artifact over a mock wire: the API's listing and run, and the download through its one redirect. */
class GitHubArtifactTransportTest {
    private val repo = GitHubRepo("liveweird", "hammurabi")
    private val api = mutableListOf<HttpRequestData>()
    private val blob = mutableListOf<HttpRequestData>()
    private val signed =
        "https://productionresultssa7.blob.core.windows.net/actions-results/a1b2?sig=SECRET%2Bsig%3D&se=2026-12-12T12%3A00%3A00Z&sp=r"
    private val zipPath = "/repos/liveweird/hammurabi/actions/artifacts/9/zip"
    private val refusalOfAddress =
        "GitHub sent the artifact download to an address Anubis does not read from (only productionresultssa<digits>.blob.core.windows.net)"

    private fun redirectTo(location: String?): MockRequestHandler = {
        respond("", HttpStatusCode.Found, if (location == null) headersOf() else headersOf(HttpHeaders.Location, location))
    }

    private fun storing(bytes: ByteArray = byteArrayOf(1, 2, 3)): MockRequestHandler =
        { respond(bytes, HttpStatusCode.OK) }

    /** A client whose API answers by [apiAnswer] and whose storage by [storage], over two engines, as production has two clients. */
    private fun github(
        apiAnswer: MockRequestHandler,
        storage: MockRequestHandler = storing(),
        maxRequests: Int = 100,
        token: String? = "t0ken",
    ): KtorGitHubArtifacts {
        val apiEngine = MockEngine { request ->
            api += request
            apiAnswer(request)
        }
        val blobEngine = MockEngine { request ->
            blob += request
            storage(request)
        }
        // Production's clients follow no redirect (`KtorGitHub.httpClient`); the mock's default would.
        val api = GitHubApi(HttpClient(apiEngine) { followRedirects = false }, token, "https://api.test", maxRequests = maxRequests)
        return KtorGitHubArtifacts(api, HttpClient(blobEngine) { followRedirects = false })
    }

    private fun failing(thrown: Exception): MockRequestHandler = { throw thrown }

    private fun failure(github: KtorGitHubArtifacts, max: Int = 1024) =
        assertFailsWith<GitHubException> { github.downloadArtifact(repo, 9, max) }

    @Test
    fun `an artifact is the redirect's one address, read without the token, and both requests are the budget's`() {
        val github = github(redirectTo(signed), maxRequests = 2)
        assertContentEquals(byteArrayOf(1, 2, 3), github.downloadArtifact(repo, 9, 1024))
        val (apiRequest) = api
        assertEquals("https://api.test$zipPath", apiRequest.url.toString())
        assertEquals("Bearer t0ken", apiRequest.headers["Authorization"])
        assertEquals("2022-11-28", apiRequest.headers["X-GitHub-Api-Version"])
        val (blobRequest) = blob
        assertEquals("productionresultssa7.blob.core.windows.net", blobRequest.url.host)
        assertEquals(listOf("SECRET+sig="), blobRequest.url.parameters.getAll("sig"))
        // The signature is over the query as GitHub wrote it: it reaches the storage byte for byte.
        assertEquals(signed, blobRequest.url.toString())
        assertNull(blobRequest.headers["Authorization"], "the token never goes to the storage")
        assertNull(blobRequest.headers["X-GitHub-Api-Version"])
        assertEquals("anubis", blobRequest.headers["User-Agent"])
        assertEquals("identity", blobRequest.headers["Accept-Encoding"], "no content encoding: the bytes counted are the bytes read")
        // Two requests spent the budget of two: the next call is refused before it is sent.
        assertEquals("the budget of 2 GitHub requests is used up (asking api.test)", failure(github).message)
        assertEquals(1, api.size)
        assertEquals(1, blob.size)
    }

    @Test
    fun `an anonymous client sends no authorization to either host`() {
        github(redirectTo(signed), token = null).downloadArtifact(repo, 9, 1024)
        assertNull(api.single().headers["Authorization"])
        assertNull(blob.single().headers["Authorization"])
    }

    @Test
    fun `the budget that ends between the two requests stops the second before it is sent`() {
        val github = github(redirectTo(signed), maxRequests = 1)
        assertEquals("the budget of 1 GitHub requests is used up (asking api.test)", failure(github).message)
        assertEquals(1, api.size)
        assertEquals(emptyList(), blob)
    }

    @Test
    fun `the storage host is exactly GitHub's results account, in any case, and nothing else is requested`() {
        listOf(
            "http://productionresultssa7.blob.core.windows.net/x?sig=1",
            "https://productionresultssa7.blob.core.windows.net:443/x?sig=1",
            "https://productionresultssa7.blob.core.windows.net:8443/x?sig=1",
            "https://user@productionresultssa7.blob.core.windows.net/x?sig=1",
            "https://user:pass@productionresultssa7.blob.core.windows.net/x?sig=1",
            "https://productionresultssa7.blob.core.windows.net@evil.example/x?sig=1",
            "https://productionresultssa7.blob.core.windows.net.evil.example/x?sig=1",
            "https://evilproductionresultssa7.blob.core.windows.net/x?sig=1",
            "https://productionresultssa.blob.core.windows.net/x?sig=1",
            "https://productionresultssa12345.blob.core.windows.net/x?sig=1",
            "https://productionresultssaX.blob.core.windows.net/x?sig=1",
            "https://productionresultssa7.blob.core.windows.net.evil.example",
            "https://productionresultssa7.blob.core.windows.net",
            "https://productionresultssa7.blob.core.windows.net?sig=1",
            "https://productionresultssa7.blob.core.windows.net\\@evil.example/x",
            "https://productionresultssa7.blob.core.windows.net/x y",
            "https://productionresultssa7.blob.core.windows.net/x\u0000",
            "https://productionresultssa7.blob.core.windows.net/x\n",
            "https://productionresultssa7.blob.core.windows.net/é",
            "https://productionresultssa7.blob.core.windows.net/x?sig=%zz",
            "https://productionresultssa7.blob.core.windows.net/x?sig=%2",
            "https://productionresultssa7.blob.core.windows.net/x?sig=%",
            "https://productionresultssa7.blob.core.windows.net/x?sig=%%41",
            "https://productionresultssa7.blob.core.windows.net/x%?sig=1",
            "https://productionresultssa7.blob.core.windows.net/x?sig=%g1&se=1",
            "https://evil.example/x?sig=1",
            "https://github.com/liveweird/hammurabi",
            "ftp://productionresultssa7.blob.core.windows.net/x",
            "//productionresultssa7.blob.core.windows.net/x",
            "/relative/path",
            "",
            "https://productionresultssa7.blob.core.windows.net/" + "x".repeat(8 * 1024),
        ).forEach { location ->
            val refused = failure(github(redirectTo(location)))
            assertEquals(refusalOfAddress, refused.message, location.take(80))
            assertNull(refused.cause)
        }
        assertEquals(emptyList(), blob, "nothing was sent to any of them")
        failure(github(redirectTo(null)))
        assertEquals(emptyList(), blob)
        // An escape of two hexadecimal digits, in either case, is read.
        github(redirectTo("https://productionresultssa7.blob.core.windows.net/a%2fb?sig=%2B%2b%3D%aF")).downloadArtifact(repo, 9, 1024)
        assertEquals(1, blob.size)
        // Case does not matter to a host, and an address just under the bound is read.
        github(redirectTo("HTTPS://ProductionResultsSA42.Blob.Core.Windows.Net/a?sig=1")).downloadArtifact(repo, 9, 1024)
        val long = "https://productionresultssa1234.blob.core.windows.net/" + "x".repeat(8 * 1024 - 60)
        github(redirectTo(long)).downloadArtifact(repo, 9, 1024)
        // Thousands of escapes are read without a deep recursion.
        val escapes = "https://productionresultssa1.blob.core.windows.net/" + "%41".repeat(2_700)
        github(redirectTo(escapes)).downloadArtifact(repo, 9, 1024)
        assertEquals(4, blob.size)
    }

    @Test
    fun `the answer of the storage is read only when it is a 200, and a second redirect is never followed`() {
        val onward = headersOf(HttpHeaders.Location, "https://evil.example/x")
        val moved = github(redirectTo(signed), { respond("", HttpStatusCode.Found, onward) })
        assertEquals("productionresultssa7.blob.core.windows.net answered 302 for the artifact", failure(moved).message)
        assertEquals(1, blob.size)
        val gone = github(redirectTo(signed), { respond("<Error>", HttpStatusCode.Forbidden) })
        assertEquals("productionresultssa7.blob.core.windows.net answered 403 for the artifact", failure(gone).message)
    }

    @Test
    fun `a failure of the storage request names the host and never the signed address, nor keeps the cause`() {
        val broken = github(redirectTo(signed), failing(IOException("connect to $signed failed")))
        val refused = failure(broken)
        assertEquals("productionresultssa7.blob.core.windows.net could not be reached (IOException)", refused.message)
        assertNull(refused.cause)
        // Not an IOException: whatever the engine or a library throws is reported by its class alone, its message and cause dropped.
        val parser = github(redirectTo(signed), failing(IllegalArgumentException("Illegal escape in $signed", IOException(signed))))
        val unparsed = failure(parser)
        assertEquals("productionresultssa7.blob.core.windows.net could not be reached (IllegalArgumentException)", unparsed.message)
        assertNull(unparsed.cause)
        assertFalse(unparsed.stackTraceToString().contains("sig="))
        val timedOut = github(redirectTo(signed), failing(HttpRequestTimeoutException(signed, 30_000)))
        val late = failure(timedOut)
        assertEquals("productionresultssa7.blob.core.windows.net could not be reached (HttpRequestTimeoutException)", late.message)
        assertFalse(late.message.orEmpty().contains("sig="))
        assertNull(late.cause)
    }

    @Test
    fun `an interruption or a cancellation in the storage request is rethrown as it is, never read as the host being down`() {
        listOf<Exception>(InterruptedException("stop"), InterruptedIOException("stop"), CancellationException("stop")).forEach { thrown ->
            val cut = github(redirectTo(signed), failing(thrown))
            // Inside the coroutine machinery the exception may be a copy of the same class, so the class is what is compared.
            val seen = assertFailsWith<Exception> { cut.downloadArtifact(repo, 9, 1024) }
            assertEquals(thrown.javaClass, seen.javaClass)
            assertFalse(seen is GitHubException)
            assertEquals(seen !is CancellationException, Thread.interrupted(), "the flag is restored for an interruption, not for a cancel")
        }
        // A socket's time-out is an InterruptedIOException as well, but no interruption: the host is named, the flag stays clear.
        val slow = github(redirectTo(signed), failing(SocketTimeoutException("slow")))
        assertEquals("productionresultssa7.blob.core.windows.net could not be reached (SocketTimeoutException)", failure(slow).message)
        assertFalse(Thread.interrupted())
    }

    @Test
    fun `an artifact over the bound is refused by its announced length without reading it, or by its body, and one at the bound is read`() {
        val announced = github(
            redirectTo(signed),
            { respond(ByteArray(10), HttpStatusCode.OK, headersOf(HttpHeaders.ContentLength, "1025")) },
        )
        assertEquals("productionresultssa7.blob.core.windows.net sent an artifact over the 1 KiB bound", failure(announced).message)
        val streamed = github(
            redirectTo(signed),
            { respond(ByteReadChannel(ByteArray(1025)), HttpStatusCode.OK, headersOf()) },
        )
        assertEquals("productionresultssa7.blob.core.windows.net sent an artifact over the 1 KiB bound", failure(streamed).message)
        val exact = github(redirectTo(signed), storing(ByteArray(1024)))
        assertEquals(1024, exact.downloadArtifact(repo, 9, 1024).size)
        val exactStreamed = github(redirectTo(signed), { respond(ByteReadChannel(ByteArray(1024)), HttpStatusCode.OK, headersOf()) })
        assertEquals(1024, exactStreamed.downloadArtifact(repo, 9, 1024).size)
    }

    @Test
    fun `the API's answer to the download is a redirect, or a refusal that names the artifact or the status`() {
        assertEquals(
            "GitHub has no artifact 9 of liveweird/hammurabi (it expired, or was deleted)",
            failure(github({ respond("{}", HttpStatusCode.NotFound) })).message,
        )
        assertEquals(
            "GitHub has no artifact 9 of liveweird/hammurabi (it expired, or was deleted)",
            failure(github({ respond("{}", HttpStatusCode.Gone) })).message,
        )
        assertEquals("GitHub answered 503 for $zipPath", failure(github({ respond("{}", HttpStatusCode.ServiceUnavailable) })).message)
        assertEquals("GitHub answered 200 for $zipPath", failure(github({ respond("PK", HttpStatusCode.OK) })).message)
        assertEquals(
            "GitHub's API rate limit is used up (403 for $zipPath); a token raises it to 5000 requests an hour",
            failure(github({ respond("{}", HttpStatusCode.Forbidden, headersOf("x-ratelimit-remaining", "0")) })).message,
        )
        assertEquals(emptyList(), blob)
    }

    @Test
    fun `the push runs of a branch are listed as GitHub filters them, with the repository their branch lives in`() {
        val body = """{"total_count":3,"workflow_runs":[
            {"id":30,"head_branch":"master","head_sha":"abc123","event":"push","conclusion":"success","status":"completed",
             "head_repository":{"full_name":"liveweird/hammurabi","private":false},"html_url":"https://github.com/x"},
            {"id":20,"head_branch":null,"head_sha":"def","event":"push","conclusion":null,"head_repository":{}},
            {"id":10,"head_sha":"fed","event":"push"}
        ]}"""
        val runs = github({ respond(body, HttpStatusCode.OK) }).pushRuns(repo, "master", 20)
        assertEquals(
            listOf(
                RunDetails(30, "master", "abc123", "push", "success", "liveweird/hammurabi"),
                RunDetails(20, null, "def", "push", null, null),
                RunDetails(10, null, "fed", "push", null, null),
            ),
            runs,
        )
        val request = api.single()
        assertEquals("/repos/liveweird/hammurabi/actions/runs", request.url.encodedPath)
        assertEquals("branch=master&event=push&status=success&per_page=20", request.url.encodedQuery)
        assertEquals("Bearer t0ken", request.headers["Authorization"])
    }

    @Test
    fun `a branch with odd characters is sent as a query value, a repo that does not exist has no runs, and a listing is 1 to 100`() {
        github({ respond("""{"workflow_runs":[]}""", HttpStatusCode.OK) }).pushRuns(repo, "a&b=c#d e", 5)
        assertEquals("branch=a%26b%3Dc%23d+e&event=push&status=success&per_page=5", api.single().url.encodedQuery)
        assertNull(github({ respond("{}", HttpStatusCode.NotFound) }).pushRuns(repo, "main", 20))
        val github = github({ respond("""{"workflow_runs":[]}""", HttpStatusCode.OK) })
        assertEquals(emptyList(), github.pushRuns(repo, "main", 100))
        listOf(0, 101, -1).forEach { limit ->
            val refused = assertFailsWith<IllegalArgumentException> { github.pushRuns(repo, "main", limit) }
            assertEquals("a run listing is 1 to 100 long", refused.message)
        }
    }

    @Test
    fun `the artifacts of a run are listed with their times, expired ones too, and one without a creation time is dropped`() {
        val body = """{"total_count":3,"artifacts":[
            {"id":3,"name":"anubis-reports","size_in_bytes":1440000,"expired":false,"created_at":"2026-12-11T10:00:00Z",
             "expires_at":"2026-12-25T10:00:00Z","digest":"sha256:abc","workflow_run":{"id":30,"head_branch":"master","head_sha":"x"}},
            {"id":2,"name":"anubis-reports","size_in_bytes":5,"expired":true,"created_at":"2026-12-10T10:00:00Z"},
            {"id":1,"name":"anubis-reports","size_in_bytes":5,"created_at":null},
            {"id":0,"name":"anubis-reports","size_in_bytes":5,"created_at":"2026-12-01T00:00:00Z","digest":null,"expires_at":null}
        ]}"""
        val listed = github({ respond(body, HttpStatusCode.OK) }).runArtifacts(repo, 30, "anubis-reports")
        assertEquals(
            listOf(
                WorkflowArtifact(
                    3, "anubis-reports", 1_440_000, false, Instant.parse("2026-12-11T10:00:00Z"), "sha256:abc",
                    Instant.parse("2026-12-25T10:00:00Z"),
                ),
                WorkflowArtifact(2, "anubis-reports", 5, true, Instant.parse("2026-12-10T10:00:00Z"), null),
                WorkflowArtifact(0, "anubis-reports", 5, false, Instant.parse("2026-12-01T00:00:00Z"), null),
            ),
            listed,
        )
        val request = api.single()
        assertEquals("/repos/liveweird/hammurabi/actions/runs/30/artifacts", request.url.encodedPath)
        assertEquals("name=anubis-reports", request.url.encodedQuery)
        assertEquals("Bearer t0ken", request.headers["Authorization"])
    }

    @Test
    fun `a run that does not exist has no artifacts, and a name is a plain one`() {
        assertNull(github({ respond("{}", HttpStatusCode.NotFound) }).runArtifacts(repo, 30, "anubis-reports"))
        val github = github({ respond("""{"artifacts":[]}""", HttpStatusCode.OK) })
        assertEquals(emptyList(), github.runArtifacts(repo, 30, "anubis-reports"))
        listOf("", "a b", "a/b", "a&b=1", "../x", "x".repeat(101)).forEach { name ->
            assertEquals(
                "an artifact name is letters, digits, '.', '_' and '-'",
                assertFailsWith<IllegalArgumentException> { github.runArtifacts(repo, 30, name) }.message,
                name,
            )
        }
    }

    @Test
    fun `a commit is on the branch when GitHub's comparison says it is behind or identical, and nothing else`() {
        val sha = "0123456789abcdef0123456789abcdef01234567"
        val compare = { status: String -> github({ respond("""{"status":"$status","ahead_by":0,"commits":[]}""", HttpStatusCode.OK) }) }
        assertEquals(true, compare("behind").isOnBranch(repo, "main", sha))
        assertEquals(true, compare("identical").isOnBranch(repo, "main", sha))
        assertEquals(false, compare("ahead").isOnBranch(repo, "main", sha))
        assertEquals(false, compare("diverged").isOnBranch(repo, "main", sha))
        val request = api.first()
        assertEquals("/repos/liveweird/hammurabi/compare/main...$sha", request.url.encodedPath)
        assertEquals("per_page=1", request.url.encodedQuery)
        assertEquals(4, api.size)
        // A commit GitHub does not know, a comparison with nothing in common (404), is not on the branch.
        assertEquals(false, github({ respond("{}", HttpStatusCode.NotFound) }).isOnBranch(repo, "main", sha))
        assertEquals("GitHub answered 500 for /repos/liveweird/hammurabi/compare/main...$sha", assertFailsWith<GitHubException> {
            github({ respond("{}", HttpStatusCode.InternalServerError) }).isOnBranch(repo, "main", sha)
        }.message)
    }

    @Test
    fun `a branch is encoded into the path of the comparison, and a commit that is not hexadecimal is never sent`() {
        val sha = "0123456789abcdef0123456789abcdef01234567"
        github({ respond("""{"status":"identical"}""", HttpStatusCode.OK) }).isOnBranch(repo, "feat/a#b c?d%", sha)
        assertEquals("/repos/liveweird/hammurabi/compare/feat/a%23b%20c%3Fd%25...$sha", api.single().url.encodedPath)
        assertEquals("per_page=1", api.single().url.encodedQuery)
        api.clear()
        val never = github({ respond("""{"status":"identical"}""", HttpStatusCode.OK) })
        listOf("", "abc", "../x", "0123456789abcdef0123456789abcdef0123456", "0123456789abcdef0123456789abcdef0123456g", "$sha/x", "$sha\n")
            .forEach { assertEquals(false, never.isOnBranch(repo, "main", it), it) }
        assertEquals(emptyList(), api)
    }
}
