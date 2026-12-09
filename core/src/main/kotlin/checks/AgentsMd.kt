package ch.nokillswit.anubis.checks

import ch.nokillswit.anubis.model.Check
import ch.nokillswit.anubis.model.CheckContext
import ch.nokillswit.anubis.model.CheckId
import ch.nokillswit.anubis.model.CheckKind
import ch.nokillswit.anubis.model.CheckOutcome
import ch.nokillswit.anubis.model.Direction
import ch.nokillswit.anubis.model.Finding
import ch.nokillswit.anubis.model.Measurement
import ch.nokillswit.anubis.model.OwnFiles
import ch.nokillswit.anubis.model.Provenance
import ch.nokillswit.anubis.model.ReadsRepo
import ch.nokillswit.anubis.model.Severity

/**
 * How much Codex loads of the repo's `AGENTS.md` before it starts (DESIGN.md M2-6c): the root file's bytes, and the largest own
 * `AGENTS.md` below the root (the one loaded when an agent works in that directory). Unlike `CLAUDE.md`, `AGENTS.md` imports
 * nothing: Codex does not expand `@path`, so the file alone is what is loaded, and the sizes come from the tree's listing, no file
 * is read.
 *
 * A symlink (`AGENTS.md -> CLAUDE.md`) is followed to its file, as [AlwaysLoadedDocs] follows `CLAUDE.md`: the target's bytes are
 * the ones loaded. A symlink that leaves the repo, or a chain of more than [RepoPaths.MAX_HOPS] of them, is not measured (a
 * finding). A repo without a root `AGENTS.md` measures zeros, with a finding: the pack does not mandate the file.
 *
 * A pure function of the tree. Measurements: `agents_md_bytes` and `nested_agents_md_bytes`.
 */
class AgentsMd : Check, ReadsRepo {
    override val id = ID
    override val kind = CheckKind.SCRIPT
    override val measures = setOf("agents_md_bytes", "nested_agents_md_bytes")

    override fun run(context: CheckContext): CheckOutcome {
        val tree = context.source.tree
        val paths = RepoPaths(tree.files, tree.links)
        val root = paths.follow(ROOT)
        val findings = listOfNotNull(
            when {
                root.file != null -> null
                root.refusal != null -> Finding(ROOT, null, Severity.LOW, "$ROOT is ${root.refusal}, not measured")
                else -> Finding(ROOT, null, Severity.LOW, "the repo has no $ROOT")
            },
        )
        val nested = (tree.files.map { it.path } + tree.links.keys)
            .filter { it.endsWith("/$ROOT") && OwnFiles.isOwn(it) }
            .mapNotNull { paths.follow(it).file?.size }.maxOrNull() ?: 0L
        val measurements = listOf(
            Measurement("agents_md_bytes", (root.file?.size ?: 0L).toDouble(), "bytes", Direction.LOWER_IS_BETTER),
            Measurement("nested_agents_md_bytes", nested.toDouble(), "bytes", Direction.LOWER_IS_BETTER),
        )
        return CheckOutcome(measurements, findings, PROVENANCE)
    }

    companion object {
        val ID = CheckId("agents-md")
        private const val ROOT = "AGENTS.md"
        private val PROVENANCE = Provenance("repo-files", "agents-md-1")
    }
}
