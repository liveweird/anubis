package ch.nokillswit.anubis.github

import ch.nokillswit.anubis.ci.CiArtifact
import ch.nokillswit.anubis.ci.CiArtifacts
import ch.nokillswit.anubis.ci.CiArtifactsException
import ch.nokillswit.anubis.ci.CiRun
import ch.nokillswit.anubis.ci.MAX_ARTIFACT_BYTES
import ch.nokillswit.anubis.http.describeBound
import java.security.MessageDigest
import java.util.HexFormat

/**
 * [CiArtifacts] on GitHub Actions, over the [GitHub] client (the default branch) and the [actions] artifacts (the budget, the
 * bounds, the memo and the one outbound transport are theirs): the artifacts of a given name whose run succeeded, was a push (never
 * a pull request's) and built the default branch of the repo itself (a fork's branch of the same name is not it), newest first. The
 * listing is the newest [LISTED] artifacts of that name; at most [MAX_RUN_LOOKUPS] of them (those of the default branch, expired
 * ones skipped) are confirmed against their run, newest first, each only when the reader gets to it, and a confirmed one is
 * downloaded then. Before the download its listed size is held to [MAX_ARTIFACT_BYTES], and after it the bytes are held to the
 * SHA-256 digest GitHub lists, when it lists one.
 */
class GitHubArtifacts(private val github: GitHub, private val actions: GitHubActionsArtifacts) : CiArtifacts {
    override val ci = "github-actions"

    override fun serves(address: String): Boolean = GitHubRepo.of(address) != null

    override fun recent(address: String, name: String): Sequence<CiArtifact> {
        val repo = GitHubRepo.of(address) ?: return emptySequence()
        return sequence {
            val branch = guarded { github.defaultBranch(repo) }
            val candidates = guarded { actions.artifacts(repo, name, LISTED) }.orEmpty()
                .filter { !it.expired && it.headBranch == branch }
                .sortedWith(compareByDescending<WorkflowArtifact> { it.createdAt }.thenByDescending { it.id })
                .mapNotNull { artifact -> artifact.runId?.let { artifact to it } }
                .take(MAX_RUN_LOOKUPS)
            // Lazy: a run is looked up, and its artifact downloaded, only when the reader asks for the next one.
            yieldAll(
                candidates.asSequence().mapNotNull { (artifact, runId) ->
                    guarded { actions.runDetails(repo, runId) }?.takeIf { isTheBranchsOwnPush(it, branch, repo) }
                        ?.let { guarded { download(repo, artifact, it) } }
                },
            )
        }
    }

    /** A GitHub failure is a CI failure of the seam's kind; the cause is kept, the message is GitHub's own constant text. */
    private fun <T> guarded(call: () -> T): T = try {
        call()
    } catch (e: GitHubException) {
        throw CiArtifactsException(e.message, e)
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
        /** The newest artifacts of the name that are listed: a repo uploads one per run, so twenty are weeks of runs. */
        const val LISTED = 20

        /** How many runs are looked up to find one that was a successful push: a pull request's artifacts sit among the newest. */
        const val MAX_RUN_LOOKUPS = 5
        const val SHA256 = "sha256:"
    }
}
