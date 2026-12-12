package ch.nokillswit.anubis

import ch.nokillswit.anubis.github.GitHubActionsArtifacts
import ch.nokillswit.anubis.github.GitHubRepo
import ch.nokillswit.anubis.github.MemoGitHubArtifacts
import ch.nokillswit.anubis.github.RunDetails
import ch.nokillswit.anubis.github.WorkflowArtifact
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class MemoGitHubArtifactsTest {
    private val repo = GitHubRepo("liveweird", "hammurabi")
    private val shouting = GitHubRepo("LiveWeird", "Hammurabi")
    private val other = GitHubRepo("liveweird", "anubis")

    private class Counting : GitHubActionsArtifacts {
        val calls = AtomicInteger()

        override fun pushRuns(repo: GitHubRepo, branch: String, limit: Int): List<RunDetails>? {
            calls.incrementAndGet()
            return listOf(RunDetails(limit.toLong(), branch, "abc", "push", "success", "$repo")).takeIf { branch != "missing" }
        }

        override fun runArtifacts(repo: GitHubRepo, runId: Long, name: String): List<WorkflowArtifact>? {
            calls.incrementAndGet()
            return listOf(WorkflowArtifact(runId, name, 1, false, Instant.EPOCH, null)).takeIf { runId != 0L }
        }

        override fun isOnBranch(repo: GitHubRepo, branch: String, sha: String): Boolean {
            calls.incrementAndGet()
            return sha == "abc"
        }

        override fun downloadArtifact(repo: GitHubRepo, artifactId: Long, maxBytes: Int): ByteArray {
            calls.incrementAndGet()
            return byteArrayOf(1, 2)
        }
    }

    @Test
    fun `a run listing, a run's artifacts and a comparison are asked once, whatever the case of the repo, and by their arguments`() {
        val delegate = Counting()
        val memo = MemoGitHubArtifacts(delegate)
        repeat(3) {
            assertEquals(
                listOf(RunDetails(20, "main", "abc", "push", "success", "liveweird/hammurabi")),
                memo.pushRuns(repo, "main", 20),
            )
            assertEquals(
                listOf(WorkflowArtifact(5, "anubis-reports", 1, false, Instant.EPOCH, null)),
                memo.runArtifacts(shouting, 5, "anubis-reports"),
            )
            assertEquals(true, memo.isOnBranch(shouting, "main", "abc"))
        }
        assertEquals(3, delegate.calls.get())
        memo.pushRuns(repo, "main", 5)
        memo.pushRuns(repo, "other", 20)
        memo.pushRuns(other, "main", 20)
        memo.runArtifacts(repo, 6, "anubis-reports")
        memo.runArtifacts(repo, 5, "other")
        memo.runArtifacts(other, 5, "anubis-reports")
        memo.isOnBranch(repo, "other", "abc")
        memo.isOnBranch(repo, "main", "def")
        memo.isOnBranch(other, "main", "abc")
        assertEquals(12, delegate.calls.get())
        repeat(2) {
            assertNull(memo.pushRuns(repo, "missing", 20))
            assertNull(memo.runArtifacts(repo, 0, "anubis-reports"))
            assertEquals(false, memo.isOnBranch(repo, "main", "zzz"))
        }
        assertEquals(15, delegate.calls.get())
    }

    @Test
    fun `an artifact's bytes are never kept, each download reaches GitHub`() {
        val delegate = Counting()
        val memo = MemoGitHubArtifacts(delegate)
        repeat(3) { assertEquals(listOf<Byte>(1, 2), memo.downloadArtifact(repo, 9, 100).toList()) }
        assertEquals(3, delegate.calls.get())
    }
}
