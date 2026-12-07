package ch.nokillswit.anubis

import ch.nokillswit.anubis.github.GitHub
import ch.nokillswit.anubis.github.GitHubException
import ch.nokillswit.anubis.github.GitHubRepo
import ch.nokillswit.anubis.github.Job
import ch.nokillswit.anubis.github.MemoGitHub
import ch.nokillswit.anubis.github.PullRequest
import ch.nokillswit.anubis.github.WorkflowRun
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertSame

class MemoGitHubTest {
    private val repo = GitHubRepo("liveweird", "hammurabi")
    private val other = GitHubRepo("liveweird", "anubis")

    /** A GitHub that counts its calls, answers from its arguments, fails for a repo called `broken`, and waits on [gate]. */
    private class Counting(private val gate: CountDownLatch? = null) : GitHub {
        val calls = AtomicInteger()
        val failure = GitHubException("GitHub answered 503 for /x")

        private fun <T> count(repo: GitHubRepo, answer: T): T {
            calls.incrementAndGet()
            gate?.await(WAIT_SECONDS, TimeUnit.SECONDS)
            if (repo.name == "broken") throw failure
            return answer
        }

        override fun defaultBranch(repo: GitHubRepo) = count(repo, "master")

        override fun file(repo: GitHubRepo, path: String, ref: String): String? = count(repo, path.takeIf { it != "missing" })

        override fun successfulRuns(repo: GitHubRepo, workflow: String, branch: String, limit: Int): List<WorkflowRun>? =
            count(repo, listOf(WorkflowRun(limit.toLong(), Instant.EPOCH)).takeIf { workflow != "missing.yml" })

        override fun jobs(repo: GitHubRepo, runId: Long): List<Job> = count(repo, listOf(Job("n$runId", null, null, null)))

        override fun openPullRequests(repo: GitHubRepo, author: String, limit: Int): List<PullRequest> =
            count(repo, listOf(PullRequest(limit, author, Instant.EPOCH)))
    }

    @Test
    fun `two identical calls reach GitHub once, whatever the call`() {
        val delegate = Counting()
        val memo = MemoGitHub(delegate)
        repeat(2) {
            assertEquals("master", memo.defaultBranch(repo))
            assertEquals("a.json", memo.file(repo, "a.json", "master"))
            assertEquals(listOf(WorkflowRun(20, Instant.EPOCH)), memo.successfulRuns(repo, "ci.yml", "master", 20))
            assertEquals(listOf(Job("n7", null, null, null)), memo.jobs(repo, 7))
            assertEquals(listOf(PullRequest(100, "dependabot[bot]", Instant.EPOCH)), memo.openPullRequests(repo, "dependabot[bot]", 100))
        }
        assertEquals(5, delegate.calls.get())
    }

    @Test
    fun `calls that differ in any argument are different questions, and a null answer is remembered too`() {
        val delegate = Counting()
        val memo = MemoGitHub(delegate)
        memo.defaultBranch(repo)
        memo.defaultBranch(other)
        assertEquals(2, delegate.calls.get())
        memo.file(repo, "a.json", "master")
        memo.file(repo, "a.json", "main")
        memo.file(repo, "b.json", "master")
        assertEquals(5, delegate.calls.get())
        memo.successfulRuns(repo, "ci.yml", "master", 20)
        memo.successfulRuns(repo, "ci.yml", "master", 30)
        memo.successfulRuns(repo, "quality.yml", "master", 20)
        memo.jobs(repo, 1)
        memo.jobs(repo, 2)
        memo.openPullRequests(repo, "dependabot[bot]", 1)
        memo.openPullRequests(repo, "dependabot[bot]", 2)
        memo.openPullRequests(repo, "someone", 1)
        assertEquals(13, delegate.calls.get())
        repeat(2) {
            assertNull(memo.file(repo, "missing", "master"))
            assertNull(memo.successfulRuns(repo, "missing.yml", "master", 20))
        }
        assertEquals(15, delegate.calls.get())
    }

    @Test
    fun `a failure is remembered and thrown again, the same exception, without asking again`() {
        val delegate = Counting()
        val memo = MemoGitHub(delegate)
        val broken = GitHubRepo("liveweird", "broken")
        val first = assertFailsWith<GitHubException> { memo.defaultBranch(broken) }
        val second = assertFailsWith<GitHubException> { memo.defaultBranch(broken) }
        assertSame(delegate.failure, first)
        assertSame(first, second)
        assertEquals(1, delegate.calls.get())
        assertEquals("master", memo.defaultBranch(repo))
    }

    @Test
    fun `an unexpected exception is a failure to remember too`() {
        var calls = 0
        val bad = object : GitHub by Counting() {
            override fun jobs(repo: GitHubRepo, runId: Long): List<Job> {
                calls++
                error("odd")
            }
        }
        val memo = MemoGitHub(bad)
        repeat(2) { assertEquals("odd", assertFailsWith<IllegalStateException> { memo.jobs(repo, 1) }.message) }
        assertEquals(1, calls)
    }

    @Test
    fun `two threads asking the same question at once make one request`() {
        val gate = CountDownLatch(1)
        val delegate = Counting(gate)
        val memo = MemoGitHub(delegate)
        val pool = Executors.newFixedThreadPool(2)
        try {
            val answers = List(2) { pool.submit<String> { memo.defaultBranch(repo) } }
            // Both are in: one holds the request, the other waits for it.
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS)
            while (delegate.calls.get() == 0 && System.nanoTime() < deadline) Thread.sleep(1)
            gate.countDown()
            assertEquals(listOf("master", "master"), answers.map { it.get(WAIT_SECONDS, TimeUnit.SECONDS) })
            assertEquals(1, delegate.calls.get())
        } finally {
            pool.shutdownNow()
        }
    }

    private companion object {
        const val WAIT_SECONDS = 10L
    }
}
