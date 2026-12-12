package ch.nokillswit.anubis

import ch.nokillswit.anubis.github.GitHubActionsArtifacts
import ch.nokillswit.anubis.github.GitHubRepo
import ch.nokillswit.anubis.github.RunDetails
import ch.nokillswit.anubis.github.WorkflowArtifact

/**
 * The artifacts GitHub lists (null: no such repository), the details of each run by id, and the bytes of each artifact by id. A
 * download of an artifact that is not here is a failure of the test. Every question asked is kept in [asked].
 */
internal class FakeActionsArtifacts(
    val listed: List<WorkflowArtifact>? = emptyList(),
    val runs: Map<Long, RunDetails> = emptyMap(),
    val bytes: Map<Long, ByteArray> = emptyMap(),
) : GitHubActionsArtifacts {
    val asked = mutableListOf<String>()

    override fun artifacts(repo: GitHubRepo, name: String, limit: Int): List<WorkflowArtifact>? {
        asked += "artifacts $repo $name limit $limit"
        return listed?.filter { it.name == name }?.take(limit)
    }

    override fun runDetails(repo: GitHubRepo, runId: Long): RunDetails? {
        asked += "run $repo $runId"
        return runs[runId]
    }

    override fun downloadArtifact(repo: GitHubRepo, artifactId: Long, maxBytes: Int): ByteArray {
        asked += "download $repo $artifactId max $maxBytes"
        return bytes.getValue(artifactId)
    }
}
