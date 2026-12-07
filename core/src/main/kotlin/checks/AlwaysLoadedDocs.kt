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
import ch.nokillswit.anubis.model.RepoFile
import ch.nokillswit.anubis.model.RepoTree
import ch.nokillswit.anubis.model.Severity

/**
 * How much an agent loads before it starts (DESIGN.md M2-6a): the root `CLAUDE.md` and the files its `@path` imports name,
 * followed recursively to a depth of [MAX_DEPTH] (the root is depth 0), each file once. An import of a file the repo does not
 * have is a `missing_imports`; `@~/…` and `@/…` are outside the repo and not measured (a finding each). A repo without a
 * `CLAUDE.md` measures zeros, with a finding.
 *
 * A pure function of the tree. A loaded file over [maxBytes] is an error, never a partial count.
 *
 * Measurements: `always_loaded_bytes`, `always_loaded_files`, `missing_imports` and `nested_claude_md_bytes` (the largest own
 * `CLAUDE.md` below the root: the one an agent loads when it works in that directory).
 */
class AlwaysLoadedDocs(private val maxBytes: Int = ManifestFiles.MAX_BYTES) : Check, ReadsRepo {
    override val id = ID
    override val kind = CheckKind.SCRIPT
    override val measures = setOf("always_loaded_bytes", "always_loaded_files", "missing_imports", "nested_claude_md_bytes")

    override fun run(context: CheckContext): CheckOutcome = try {
        measure(context.source.tree)
    } catch (e: UnreadableManifest) {
        CheckOutcome.failed(e.reason, PROVENANCE)
    }

    private fun measure(tree: RepoTree): CheckOutcome {
        val paths = RepoPaths(tree.files)
        val load = Load(tree, paths, maxBytes)
        val root = paths.file(ROOT)
        if (root != null) load.visit(root, 0) else load.findings += Finding(ROOT, null, Severity.LOW, "the repo has no $ROOT")
        val nested = tree.files.filter { it.path.endsWith("/$ROOT") && OwnFiles.isOwn(it.path) }.maxOfOrNull { it.size } ?: 0L
        val measurements = listOf(
            Measurement("always_loaded_bytes", load.bytes.toDouble(), "bytes", Direction.LOWER_IS_BETTER),
            count("always_loaded_files", load.loaded.size),
            count("missing_imports", load.missing),
            Measurement("nested_claude_md_bytes", nested.toDouble(), "bytes", Direction.LOWER_IS_BETTER),
        )
        return CheckOutcome(measurements, DocFindings.capped(load.findings), PROVENANCE)
    }

    private fun count(name: String, value: Int) = Measurement(name, value.toDouble(), "count", Direction.LOWER_IS_BETTER)

    /** The files loaded so far, by path, and what was found on the way. */
    private class Load(private val tree: RepoTree, private val paths: RepoPaths, private val maxBytes: Int) {
        val loaded = mutableSetOf<String>()
        val findings = mutableListOf<Finding>()
        var bytes = 0L
            private set
        var missing = 0
            private set

        fun visit(file: RepoFile, depth: Int) {
            if (depth > MAX_DEPTH || !loaded.add(file.path)) return
            bytes += file.size
            val dir = file.path.substringBeforeLast('/', "")
            Markdown.imports(ManifestFiles.read(tree, file, maxBytes)).forEach { follow(file.path, dir, it, depth) }
        }

        private fun follow(from: String, dir: String, import: DocImport, depth: Int) {
            if (import.target.startsWith("~") || import.target.startsWith("/")) {
                findings += Finding(from, import.line, Severity.LOW, "import @${import.target} is outside the repo and not measured")
                return
            }
            val target = paths.fileAt(dir, import.target)
            if (target == null) {
                missing++
                findings += Finding(from, import.line, Severity.MEDIUM, "import @${import.target} names no file of the repo")
            } else {
                visit(target, depth + 1)
            }
        }
    }

    companion object {
        val ID = CheckId("always-loaded-docs")

        /** How deep imports are followed, as Claude Code follows them. */
        const val MAX_DEPTH = 5
        private const val ROOT = "CLAUDE.md"
        private val PROVENANCE = Provenance("repo-files", "claude-md-imports-1")
    }
}
