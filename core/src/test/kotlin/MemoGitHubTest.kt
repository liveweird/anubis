package ch.nokillswit.anubis

import ch.nokillswit.anubis.github.AttemptJobs
import ch.nokillswit.anubis.github.CompletedRun
import ch.nokillswit.anubis.github.GitHub
import ch.nokillswit.anubis.github.GitHubException
import ch.nokillswit.anubis.github.GitHubRepo
import ch.nokillswit.anubis.github.Job
import ch.nokillswit.anubis.github.MemoGitHub
import ch.nokillswit.anubis.github.PullRequest
import ch.nokillswit.anubis.github.Release
import ch.nokillswit.anubis.github.WorkflowRun
import java.io.InterruptedIOException
import java.time.Instant
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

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

        override fun completedRuns(repo: GitHubRepo, workflow: String, branch: String, limit: Int): List<CompletedRun>? {
            val run = CompletedRun(limit.toLong(), Instant.EPOCH, "success", 1, "abc", branch, "push")
            return count(repo, listOf(run).takeIf { workflow != "missing.yml" })
        }

        override fun attemptJobs(repo: GitHubRepo, runId: Long): AttemptJobs = count(repo, AttemptJobs(runId.toInt(), emptyList()))

        override fun openPullRequests(repo: GitHubRepo, author: String, limit: Int): List<PullRequest> =
            count(repo, listOf(PullRequest(limit, author, Instant.EPOCH)))

        override fun releases(repo: GitHubRepo, limit: Int): List<Release>? =
            count(repo, listOf(Release("v$limit", false, Instant.EPOCH)).takeIf { repo.name != "unreleased" })

        override fun release(repo: GitHubRepo, tag: String): Release? =
            count(repo, Release(tag, false, Instant.EPOCH).takeIf { tag != "v0" })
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
            val run = CompletedRun(100, Instant.EPOCH, "success", 1, "abc", "master", "push")
            assertEquals(listOf(run), memo.completedRuns(repo, "ci.yml", "master", 100))
            assertEquals(AttemptJobs(7, emptyList()), memo.attemptJobs(repo, 7))
            val pulls = memo.openPullRequests(repo, "dependabot[bot]", 100)
            assertEquals(listOf(PullRequest(100, "dependabot[bot]", Instant.EPOCH)), pulls)
            assertEquals(listOf(Release("v100", false, Instant.EPOCH)), memo.releases(repo, 100))
            assertEquals(Release("v1.2.3", false, Instant.EPOCH), memo.release(repo, "v1.2.3"))
        }
        assertEquals(9, delegate.calls.get())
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
        memo.releases(repo, 50)
        memo.releases(repo, 100)
        memo.releases(other, 100)
        memo.release(repo, "v1")
        memo.release(repo, "v2")
        memo.release(other, "v1")
        memo.completedRuns(repo, "ci.yml", "master", 100)
        memo.completedRuns(repo, "ci.yml", "master", 50)
        memo.completedRuns(repo, "e2e.yml", "master", 100)
        memo.attemptJobs(repo, 1)
        memo.attemptJobs(repo, 2)
        assertEquals(24, delegate.calls.get())
        repeat(2) {
            assertNull(memo.file(repo, "missing", "master"))
            assertNull(memo.successfulRuns(repo, "missing.yml", "master", 20))
            assertNull(memo.completedRuns(repo, "missing.yml", "master", 100))
            assertNull(memo.releases(GitHubRepo("liveweird", "unreleased"), 100))
            assertNull(memo.release(repo, "v0"))
        }
        assertEquals(29, delegate.calls.get())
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
    fun `an interruption or a cancellation is no answer, so the next asker asks again and gets the real one`() {
        listOf(InterruptedException("timed out"), InterruptedIOException("timed out"), CancellationException("timed out")).forEach { stop ->
            var calls = 0
            val delegate = object : GitHub by Counting() {
                override fun defaultBranch(repo: GitHubRepo): String {
                    calls++
                    if (calls == 1) throw stop
                    return "master"
                }
            }
            val memo = MemoGitHub(delegate)
            assertSame(stop, assertFailsWith<Exception> { memo.defaultBranch(repo) })
            // A thread that was interrupted stays interrupted for whoever called; this one is the test's own, so clear it.
            assertEquals(stop !is CancellationException, Thread.interrupted(), stop.javaClass.simpleName)
            assertEquals("master", memo.defaultBranch(repo))
            assertEquals("master", memo.defaultBranch(repo))
            assertEquals(2, calls)
        }
    }

    @Test
    fun `a second asker waits for the first request, and both get its answer`() {
        val gate = CountDownLatch(1)
        val delegate = Counting(gate)
        val memo = MemoGitHub(delegate)
        val pool = Executors.newFixedThreadPool(2)
        try {
            val ready = CountDownLatch(2)
            val go = CountDownLatch(1)
            val threads = ConcurrentLinkedQueue<Thread>()
            val answers = List(2) {
                pool.submit<String> {
                    threads += Thread.currentThread()
                    // Both are about to ask before either does.
                    ready.countDown()
                    go.await(WAIT_SECONDS, TimeUnit.SECONDS)
                    memo.defaultBranch(repo)
                }
            }
            assertTrue(ready.await(WAIT_SECONDS, TimeUnit.SECONDS))
            go.countDown()
            // One is in the request, held by the gate; the other is blocked on the first one's answer.
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS)
            while (threads.none { it.state == Thread.State.BLOCKED } && System.nanoTime() < deadline) Thread.sleep(1)
            assertTrue(threads.any { it.state == Thread.State.BLOCKED }, "the second asker never waited")
            assertEquals(1, delegate.calls.get())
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
