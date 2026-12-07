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
 * followed recursively to a depth of [MAX_DEPTH] (the root is depth 0), each file once, at the shallowest depth it is
 * imported at (breadth first: the result does not depend on the order of the imports). An import of a file the repo does not
 * have is a `missing_imports`; `@~/…` and `@/…` are outside the repo and not measured (a finding each).
 *
 * A symlink (`CLAUDE.md -> AGENTS.md`) is followed to its file, relative to the link's directory, when the file is inside the
 * repo: the target's bytes are the ones loaded, and its own imports are relative to the target's directory. A symlink that
 * leaves the repo, or a chain of more than [RepoPaths.MAX_HOPS] of them, is treated as missing, with a finding saying why.
 * A repo without a `CLAUDE.md` measures zeros, with a finding.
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
        val paths = RepoPaths(tree.files, tree.links)
        val load = Load(tree, paths, maxBytes)
        val root = paths.follow(ROOT)
        when {
            root.file != null -> load.from(root.file)
            root.refusal != null -> load.findings += Finding(ROOT, null, Severity.LOW, "$ROOT is ${root.refusal}, not measured")
            else -> load.findings += Finding(ROOT, null, Severity.LOW, "the repo has no $ROOT")
        }
        val nested = (tree.files.map { it.path } + tree.links.keys)
            .filter { it.endsWith("/$ROOT") && OwnFiles.isOwn(it) }
            .mapNotNull { paths.follow(it).file?.size }.maxOrNull() ?: 0L
        val measurements = listOf(
            Measurement("always_loaded_bytes", load.bytes.toDouble(), "bytes", Direction.LOWER_IS_BETTER),
            count("always_loaded_files", load.loaded.size),
            count("missing_imports", load.missing),
            Measurement("nested_claude_md_bytes", nested.toDouble(), "bytes", Direction.LOWER_IS_BETTER),
        )
        val findings = load.findings.sortedWith(compareBy<Finding>({ it.path }, { it.line }, { it.message }))
        return CheckOutcome(measurements, DocFindings.capped(findings), PROVENANCE)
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

        /** The files waiting to be read, with their depth: a queue, so a file is first reached at its shallowest depth. */
        private val queue = ArrayDeque<Pair<RepoFile, Int>>()

        /** Loads [root] and, breadth first, what it imports. */
        fun from(root: RepoFile) {
            admit(root, 0)
            while (queue.isNotEmpty()) {
                val (file, depth) = queue.removeFirst()
                val dir = file.path.substringBeforeLast('/', "")
                Markdown.imports(ManifestFiles.read(tree, file, maxBytes)).forEach { follow(file.path, dir, it, depth) }
            }
        }

        private fun admit(file: RepoFile, depth: Int) {
            if (depth <= MAX_DEPTH && loaded.add(file.path)) {
                bytes += file.size
                queue.addLast(file to depth)
            }
        }

        private fun follow(from: String, dir: String, import: DocImport, depth: Int) {
            if (import.target.startsWith("~") || import.target.startsWith("/")) {
                findings += Finding(from, import.line, Severity.LOW, "import @${import.target} is outside the repo and not measured")
                return
            }
            val target = paths.followAt(dir, import.target)
            val file = target.file
            if (file == null) {
                missing++
                val why = if (target.refusal != null) "is ${target.refusal}" else "names no file of the repo"
                findings += Finding(from, import.line, Severity.MEDIUM, "import @${import.target} $why")
            } else {
                admit(file, depth + 1)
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
