package ch.nokillswit.anubis.github

import ch.nokillswit.anubis.ci.CiArtifact
import ch.nokillswit.anubis.ci.CiArtifacts
import ch.nokillswit.anubis.ci.CiArtifactsException
import ch.nokillswit.anubis.ci.CiRun
import ch.nokillswit.anubis.ci.MAX_ARTIFACT_BYTES
import ch.nokillswit.anubis.http.describeBound
import kotlinx.serialization.SerializationException
import java.security.MessageDigest
import java.time.Instant
import java.time.format.DateTimeParseException
import java.util.HexFormat

/**
 * [CiArtifacts] on GitHub Actions, over the [GitHub] client (the default branch) and the [actions] artifacts (the budget, the
 * bounds, the memo and the one outbound transport are theirs). The look-up starts from the default branch, not from the artifacts:
 * its newest [RUNS_LISTED] successful push runs are listed (one request), those that built that branch of the repo itself are kept
 * (a fork's branch of the same name is not it), and each one's own artifact of the name is asked for (at most [MAX_RUN_LOOKUPS]
 * runs, newest first, each only when the reader gets to it), so what pull requests, other branches and tags upload cannot crowd the
 * default branch's out. An artifact that has not expired is downloaded only after the run's commit is shown to be on the default
 * branch (one comparison: a tag can be named like the branch, and its run says `push` and the branch's name too). Before the
 * download its listed size is held to [MAX_ARTIFACT_BYTES], and after it the bytes are held to the SHA-256 digest GitHub lists, when
 * it lists one. When the runs have artifacts but every one has expired, the failure says so, with the date.
 */
class GitHubArtifacts(private val github: GitHub, private val actions: GitHubActionsArtifacts) : CiArtifacts {
    override val ci = "github-actions"

    override fun serves(address: String): Boolean = GitHubRepo.of(address) != null

    override fun recent(address: String, name: String): Sequence<CiArtifact> {
        val repo = GitHubRepo.of(address) ?: return emptySequence()
        return sequence {
            val branch = guarded { github.defaultBranch(repo) }
            val runs = guarded { actions.pushRuns(repo, branch, RUNS_LISTED) }.orEmpty()
                .filter { isTheBranchsOwnPush(it, branch, repo) }
                .take(MAX_RUN_LOOKUPS)
            var offered = 0
            var expired: WorkflowArtifact? = null
            // Lazy: a run is looked up, and its artifact downloaded, only when the reader asks for the next one.
            for (run in runs) {
                val listed = guarded { actions.runArtifacts(repo, run.id, name) }.orEmpty().filter { it.name == name }
                val live = listed.filter { !it.expired }.maxByOrNull { it.createdAt }
                if (live == null) {
                    expired = expired ?: listed.firstOrNull()
                } else if (guarded { actions.isOnBranch(repo, branch, run.headSha) }) {
                    offered++
                    yield(guarded { download(repo, live, run) })
                }
            }
            expired?.takeIf { offered == 0 }?.let { throw CiArtifactsException(expiredText(name, it)) }
        }
    }

    /**
     * A GitHub failure is a CI failure of the seam's kind (the cause is kept, the message is GitHub's own constant text), and so is
     * an answer that is no valid JSON or time (constant text, nothing of the answer in it).
     */
    private fun <T> guarded(call: () -> T): T = try {
        call()
    } catch (e: GitHubException) {
        throw CiArtifactsException(e.message, e)
    } catch (ignored: SerializationException) {
        throw CiArtifactsException(MALFORMED)
    } catch (ignored: DateTimeParseException) {
        throw CiArtifactsException(MALFORMED)
    }

    private fun expiredText(name: String, artifact: WorkflowArtifact): String {
        val date = { at: Instant -> at.toString().substringBefore('T') }
        val expiresAt = artifact.expiresAt
        return if (expiresAt != null) {
            "the newest default-branch $name artifact expired on ${date(expiresAt)}"
        } else {
            "the newest default-branch $name artifact has expired (it was uploaded on ${date(artifact.createdAt)})"
        }
    }

    private fun isTheBranchsOwnPush(run: RunDetails, branch: String, repo: GitHubRepo): Boolean =
        run.conclusion == "success" && run.event == "push" && run.headBranch == branch &&
            run.headRepository.equals(repo.toString(), ignoreCase = true)

    private fun download(repo: GitHubRepo, artifact: WorkflowArtifact, run: RunDetails): CiArtifact {
        if (artifact.sizeBytes > MAX_ARTIFACT_BYTES) {
            throw CiArtifactsException(
                "the artifact of run ${run.id} is ${artifact.sizeBytes} bytes, over the ${describeBound(MAX_ARTIFACT_BYTES)} bound",
            )
        }
        val bytes = actions.downloadArtifact(repo, artifact.id, MAX_ARTIFACT_BYTES)
        val expected = artifact.digest?.takeIf { it.startsWith(SHA256) }?.removePrefix(SHA256)
        if (expected != null && sha256(bytes) != expected) {
            throw CiArtifactsException("the artifact of run ${run.id} does not match the SHA-256 digest GitHub lists for it")
        }
        // Built here, not taken from the answer: nothing the API sent ends up in an address.
        return CiArtifact(CiRun(run.id, run.headSha, artifact.createdAt, "https://github.com/$repo/actions/runs/${run.id}"), bytes)
    }

    private fun sha256(bytes: ByteArray): String =
        HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))

    private companion object {
        /** The newest successful push runs of the default branch that are listed: a repo's pushes to it are days of runs. */
        const val RUNS_LISTED = 20

        /** How many of those runs are asked for their artifact: enough to pass a run that uploaded none, never more. */
        const val MAX_RUN_LOOKUPS = 5
        const val SHA256 = "sha256:"
        const val MALFORMED = "GitHub's answer about the artifact is not what its API documents"
    }
}
