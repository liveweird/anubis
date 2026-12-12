package ch.nokillswit.anubis

import ch.nokillswit.anubis.github.GitHubActionsArtifacts
import ch.nokillswit.anubis.github.GitHubRepo
import ch.nokillswit.anubis.github.RunDetails
import ch.nokillswit.anubis.github.WorkflowArtifact

/**
 * GitHub's runs as the repo holds them, every event and every branch, newest first (null: no such repository); the artifacts of
 * each run by run id and the bytes of each artifact by id; the commits that are not on the default branch ([offBranch]). Like
 * GitHub, the listing of runs filters by branch, event and success before it takes its limit, and a run's artifacts by name. A
 * download of an artifact that is not here is a failure of the test. Every question asked is kept in [asked].
 */
internal open class FakeActionsArtifacts(
    val runs: List<RunDetails>? = emptyList(),
    val artifacts: Map<Long, List<WorkflowArtifact>> = emptyMap(),
    val bytes: Map<Long, ByteArray> = artifacts.values.flatten().associate { it.id to byteArrayOf(1, 2, 3) },
    val offBranch: Set<String> = emptySet(),
) : GitHubActionsArtifacts {
    val asked = mutableListOf<String>()

    override fun pushRuns(repo: GitHubRepo, branch: String, limit: Int): List<RunDetails>? {
        asked += "runs $repo $branch limit $limit"
        return runs?.filter { it.headBranch == branch && it.event == "push" && it.conclusion == "success" }?.take(limit)
    }

    override fun runArtifacts(repo: GitHubRepo, runId: Long, name: String): List<WorkflowArtifact>? {
        asked += "artifacts $repo $runId $name"
        return artifacts[runId]?.filter { it.name == name }
    }

    override fun isOnBranch(repo: GitHubRepo, branch: String, sha: String): Boolean {
        asked += "on-branch $repo $branch $sha"
        return sha !in offBranch
    }

    override fun downloadArtifact(repo: GitHubRepo, artifactId: Long, maxBytes: Int): ByteArray {
        asked += "download $repo $artifactId max $maxBytes"
        return bytes.getValue(artifactId)
    }
}
