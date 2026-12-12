package ch.nokillswit.anubis

import ch.nokillswit.anubis.ci.CiArtifactsException
import ch.nokillswit.anubis.ci.MAX_ARTIFACT_BYTES
import ch.nokillswit.anubis.github.GitHub
import ch.nokillswit.anubis.github.GitHubArtifacts
import ch.nokillswit.anubis.github.GitHubException
import ch.nokillswit.anubis.github.GitHubRepo
import ch.nokillswit.anubis.github.RunDetails
import ch.nokillswit.anubis.github.WorkflowArtifact
import java.security.MessageDigest
import java.time.Instant
import java.util.HexFormat
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GitHubArtifactsTest {
    private val address = "https://github.com/liveweird/hammurabi"
    private val bytes = byteArrayOf(1, 2, 3)
    private val day = Instant.parse("2026-12-10T12:00:00Z")

    private fun artifact(id: Long, run: Long? = id * 10) =
        WorkflowArtifact(id, "anubis-reports", 3, false, day.plusSeconds(id), null, run, "main")

    private fun push(id: Long, conclusion: String? = "success", event: String = "push", branch: String? = "main") =
        id to RunDetails(id, branch, "sha$id", event, conclusion, "LiveWeird/Hammurabi")

    private fun github(artifacts: List<WorkflowArtifact>?, runs: Map<Long, RunDetails>) =
        FakeActionsArtifacts(artifacts, runs, artifacts.orEmpty().associate { it.id to bytes })

    private fun recent(actions: FakeActionsArtifacts) = GitHubArtifacts(FakeGitHub(), actions).recent(address, "anubis-reports")

    private fun newest(actions: FakeActionsArtifacts) = recent(actions).firstOrNull()

    @Test
    fun `the newest artifact of a successful push to the default branch is downloaded, with the run it came from`() {
        val fake = github(listOf(artifact(1), artifact(3), artifact(2)), mapOf(push(10), push(20), push(30)))
        val found = assertNotNull(newest(fake))
        assertContentEquals(bytes, found.bytes)
        assertEquals(30, found.run.id)
        assertEquals("sha30", found.run.sha)
        assertEquals(day.plusSeconds(3), found.run.createdAt)
        assertEquals("https://github.com/liveweird/hammurabi/actions/runs/30", found.run.url)
        assertEquals(
            listOf(
                "artifacts liveweird/hammurabi anubis-reports limit 20",
                "run liveweird/hammurabi 30",
                "download liveweird/hammurabi 3 max $MAX_ARTIFACT_BYTES",
            ),
            fake.asked,
        )
    }

    @Test
    fun `an artifact is skipped that expired, was built on another branch, or whose run failed, was a pull request or came from a fork`() {
        val artifacts = listOf(
            artifact(9).copy(expired = true), artifact(8).copy(headBranch = "feature"), artifact(7).copy(headBranch = null), artifact(6),
            artifact(5), artifact(4), artifact(3), artifact(2, run = null), artifact(1),
        )
        val fork = push(40).second.copy(headRepository = "someone/hammurabi")
        val runs = mapOf(
            push(60, conclusion = "failure"), push(50, event = "pull_request"), 40L to fork, push(30, conclusion = null), push(10),
        )
        // Artifact 2 names no run, so the fifth look-up (of 3, 4, 5, 6 and then 1) finds the one run that qualifies.
        val found = assertNotNull(newest(github(artifacts, runs)))
        assertEquals(10, found.run.id)
    }

    @Test
    fun `every confirmed run's artifact is offered newest first, and a run is looked up and downloaded only when it is read`() {
        val fake = github(listOf(artifact(1), artifact(2), artifact(3)), mapOf(push(10), push(20), push(30)))
        val runs = recent(fake)
        assertEquals(emptyList(), fake.asked, "nothing is asked before the sequence is read")
        assertEquals(listOf(30L, 20L), runs.take(2).map { it.run.id }.toList())
        assertEquals(
            listOf(
                "artifacts liveweird/hammurabi anubis-reports limit 20",
                "run liveweird/hammurabi 30", "download liveweird/hammurabi 3 max $MAX_ARTIFACT_BYTES",
                "run liveweird/hammurabi 20", "download liveweird/hammurabi 2 max $MAX_ARTIFACT_BYTES",
            ),
            fake.asked,
        )
        val all = github(listOf(artifact(1), artifact(2), artifact(3)), mapOf(push(10), push(20), push(30)))
        assertEquals(listOf(30L, 20L, 10L), recent(all).map { it.run.id }.toList())
    }

    @Test
    fun `a run that built another branch than the artifact's listing says, or no repository, is not the default branch's push`() {
        val runs = mapOf(push(10, branch = "feature"), 20L to push(20).second.copy(headRepository = null), push(30, branch = null))
        assertNull(newest(github(listOf(artifact(1), artifact(2), artifact(3)), runs)))
    }

    @Test
    fun `at most five runs are looked up, newest first`() {
        val artifacts = (1L..8L).map { artifact(it) }
        val fake = github(artifacts, mapOf(push(10)))
        assertNull(newest(fake))
        assertEquals((8L downTo 4L).map { "run liveweird/hammurabi ${it * 10}" }, fake.asked.filter { it.startsWith("run ") })
        // The sixth newest is out of reach even when it is the one that qualifies.
        assertNotNull(newest(github((1L..5L).map { artifact(it) }, mapOf(push(10)))))
    }

    @Test
    fun `no artifact, no listing and a repo that is not GitHub's are null, not an error`() {
        assertNull(newest(github(emptyList(), emptyMap())))
        assertNull(newest(github(null, emptyMap())))
        val gitlab = "https://gitlab.com/liveweird/hammurabi"
        assertEquals(emptyList(), GitHubArtifacts(FakeGitHub(), FakeActionsArtifacts()).recent(gitlab, "anubis-reports").toList())
        assertEquals("github-actions", GitHubArtifacts(FakeGitHub(), FakeActionsArtifacts()).ci)
        assertTrue(GitHubArtifacts(FakeGitHub(), FakeActionsArtifacts()).serves(address))
        assertFalse(GitHubArtifacts(FakeGitHub(), FakeActionsArtifacts()).serves("https://gitlab.com/liveweird/hammurabi"))
        assertFalse(GitHubArtifacts(FakeGitHub(), FakeActionsArtifacts()).serves("/Users/me/hammurabi"))
    }

    @Test
    fun `an artifact over the size bound is refused before anything is downloaded, one at it is read`() {
        val over = github(listOf(artifact(1).copy(sizeBytes = MAX_ARTIFACT_BYTES + 1L)), mapOf(push(10)))
        assertEquals(
            "the artifact of run 10 is 33554433 bytes, over the 32 MiB bound",
            assertFailsWith<CiArtifactsException> { newest(over) }.message,
        )
        assertFalse(over.asked.any { it.startsWith("download") })
        assertNotNull(newest(github(listOf(artifact(1).copy(sizeBytes = MAX_ARTIFACT_BYTES.toLong())), mapOf(push(10)))))
    }

    @Test
    fun `the SHA-256 digest GitHub lists is checked, another kind of digest is not`() {
        val sha = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))
        assertNotNull(newest(github(listOf(artifact(1).copy(digest = "sha256:$sha")), mapOf(push(10)))))
        assertNotNull(newest(github(listOf(artifact(1).copy(digest = "md5:0000")), mapOf(push(10)))))
        assertNotNull(newest(github(listOf(artifact(1)), mapOf(push(10)))))
        listOf("sha256:${"0".repeat(64)}", "sha256:", "sha256:${sha.uppercase()}").forEach { digest ->
            assertEquals(
                "the artifact of run 10 does not match the SHA-256 digest GitHub lists for it",
                assertFailsWith<CiArtifactsException> { newest(github(listOf(artifact(1).copy(digest = digest)), mapOf(push(10)))) }
                    .message,
                digest,
            )
        }
    }

    @Test
    fun `a refusal of GitHub is a CiArtifactsException with its message, and the cause kept`() {
        val failing = object : GitHubDouble() {
            override fun defaultBranch(repo: GitHubRepo): String =
                throw GitHubException("GitHub answered 503 for /repos/liveweird/hammurabi")
        }
        val failure = assertFailsWith<CiArtifactsException> {
            GitHubArtifacts(failing, FakeActionsArtifacts()).recent(address, "anubis-reports").first()
        }
        assertEquals("GitHub answered 503 for /repos/liveweird/hammurabi", failure.message)
        assertTrue(failure.cause is GitHubException)
    }
}

/** A [FakeGitHub] that a test overrides one method of. */
internal open class GitHubDouble : GitHub by FakeGitHub()
