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

        override fun artifacts(repo: GitHubRepo, name: String, limit: Int): List<WorkflowArtifact>? {
            calls.incrementAndGet()
            return listOf(WorkflowArtifact(limit.toLong(), name, 1, false, Instant.EPOCH, null, 1, "main")).takeIf { name != "missing" }
        }

        override fun runDetails(repo: GitHubRepo, runId: Long): RunDetails? {
            calls.incrementAndGet()
            return RunDetails(runId, "master", "abc", "push", "success", "$repo").takeIf { runId != 0L }
        }

        override fun downloadArtifact(repo: GitHubRepo, artifactId: Long, maxBytes: Int): ByteArray {
            calls.incrementAndGet()
            return byteArrayOf(1, 2)
        }
    }

    @Test
    fun `a listing and a run are asked once, whatever the case of the repo, and by their arguments`() {
        val delegate = Counting()
        val memo = MemoGitHubArtifacts(delegate)
        repeat(3) {
            assertEquals(
                listOf(WorkflowArtifact(20, "anubis-reports", 1, false, Instant.EPOCH, null, 1, "main")),
                memo.artifacts(repo, "anubis-reports", 20),
            )
            assertEquals(RunDetails(5, "master", "abc", "push", "success", "LiveWeird/Hammurabi"), memo.runDetails(shouting, 5))
        }
        assertEquals(2, delegate.calls.get())
        memo.artifacts(repo, "anubis-reports", 5)
        memo.artifacts(repo, "other", 20)
        memo.artifacts(other, "anubis-reports", 20)
        memo.runDetails(repo, 6)
        memo.runDetails(other, 5)
        assertEquals(7, delegate.calls.get())
        repeat(2) {
            assertNull(memo.artifacts(repo, "missing", 20))
            assertNull(memo.runDetails(repo, 0))
        }
        assertEquals(9, delegate.calls.get())
    }

    @Test
    fun `an artifact's bytes are never kept, each download reaches GitHub`() {
        val delegate = Counting()
        val memo = MemoGitHubArtifacts(delegate)
        repeat(3) { assertEquals(listOf<Byte>(1, 2), memo.downloadArtifact(repo, 9, 100).toList()) }
        assertEquals(3, delegate.calls.get())
    }
}
