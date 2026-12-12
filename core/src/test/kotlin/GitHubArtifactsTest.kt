package ch.nokillswit.anubis

import ch.nokillswit.anubis.ci.CiArtifactsException
import ch.nokillswit.anubis.ci.MAX_ARTIFACT_BYTES
import ch.nokillswit.anubis.github.GitHub
import ch.nokillswit.anubis.github.GitHubActionsArtifacts
import ch.nokillswit.anubis.github.GitHubArtifacts
import ch.nokillswit.anubis.github.GitHubException
import ch.nokillswit.anubis.github.GitHubRepo
import ch.nokillswit.anubis.github.RunDetails
import ch.nokillswit.anubis.github.WorkflowArtifact
import kotlinx.serialization.SerializationException
import java.security.MessageDigest
import java.time.Instant
import java.time.format.DateTimeParseException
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
    private val limit = "limit 20"

    /** The artifact of run [run]: its id is the run's id plus 1000. */
    private fun artifact(run: Long, expired: Boolean = false, expiresAt: Instant? = null) =
        WorkflowArtifact(run + 1000, "anubis-reports", 3, expired, day.plusSeconds(run), null, expiresAt)

    private fun push(
        id: Long,
        conclusion: String? = "success",
        event: String = "push",
        branch: String? = "main",
        repo: String? = "LiveWeird/Hammurabi",
    ) = RunDetails(id, branch, "sha$id", event, conclusion, repo)

    /** Every run in [runs] has an artifact, unless it is named in [without]. */
    private fun github(vararg runs: RunDetails, without: Set<Long> = emptySet(), offBranch: Set<String> = emptySet()) =
        FakeActionsArtifacts(
            runs.toList(),
            runs.filter { it.id !in without }.associate { it.id to listOf(artifact(it.id)) },
            offBranch = offBranch,
        )

    private fun recent(actions: GitHubActionsArtifacts) = GitHubArtifacts(FakeGitHub(), actions).recent(address, "anubis-reports")

    private fun newest(actions: GitHubActionsArtifacts) = recent(actions).firstOrNull()

    private fun failure(actions: GitHubActionsArtifacts) = assertFailsWith<CiArtifactsException> { recent(actions).toList() }

    @Test
    fun `the newest artifact of a successful push to the default branch is downloaded, with the run it came from`() {
        val fake = github(push(30), push(20), push(10))
        val found = assertNotNull(newest(fake))
        assertContentEquals(bytes, found.bytes)
        assertEquals(30, found.run.id)
        assertEquals("sha30", found.run.sha)
        assertEquals(day.plusSeconds(30), found.run.createdAt)
        assertEquals("https://github.com/liveweird/hammurabi/actions/runs/30", found.run.url)
        assertEquals(
            listOf(
                "runs liveweird/hammurabi main $limit",
                "artifacts liveweird/hammurabi 30 anubis-reports",
                "on-branch liveweird/hammurabi main sha30",
                "download liveweird/hammurabi 1030 max $MAX_ARTIFACT_BYTES",
            ),
            fake.asked,
        )
    }

    @Test
    fun `a run is skipped that failed, was no push, built another branch or came from a fork, whatever the listing says`() {
        // GitHub filters the listing; the client does not rely on it: a run that slipped through is still not the default branch's.
        val listing = object : FakeActionsArtifacts(
            listOf(
                push(60, conclusion = "failure"), push(50, event = "pull_request"), push(40, repo = "someone/hammurabi"),
                push(35, repo = null), push(30, conclusion = null), push(25, branch = "feature"), push(20, branch = null), push(10),
            ),
            (listOf(60L, 50, 40, 35, 30, 25, 20, 10)).associateWith { listOf(artifact(it)) },
        ) {
            override fun pushRuns(repo: GitHubRepo, branch: String, limit: Int): List<RunDetails>? {
                asked += "runs $repo $branch limit $limit"
                return runs
            }
        }
        val found = assertNotNull(newest(listing))
        assertEquals(10, found.run.id)
        assertEquals("runs liveweird/hammurabi main $limit", listing.asked.first())
        assertEquals(1, listing.asked.count { it.startsWith("artifacts") }, "only the run that qualifies is asked for its artifact")
    }

    @Test
    fun `every confirmed run's artifact is offered newest first, and a run is looked up and downloaded only when it is read`() {
        val fake = github(push(30), push(20), push(10))
        val runs = recent(fake)
        assertEquals(emptyList(), fake.asked, "nothing is asked before the sequence is read")
        assertEquals(listOf(30L, 20L), runs.take(2).map { it.run.id }.toList())
        assertEquals(
            listOf(
                "runs liveweird/hammurabi main $limit",
                "artifacts liveweird/hammurabi 30 anubis-reports", "on-branch liveweird/hammurabi main sha30",
                "download liveweird/hammurabi 1030 max $MAX_ARTIFACT_BYTES",
                "artifacts liveweird/hammurabi 20 anubis-reports", "on-branch liveweird/hammurabi main sha20",
                "download liveweird/hammurabi 1020 max $MAX_ARTIFACT_BYTES",
            ),
            fake.asked,
        )
        assertEquals(listOf(30L, 20L, 10L), recent(github(push(30), push(20), push(10))).map { it.run.id }.toList())
    }

    @Test
    fun `thirty pull request and branch runs newer than the default branch's push cannot crowd it out`() {
        val noise = (100L..130L).map { push(it, event = "pull_request", branch = "feature-$it") } +
            (131L..140L).map { push(it, branch = "release") }
        val fake = github(*noise.toTypedArray(), push(10))
        assertEquals(10, assertNotNull(newest(fake)).run.id)
        assertEquals(
            listOf("runs liveweird/hammurabi main $limit", "artifacts liveweird/hammurabi 10 anubis-reports"),
            fake.asked.take(2),
        )
        assertEquals(1, fake.asked.count { it.startsWith("artifacts") })
    }

    @Test
    fun `a fork's branch named like the default branch is not the default branch's run, and its artifact is never asked for`() {
        val fake = github(push(40, repo = "someone/hammurabi"), push(30, repo = "someone/Hammurabi"), push(10))
        assertEquals(10, assertNotNull(newest(fake)).run.id)
        assertEquals(listOf("artifacts liveweird/hammurabi 10 anubis-reports"), fake.asked.filter { it.startsWith("artifacts") })
    }

    @Test
    fun `a tag named like the default branch is skipped, as its commit is not on the branch, and nothing of it is downloaded`() {
        val fake = github(push(40), push(30), push(10), offBranch = setOf("sha40", "sha30"))
        assertEquals(10, assertNotNull(newest(fake)).run.id)
        assertEquals(
            listOf("sha40", "sha30", "sha10").map { "on-branch liveweird/hammurabi main $it" },
            fake.asked.filter { it.startsWith("on-branch") },
        )
        assertEquals(listOf("download liveweird/hammurabi 1010 max $MAX_ARTIFACT_BYTES"), fake.asked.filter { it.startsWith("download") })
        assertNull(newest(github(push(40), offBranch = setOf("sha40"))))
    }

    @Test
    fun `a run without an artifact is passed, and at most five runs are asked for theirs, newest first`() {
        val fake = github(push(80), push(70), push(60), push(50), push(40), push(30), without = setOf(80L, 70, 60, 50, 40))
        assertNull(newest(fake))
        assertEquals((listOf(80L, 70, 60, 50, 40)).map { "artifacts liveweird/hammurabi $it anubis-reports" }, fake.asked.drop(1))
        // The sixth newest is out of reach; the fifth is the last that is looked at.
        val fifth = github(push(80), push(70), push(60), push(50), push(40), without = setOf(80L, 70, 60, 50))
        assertEquals(40, assertNotNull(newest(fifth)).run.id)
    }

    @Test
    fun `when only expired artifacts are found the failure says the newest expired, with its date, and an older live one is still read`() {
        val expiry = Instant.parse("2026-12-01T03:00:00Z")
        val only = FakeActionsArtifacts(
            listOf(push(30), push(20), push(10)),
            mapOf(
                30L to listOf(artifact(30, expired = true, expiresAt = expiry)),
                20L to listOf(artifact(20, expired = true, expiresAt = expiry.plusSeconds(86_400))),
            ),
        )
        assertEquals("the newest default-branch anubis-reports artifact expired on 2026-12-01", failure(only).message)
        val unknown = FakeActionsArtifacts(listOf(push(30)), mapOf(30L to listOf(artifact(30, expired = true))))
        assertEquals(
            "the newest default-branch anubis-reports artifact has expired (it was uploaded on 2026-12-10)",
            failure(unknown).message,
        )
        // A live artifact before or after an expired one is the one that is read, and nothing fails.
        val older = FakeActionsArtifacts(
            listOf(push(30), push(20)),
            mapOf(30L to listOf(artifact(30, expired = true, expiresAt = expiry)), 20L to listOf(artifact(20))),
        )
        assertEquals(listOf(20L), recent(older).map { it.run.id }.toList())
        val newer = FakeActionsArtifacts(
            listOf(push(30), push(20)),
            mapOf(30L to listOf(artifact(30)), 20L to listOf(artifact(20, expired = true, expiresAt = expiry))),
        )
        assertEquals(listOf(30L), recent(newer).map { it.run.id }.toList())
    }

    @Test
    fun `a run with an expired and a live artifact of the name offers the newest live one`() {
        val both = FakeActionsArtifacts(
            listOf(push(30)),
            mapOf(30L to listOf(artifact(30, expired = true), artifact(30).copy(id = 5), artifact(30).copy(id = 6, createdAt = day))),
            bytes = mapOf(5L to byteArrayOf(1, 2, 3)),
        )
        assertEquals(day.plusSeconds(30), assertNotNull(newest(both)).run.createdAt)
    }

    @Test
    fun `no run, no listing and a repo that is not GitHub's are empty, not an error`() {
        assertNull(newest(FakeActionsArtifacts(emptyList())))
        assertNull(newest(FakeActionsArtifacts(null)))
        assertNull(newest(FakeActionsArtifacts(listOf(push(10)), artifacts = emptyMap())))
        val none = FakeActionsArtifacts()
        val gitlab = "https://gitlab.com/liveweird/hammurabi"
        assertEquals(emptyList(), GitHubArtifacts(FakeGitHub(), none).recent(gitlab, "anubis-reports").toList())
        assertEquals(emptyList(), none.asked)
        assertEquals("github-actions", GitHubArtifacts(FakeGitHub(), none).ci)
        assertTrue(GitHubArtifacts(FakeGitHub(), none).serves(address))
        assertFalse(GitHubArtifacts(FakeGitHub(), none).serves("https://gitlab.com/liveweird/hammurabi"))
        assertFalse(GitHubArtifacts(FakeGitHub(), none).serves("/Users/me/hammurabi"))
    }

    @Test
    fun `an artifact over the size bound is refused before anything is downloaded, one at it is read`() {
        val sized = { size: Long -> FakeActionsArtifacts(listOf(push(10)), mapOf(10L to listOf(artifact(10).copy(sizeBytes = size)))) }
        val over = sized(MAX_ARTIFACT_BYTES + 1L)
        assertEquals(
            "the artifact of run 10 is 33554433 bytes, over the 32 MiB bound",
            assertFailsWith<CiArtifactsException> { newest(over) }.message,
        )
        assertFalse(over.asked.any { it.startsWith("download") })
        assertNotNull(newest(sized(MAX_ARTIFACT_BYTES.toLong())))
    }

    @Test
    fun `the SHA-256 digest GitHub lists is checked, another kind of digest is not`() {
        val sha = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))
        val digested = { digest: String? ->
            FakeActionsArtifacts(listOf(push(10)), mapOf(10L to listOf(artifact(10).copy(digest = digest))))
        }
        assertNotNull(newest(digested("sha256:$sha")))
        assertNotNull(newest(digested("md5:0000")))
        assertNotNull(newest(digested(null)))
        listOf("sha256:${"0".repeat(64)}", "sha256:", "sha256:${sha.uppercase()}").forEach { digest ->
            assertEquals(
                "the artifact of run 10 does not match the SHA-256 digest GitHub lists for it",
                assertFailsWith<CiArtifactsException> { newest(digested(digest)) }.message,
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
        val compare = object : FakeActionsArtifacts(listOf(push(10)), mapOf(10L to listOf(artifact(10)))) {
            override fun isOnBranch(repo: GitHubRepo, branch: String, sha: String): Boolean = throw GitHubException("GitHub answered 502")
        }
        assertEquals("GitHub answered 502", failure(compare).message)
    }

    @Test
    fun `an answer that is not what the API documents is the constant failure, whatever the parser said`() {
        val constant = "GitHub's answer about the artifact is not what its API documents"
        val broken = { thrown: Exception ->
            object : FakeActionsArtifacts(listOf(push(10)), mapOf(10L to listOf(artifact(10)))) {
                override fun runArtifacts(repo: GitHubRepo, runId: Long, name: String): List<WorkflowArtifact>? = throw thrown
            }
        }
        val json = failure(broken(SerializationException("Unexpected JSON token at offset 7: {\"secret\":1}")))
        assertEquals(constant, json.message)
        assertNull(json.cause)
        val time = failure(broken(DateTimeParseException("Text '2026-13-45' could not be parsed", "2026-13-45", 0)))
        assertEquals(constant, time.message)
        assertNull(time.cause)
    }
}

/** A [FakeGitHub] that a test overrides one method of. */
internal open class GitHubDouble : GitHub by FakeGitHub()
