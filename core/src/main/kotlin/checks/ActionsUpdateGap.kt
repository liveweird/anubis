package ch.nokillswit.anubis.checks

import ch.nokillswit.anubis.github.GitHub
import ch.nokillswit.anubis.github.KtorGitHub
import ch.nokillswit.anubis.model.Check
import ch.nokillswit.anubis.model.CheckContext
import ch.nokillswit.anubis.model.CheckId
import ch.nokillswit.anubis.model.CheckKind
import ch.nokillswit.anubis.model.CheckOutcome
import ch.nokillswit.anubis.model.Provenance
import ch.nokillswit.anubis.model.ReadsRepo
import ch.nokillswit.anubis.model.RepoSource

/**
 * How far behind the newest releases the GitHub Actions a repo uses are (DESIGN.md M2-3, `deps.v2`): every `uses:` of every
 * workflow file ([WorkflowUses]) against the releases of the action's repository on GitHub ([ReleaseGap]), so no new host. `@v6` is
 * the newest 6.x; a SHA takes its version from the comment after it (`# v6.0.1`), which is never verified: a stale comment passes.
 * A local action is not a dependency; a Docker image, a branch, an expression or a SHA with no version comment is unresolved. The
 * gaps are summed as for the other update-gap checks.
 *
 * A repo with no workflow file, or whose actions are all unresolved, is an error (nothing would be measured), as is one with more
 * than [MAX_WORKFLOWS] workflow files, a workflow file over [ManifestFiles.MAX_WORKFLOW_BYTES] or with more than 20 aliases, or
 * actions of more than [MAX_REPOS] repositories (each is a request, the token on it; `Actions/Checkout` and `actions/checkout`
 * are one repository, as GitHub has it).
 *
 * Measurements: `libyears`, `majors_behind`, `outdated`, `dependencies`, `unresolved` (see [UpdateGaps.MEASURES]).
 */
class ActionsUpdateGap(github: GitHub) : Check, ReadsRepo {
    override val id = ID
    override val kind = CheckKind.TOOL
    override val measures = UpdateGaps.MEASURES

    private val releases = ReleaseGap(github)

    override fun run(context: CheckContext): CheckOutcome = UpdateGaps.run(PROVENANCE) { gather(context.source) }

    /** The workflow files of the repo: at least one, and at most [MAX_WORKFLOWS]. */
    private fun workflows(source: RepoSource): List<String> {
        val workflows = source.facts.ci.workflows
        if (workflows.isEmpty()) throw UnreadableManifest("the repo has no workflow file")
        if (workflows.size > MAX_WORKFLOWS) {
            throw UnreadableManifest("the repo has ${workflows.size} workflow files: over the $MAX_WORKFLOWS read")
        }
        return workflows
    }

    private fun gather(source: RepoSource): Gathered {
        val targets = workflows(source).flatMap { path ->
            WorkflowUses.parse(path, ManifestFiles.read(source.tree, path, ManifestFiles.MAX_WORKFLOW_BYTES))
        }
            .distinctBy { it.value to it.comment }
            .mapNotNull { use -> use.target?.let { use to it } }
        // GitHub names a repository without regard to case: `Actions/Checkout` and `actions/checkout` are one.
        val repos = targets.mapNotNull { (_, target) ->
            (target as? Target.Action)?.let { it.owner.lowercase() to it.name.lowercase() }
        }.toSet()
        if (repos.size > MAX_REPOS) {
            throw UnreadableManifest("the workflows use actions of ${repos.size} repositories: over the $MAX_REPOS read")
        }
        val found = targets.map { (use, target) -> found(use, target) }
        if (found.none { it.lookup !is Lookup.Unresolved }) {
            val why = if (found.isEmpty()) "no workflow uses an action" else "none of its ${found.size} actions can be placed"
            throw UnreadableManifest(why)
        }
        return Gathered(found)
    }

    private fun found(use: Use, target: Target): Found = when (target) {
        is Target.Action -> Found(
            Declared("${target.owner}/${target.name}", target.pin.label, use.path, use.line),
            releases.lookup(target.owner, target.name, target.pin),
        )
        is Target.Unplaced -> Found(Declared(use.value, null, use.path, use.line), Lookup.Unresolved(target.reason))
    }

    companion object {
        val ID = CheckId("actions-update-gap")

        /** The most workflow files read. */
        const val MAX_WORKFLOWS = 100

        /** The most action repositories asked about: one GitHub request each. */
        const val MAX_REPOS = 50
        private val PROVENANCE = Provenance("github-releases-api", KtorGitHub.API_VERSION)
    }
}
