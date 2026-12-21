package ch.nokillswit.anubis

import ch.nokillswit.anubis.github.AttemptJob
import ch.nokillswit.anubis.github.AttemptJobs
import ch.nokillswit.anubis.github.CompletedRun
import ch.nokillswit.anubis.github.GitHubApi
import ch.nokillswit.anubis.github.GitHubException
import ch.nokillswit.anubis.github.GitHubRepo
import ch.nokillswit.anubis.github.GitHubToken
import ch.nokillswit.anubis.github.Job
import ch.nokillswit.anubis.github.KtorGitHub
import ch.nokillswit.anubis.github.MAX_REQUESTS
import ch.nokillswit.anubis.github.PullRequest
import ch.nokillswit.anubis.github.Release
import ch.nokillswit.anubis.github.WorkflowRun
import ch.nokillswit.anubis.http.describeBound
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.client.engine.okhttp.OkHttpConfig
import io.ktor.client.plugins.HttpRedirect
import io.ktor.client.plugins.pluginOrNull
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.time.Duration
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class GitHubTest {
    private val repo = GitHubRepo("liveweird", "hammurabi")
    private val requests = mutableListOf<HttpRequestData>()

    /** A client whose every answer comes from [answers], by request path; an unknown path is a 404. */
    private fun gitHub(
        token: String? = "t0ken",
        status: HttpStatusCode = HttpStatusCode.OK,
        headers: Map<String, String> = emptyMap(),
        answers: Map<String, String> = emptyMap(),
        maxBytes: Int = 16 * 1024 * 1024,
    ): KtorGitHub {
        val engine = MockEngine { request ->
            requests += request
            val body = answers[request.url.encodedPath]
            val responseHeaders = headersOf(*headers.map { (k, v) -> k to listOf(v) }.toTypedArray())
            if (body == null) respond("{}", HttpStatusCode.NotFound, responseHeaders) else respond(body, status, responseHeaders)
        }
        return KtorGitHub(GitHubApi(HttpClient(engine), token, "https://api.test", maxBytes))
    }

    @Test
    fun `a github repo is read from a canonical https address only`() {
        assertEquals(repo, GitHubRepo.of("https://github.com/liveweird/hammurabi"))
        assertEquals("liveweird/hammurabi", repo.toString())
        assertNull(GitHubRepo.of("https://gitlab.com/liveweird/hammurabi"))
        assertNull(GitHubRepo.of("https://github.com/liveweird"))
        assertNull(GitHubRepo.of("/Users/me/Sources/hammurabi"))
    }

    @Test
    fun `a name that could climb out of its path segment, or leave it, is no repo`() {
        listOf(".", "..", "%2e%2e", "%2E%2E", "a%2Fb", "%2F", "a#b", "a?b=1", "a/b", "a b", "a\u0000b", "").forEach { name ->
            assertNull(GitHubRepo.of("https://github.com/liveweird/$name"), name)
        }
        listOf("%2e", "a%2Fb", "x#y", "..").forEach { owner -> assertNull(GitHubRepo.of("https://github.com/$owner/repo"), owner) }
        // Dots inside a name are a name: `.github`, `...`, `a.b`.
        listOf(".github", "...", "a..b", "a.", "x_y-z").forEach { name ->
            assertEquals(GitHubRepo("liveweird", name), GitHubRepo.of("https://github.com/liveweird/$name"), name)
        }
    }

    @Test
    fun `a client sends at most its budget of requests, a release by tag included, and the next is an error that is never sent`() {
        val tags = (1..5).associate {
            "/repos/liveweird/hammurabi/releases/tags/v1.0.$it" to """{"tag_name":"v1.0.$it","published_at":"2026-11-03T10:00:00Z"}"""
        }
        val engine = MockEngine { request ->
            requests += request
            tags[request.url.encodedPath]?.let { respond(it, HttpStatusCode.OK) } ?: respond("{}", HttpStatusCode.NotFound)
        }
        val client = KtorGitHub(GitHubApi(HttpClient(engine), "t0ken", "https://api.test", maxRequests = 3))
        val before = requests.size
        assertNotNull(client.release(repo, "v1.0.1"))
        assertNotNull(client.release(repo, "v1.0.2"))
        assertNull(client.release(repo, "v1.0.9"))
        assertEquals(3, requests.size - before)
        val over = assertFailsWith<GitHubException> { client.release(repo, "v1.0.3") }
        assertEquals("the budget of 3 GitHub requests is used up (asking api.test)", over.message)
        assertFailsWith<GitHubException> { client.defaultBranch(repo) }
        assertEquals(3, requests.size - before)
        assertEquals(3_000, MAX_REQUESTS)
    }

    @Test
    fun `the token is read from its owner-only file, and a missing file means anonymous`() {
        val dir = Files.createTempDirectory("anubis-token")
        val file = dir.resolve("github.token")
        assertNull(GitHubToken.read(file))
        Files.writeString(file, "github_pat_abc\n")
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"))
        assertEquals("github_pat_abc", GitHubToken.read(file))
        // A control character would reach an HTTP library's error message, the token with it.
        listOf("", " \n", "two tokens", "github_pat_abc\u0000", "\u001bgithub_pat_abc", "\uFEFFgithub_pat_abc").forEach { content ->
            Files.writeString(file, content)
            assertEquals(
                "the GitHub token file $file does not hold one token",
                assertFailsWith<IllegalArgumentException> { GitHubToken.read(file) }.message,
            )
        }
    }

    @Test
    fun `a token file others may read, or one that cannot be read, is refused without its content`() {
        val dir = Files.createTempDirectory("anubis-token")
        val shared = dir.resolve("shared.token")
        Files.writeString(shared, "github_pat_abc")
        listOf("rw-r--r--", "rw----r--", "rw--w----", "rwx-----x").forEach { mode ->
            Files.setPosixFilePermissions(shared, PosixFilePermissions.fromString(mode))
            assertEquals(
                "the GitHub token file $shared may be read by others: chmod 600 it",
                assertFailsWith<IllegalArgumentException> { GitHubToken.read(shared) }.message,
                mode,
            )
        }
        val ownerOnly = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))
        val directory = Files.createDirectory(dir.resolve("dir.token"), ownerOnly)
        assertEquals(
            "the GitHub token file $directory cannot be read (IOException)",
            assertFailsWith<IllegalArgumentException> { GitHubToken.read(directory) }.message,
        )
        // A file whose existence cannot be checked is not "no file" (which would mean anonymous): it cannot be read.
        val locked = Files.createDirectory(dir.resolve("locked"), ownerOnly)
        val hidden = Files.writeString(locked.resolve("github.token"), "github_pat_abc")
        Files.setPosixFilePermissions(locked, PosixFilePermissions.fromString("---------"))
        try {
            assertEquals(
                "the GitHub token file $hidden cannot be read (AccessDeniedException)",
                assertFailsWith<IllegalArgumentException> { GitHubToken.read(hidden) }.message,
            )
        } finally {
            Files.setPosixFilePermissions(locked, PosixFilePermissions.fromString("rwx------"))
        }
        // A file system without POSIX permissions (a zip file system here) cannot show the file is owner-only.
        val zip = dir.resolve("secrets.zip")
        FileSystems.newFileSystem(zip, mapOf("create" to "true")).use { zipFs ->
            val inZip = Files.writeString(zipFs.getPath("/github.token"), "github_pat_abc")
            assertEquals(
                "the GitHub token file $inZip is on a file system without owner-only permissions",
                assertFailsWith<IllegalArgumentException> { GitHubToken.read(inZip) }.message,
            )
        }
    }

    @Test
    fun `every call asks the api version with the token, and an anonymous client sends none`() {
        gitHub(answers = mapOf("/repos/liveweird/hammurabi" to """{"default_branch":"master","name":"hammurabi"}""")).defaultBranch(repo)
        gitHub(token = null, answers = mapOf("/repos/liveweird/hammurabi" to """{"default_branch":"main"}""")).defaultBranch(repo)
        val (withToken, anonymous) = requests
        assertEquals("https://api.test/repos/liveweird/hammurabi", withToken.url.toString())
        assertEquals("Bearer t0ken", withToken.headers["Authorization"])
        assertEquals("application/vnd.github+json", withToken.headers["Accept"])
        assertEquals("2022-11-28", withToken.headers["X-GitHub-Api-Version"])
        assertEquals("anubis", withToken.headers["User-Agent"])
        assertNull(anonymous.headers["Authorization"])
    }

    @Test
    fun `the default branch, and a repo that does not exist`() {
        val found = gitHub(answers = mapOf("/repos/liveweird/hammurabi" to """{"default_branch":"master"}"""))
        assertEquals("master", found.defaultBranch(repo))
        assertEquals(
            "GitHub has no repository liveweird/hammurabi, or it is private",
            assertFailsWith<GitHubException> { gitHub().defaultBranch(repo) }.message,
        )
    }

    @Test
    fun `a file is read raw on a ref, and a missing file is null`() {
        val path = "/repos/liveweird/hammurabi/contents/scripts/timings/budgets.json"
        assertEquals("{ raw }", gitHub(answers = mapOf(path to "{ raw }")).file(repo, "scripts/timings/budgets.json", "master"))
        assertEquals("ref=master", requests.single().url.encodedQuery)
        assertEquals("application/vnd.github.raw+json", requests.single().headers["Accept"])
        assertNull(gitHub().file(repo, "scripts/timings/budgets.json", "master"))
    }

    @Test
    fun `successful runs of a workflow on a branch, and a workflow that does not exist`() {
        val path = "/repos/liveweird/hammurabi/actions/workflows/ci.yml/runs"
        val body = """{"total_count":2,"workflow_runs":[{"id":7,"created_at":"2026-12-06T10:00:00Z","status":"completed"},
            {"id":6,"created_at":"2026-12-05T10:00:00Z"}]}"""
        assertEquals(
            listOf(WorkflowRun(7, Instant.parse("2026-12-06T10:00:00Z")), WorkflowRun(6, Instant.parse("2026-12-05T10:00:00Z"))),
            gitHub(answers = mapOf(path to body)).successfulRuns(repo, "ci.yml", "master", 20),
        )
        assertEquals("branch=master&status=success&per_page=20", requests.single().url.encodedQuery)
        assertNull(gitHub().successfulRuns(repo, "quality.yml", "master", 20))
    }

    @Test
    fun `the jobs of a run, unfinished ones included`() {
        val body = """{"jobs":[{"name":"server","conclusion":"success","started_at":"2026-12-06T10:00:00Z",
            "completed_at":"2026-12-06T10:05:00Z"},{"name":"alert","conclusion":"skipped","started_at":null},{"name":"web"}]}"""
        val jobs = gitHub(answers = mapOf("/repos/liveweird/hammurabi/actions/runs/7/jobs" to body)).jobs(repo, 7)
        assertEquals(
            listOf(
                Job("server", "success", Instant.parse("2026-12-06T10:00:00Z"), Instant.parse("2026-12-06T10:05:00Z")),
                Job("alert", "skipped", null, null),
                Job("web", null, null, null),
            ),
            jobs,
        )
        assertEquals("per_page=100", requests.single().url.encodedQuery)
        assertEquals("GitHub answered 404 for /repos/liveweird/hammurabi/actions/runs/8/jobs", assertFailsWith<GitHubException> {
            gitHub().jobs(repo, 8)
        }.message)
    }

    @Test
    fun `the completed runs of a workflow on a branch carry how they ended, and a workflow that does not exist is null`() {
        val path = "/repos/liveweird/hammurabi/actions/workflows/ci.yml/runs"
        val body = """{"total_count":3,"workflow_runs":[
            {"id":7,"created_at":"2026-12-06T10:00:00Z","conclusion":"success","run_attempt":2,"head_sha":"abc",
             "head_branch":"master","event":"push","status":"completed"},
            {"id":6,"created_at":"2026-12-05T10:00:00Z","conclusion":null,"run_attempt":1,"head_sha":"def",
             "head_branch":null,"event":"pull_request","status":"completed"},
            {"id":5,"created_at":"2026-12-04T10:00:00Z","run_attempt":1,"head_sha":"fed","event":"schedule"}]}"""
        assertEquals(
            listOf(
                CompletedRun(7, Instant.parse("2026-12-06T10:00:00Z"), "success", 2, "abc", "master", "push"),
                CompletedRun(6, Instant.parse("2026-12-05T10:00:00Z"), null, 1, "def", null, "pull_request"),
                CompletedRun(5, Instant.parse("2026-12-04T10:00:00Z"), null, 1, "fed", null, "schedule"),
            ),
            gitHub(answers = mapOf(path to body)).completedRuns(repo, "ci.yml", "master", 100),
        )
        assertEquals("branch=master&status=completed&per_page=100", requests.single().url.encodedQuery)
        assertNull(gitHub().completedRuns(repo, "quality.yml", "master", 100))
        val client = gitHub()
        listOf(0, 101).forEach { limit ->
            assertEquals("a run listing is 1 to 100 long", assertFailsWith<IllegalArgumentException> {
                client.completedRuns(repo, "ci.yml", "master", limit)
            }.message)
        }
    }

    @Test
    fun `the jobs of every attempt of a run, each with its first failed or cancelled step and, when a step started, how long it ran`() {
        val body = """{"total_count":6,"jobs":[
            {"name":"server","run_attempt":1,"conclusion":"failure","steps":[{"name":"Set up job","conclusion":"success"},
             {"name":"Build and test","conclusion":"failure"},{"name":"Upload reports","conclusion":"failure"},{"name":"Post"}]},
            {"name":"web","run_attempt":1,"conclusion":"cancelled","started_at":"2026-12-01T10:00:00Z",
             "completed_at":"2026-12-01T10:35:00Z","steps":[{"name":"Checkout","conclusion":"success","started_at":"2026-12-01T10:00:05Z"},
             {"name":"Test","conclusion":"cancelled"},{"name":"Post","conclusion":"cancelled"}]},
            {"name":"images","run_attempt":1,"started_at":"2026-12-01T10:00:00Z"},
            {"name":"server","run_attempt":2,"conclusion":"success","started_at":"2026-12-01T10:40:00Z","completed_at":null,"steps":[]},
            {"name":"queued","run_attempt":1,"conclusion":"cancelled","started_at":"2026-12-01T10:00:00Z",
             "completed_at":"2026-12-01T10:35:00Z","steps":[{"name":"Set up job","conclusion":null,"started_at":null}]},
            {"name":"odd","run_attempt":2,"started_at":"2026-12-01T10:40:00Z","completed_at":"2026-12-01T10:39:00Z"}]}"""
        val jobs = gitHub(answers = mapOf("/repos/liveweird/hammurabi/actions/runs/7/jobs" to body)).attemptJobs(repo, 7)
        assertEquals(
            AttemptJobs(
                6,
                listOf(
                    AttemptJob(1, "server", "failure", "Build and test"),
                    AttemptJob(1, "web", "cancelled", null, Duration.ofMinutes(35), "Test"),
                    AttemptJob(1, "images", null, null),
                    AttemptJob(2, "server", "success", null),
                    AttemptJob(1, "queued", "cancelled", null),
                    AttemptJob(2, "odd", null, null),
                ),
            ),
            jobs,
        )
        assertEquals("filter=all&per_page=100", requests.single().url.encodedQuery)
        assertEquals("GitHub answered 404 for /repos/liveweird/hammurabi/actions/runs/8/jobs", assertFailsWith<GitHubException> {
            gitHub().attemptJobs(repo, 8)
        }.message)
    }

    @Test
    fun `open pull requests by an author come from the issues list, which holds plain issues too`() {
        val body = """[{"number":12,"title":"Bump ktor","created_at":"2026-11-01T08:00:00Z","pull_request":{"url":"https://api.test/x"},
            "user":{"login":"dependabot[bot]"}},{"number":13,"title":"An issue","created_at":"2026-11-02T08:00:00Z"},
            {"number":14,"title":"Null link","created_at":"2026-11-02T09:00:00Z","pull_request":null},
            {"number":15,"title":"Bump vite","created_at":"2026-11-03T08:00:00Z","pull_request":{}}]"""
        val pulls = gitHub(answers = mapOf("/repos/liveweird/hammurabi/issues" to body)).openPullRequests(repo, "dependabot[bot]", 100)
        assertEquals(
            listOf(
                PullRequest(12, "Bump ktor", Instant.parse("2026-11-01T08:00:00Z")),
                PullRequest(15, "Bump vite", Instant.parse("2026-11-03T08:00:00Z")),
            ),
            pulls,
        )
        val request = requests.single()
        assertEquals("dependabot[bot]", request.url.parameters["creator"])
        assertEquals(
            mapOf("creator" to "dependabot[bot]", "state" to "open", "sort" to "created", "direction" to "asc", "per_page" to "100"),
            request.url.parameters.names().associateWith { request.url.parameters[it] },
        )
        val none = gitHub(answers = mapOf("/repos/liveweird/hammurabi/issues" to "[]"))
        assertEquals(emptyList(), none.openPullRequests(repo, "x", 1))
    }

    @Test
    fun `a pull request listing is 1 to 100 long, and a repo that does not exist is a refusal`() {
        listOf(0, 101, -1).forEach { limit ->
            assertEquals(
                "a pull request listing is 1 to 100 long",
                assertFailsWith<IllegalArgumentException> { gitHub().openPullRequests(repo, "dependabot[bot]", limit) }.message,
            )
        }
        assertEquals(
            "GitHub answered 404 for /repos/liveweird/hammurabi/issues",
            assertFailsWith<GitHubException> { gitHub().openPullRequests(repo, "dependabot[bot]", 100) }.message,
        )
    }

    @Test
    fun `the releases of a repo are the published ones in the API's order, drafts and undated ones left out, prereleases flagged`() {
        val body = """[{"tag_name":"v7.0.1","draft":false,"prerelease":false,"published_at":"2026-12-01T10:00:00Z","name":"v7.0.1"},
            {"tag_name":"v2.8.0","published_at":"2026-12-01T11:00:00Z"},
            {"tag_name":"v8.0.0-rc.1","prerelease":true,"published_at":"2026-12-02T10:00:00Z"},
            {"tag_name":"v9.0.0","draft":true,"published_at":"2026-12-03T10:00:00Z"},
            {"tag_name":"v9.0.1","draft":false,"published_at":null}]"""
        val found = gitHub(answers = mapOf("/repos/liveweird/hammurabi/releases" to body)).releases(repo, 100)
        assertEquals(
            listOf(
                Release("v7.0.1", false, Instant.parse("2026-12-01T10:00:00Z")),
                Release("v2.8.0", false, Instant.parse("2026-12-01T11:00:00Z")),
                Release("v8.0.0-rc.1", true, Instant.parse("2026-12-02T10:00:00Z")),
            ),
            found,
        )
        assertEquals("per_page=100", requests.single().url.encodedQuery)
        assertNull(gitHub().releases(repo, 100))
        assertEquals(
            "a release listing is 1 to 100 long",
            assertFailsWith<IllegalArgumentException> { gitHub().releases(repo, 0) }.message,
        )
        assertFailsWith<IllegalArgumentException> { gitHub().releases(repo, 101) }
    }

    @Test
    fun `a release is asked by its tag, and a tag that is no release, or no safe path segment, is null or a refusal`() {
        val path = "/repos/liveweird/hammurabi/releases/tags/v6.3.0"
        val body = """{"tag_name":"v6.3.0","prerelease":false,"published_at":"2026-11-03T10:00:00Z"}"""
        val published = Release("v6.3.0", false, Instant.parse("2026-11-03T10:00:00Z"))
        assertEquals(published, gitHub(answers = mapOf(path to body)).release(repo, "v6.3.0"))
        assertNull(gitHub().release(repo, "v6.3.1"))
        val draft = """{"tag_name":"v6.3.0","draft":true,"published_at":"2026-11-03T10:00:00Z"}"""
        assertNull(gitHub(answers = mapOf(path to draft)).release(repo, "v6.3.0"))
        listOf("", ".", "..", "v1/../../x", "v1?x=1", "v 1", "%2e%2e", "%2F", "v1%2Fv2", "v1#x", "a".repeat(101)).forEach { tag ->
            assertEquals(
                "a release tag is one path segment of letters, digits, '.', '_' and '-'",
                assertFailsWith<IllegalArgumentException> { gitHub().release(repo, tag) }.message,
                tag,
            )
        }
    }

    @Test
    fun `a refusal names the status and the path, and a used-up rate limit says so without echoing the answer`() {
        val path = "/repos/liveweird/hammurabi"
        val forbidden = gitHub(status = HttpStatusCode.Forbidden, answers = mapOf(path to """{"message":"nope"}"""))
        assertEquals("GitHub answered 403 for $path", assertFailsWith<GitHubException> { forbidden.defaultBranch(repo) }.message)
        val limited = gitHub(
            status = HttpStatusCode.Forbidden,
            headers = mapOf("x-ratelimit-remaining" to "0"),
            answers = mapOf(path to """{"message":"API rate limit exceeded for 192.0.2.1."}"""),
        )
        assertEquals(
            "GitHub's API rate limit is used up (403 for $path); a token raises it to 5000 requests an hour",
            assertFailsWith<GitHubException> { limited.defaultBranch(repo) }.message,
        )
        val busy = gitHub(
            status = HttpStatusCode.ServiceUnavailable,
            headers = mapOf("x-ratelimit-remaining" to "4999"),
            answers = mapOf(path to "{}"),
        )
        assertEquals("GitHub answered 503 for $path", assertFailsWith<GitHubException> { busy.defaultBranch(repo) }.message)
    }

    @Test
    fun `an answer one byte over the bound is a GitHubException naming the host and the bound, never the body, one at it is read`() {
        val path = "/repos/liveweird/hammurabi/contents/budgets.json"
        val atBound = "x".repeat(2048)
        assertEquals(atBound, gitHub(answers = mapOf(path to atBound), maxBytes = 2048).file(repo, "budgets.json", "master"))
        val over = assertFailsWith<GitHubException> {
            gitHub(answers = mapOf(path to atBound + "SECRET"), maxBytes = 2048).file(repo, "budgets.json", "master")
        }
        assertEquals("api.test sent an answer over the 2 KiB bound", over.message)
        // The same bound reads every call: the jobs of a run and a listing of pull requests, and a repo's own answer.
        val oneOver = """{"jobs":[]}""" + " ".repeat(2048 - """{"jobs":[]}""".length + 1)
        assertEquals(2049, oneOver.length)
        assertEquals(
            "api.test sent an answer over the 2 KiB bound",
            assertFailsWith<GitHubException> {
                gitHub(answers = mapOf("/repos/liveweird/hammurabi/actions/runs/7/jobs" to oneOver), maxBytes = 2048).jobs(repo, 7)
            }.message,
        )
        val atBoundJobs = gitHub(answers = mapOf("/repos/liveweird/hammurabi/actions/runs/7/jobs" to oneOver.dropLast(1)), maxBytes = 2048)
        assertEquals(emptyList(), atBoundJobs.jobs(repo, 7))
    }

    @Test
    fun `a bound reads for people in whole MiB, whole KiB or bytes`() {
        assertEquals("16 MiB", describeBound(16 * 1024 * 1024))
        assertEquals("64 KiB", describeBound(64 * 1024))
        assertEquals("1000 bytes", describeBound(1000))
    }

    @Test
    fun `the production client follows no redirect, so the token never leaves api-github-com`() {
        assertNotNull(KtorGitHub.connect(null).github)
        val client = KtorGitHub.httpClient()
        assertNull(client.pluginOrNull(HttpRedirect))
        val okHttp = assertNotNull((client.engine.config as OkHttpConfig).preconfigured)
        assertFalse(okHttp.followRedirects)
        assertFalse(okHttp.followSslRedirects)
        assertFalse(okHttp.retryOnConnectionFailure)
        client.close()
    }
}
