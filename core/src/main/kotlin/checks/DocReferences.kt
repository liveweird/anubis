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

/** The documentation checks' findings: at most [CAP], and one line for the rest. */
internal object DocFindings {
    const val CAP = 50

    /** The first [CAP] of [all], then "and N more" at the first omitted one's file, when there are more. */
    fun capped(all: List<Finding>): List<Finding> {
        val omitted = all.drop(CAP)
        val more = omitted.firstOrNull()?.let { Finding(it.path, null, Severity.LOW, "and ${omitted.size} more") }
        return all.take(CAP) + listOfNotNull(more)
    }
}

/**
 * Whether the repo's own Markdown documents refer to files that are there (DESIGN.md M2-6a). Three kinds of reference
 * resolve exactly: a relative link, a code span shaped like a path of the repo (`src/main/Foo.kt`, `core/.../Foo.kt`), and
 * `path:line` (the line must be in the file). Anchors, bare file names and external URLs are not read. A span can only break
 * when it names a file (`stem.ext`); a path through `node_modules`, `build` or `.gradle` is never counted. A bare path is always
 * this repo's: a doc names another repo's file with its repo (`~/Sources/<repo>/path`, or `<repo>/path` for every repo's), which
 * is not read, since no scanner can tell a sibling's file from a broken one when the text does not say.
 *
 * A pure function of the tree, so a commit and its directory measure the same. A bound is never a partial count: more than
 * [maxDocs] documents, a document (or a file a `path:line` points into) over [maxBytes], or more than [maxTotalBytes] read in
 * all, is an error. A line over [Markdown.MAX_LINE_CHARS] characters is not scanned: a LOW finding per document says how many.
 * A symlink is a path that exists; a `path:line` into one counts the lines of its target.
 *
 * Measurements: `refs`, `docs`, `broken_links`, `broken_paths`, `broken_lines` and `broken_refs`, their sum (a reference
 * counts once).
 */
class DocReferences(
    private val maxDocs: Int = MAX_DOCS,
    private val maxBytes: Int = ManifestFiles.MAX_BYTES,
    private val maxTotalBytes: Long = MAX_TOTAL_BYTES,
) : Check, ReadsRepo {
    override val id = ID
    override val kind = CheckKind.SCRIPT
    override val measures = setOf("refs", "docs", "broken_links", "broken_paths", "broken_lines", "broken_refs")

    override fun run(context: CheckContext): CheckOutcome = try {
        measure(context.source.tree)
    } catch (e: UnreadableManifest) {
        CheckOutcome.failed(e.reason, PROVENANCE)
    }

    private fun measure(tree: RepoTree): CheckOutcome {
        val docs = tree.files.filter { it.path.endsWith(".md") && OwnFiles.isOwn(it.path) }
        if (docs.size > maxDocs) throw UnreadableManifest("the repo has ${docs.size} Markdown files, over the $maxDocs read")
        val scan = Scan(tree, maxBytes, maxTotalBytes)
        docs.forEach(scan::read)
        return scan.outcome(docs.size)
    }

    /** What the documents say so far. */
    private class Scan(private val tree: RepoTree, private val maxBytes: Int, private val maxTotalBytes: Long) {
        private val paths = RepoPaths(tree.files, tree.links)
        private val lineCounts = mutableMapOf<String, Int>()
        private val breaks = mutableListOf<Finding>()
        private val notes = mutableListOf<Finding>()
        private var totalBytes = 0L
        private var refs = 0
        private var brokenLinks = 0
        private var brokenPaths = 0
        private var brokenLines = 0

        fun read(doc: RepoFile) {
            val dir = doc.path.substringBeforeLast('/', "")
            val found = Markdown.references(text(doc))
            if (found.skippedLines > 0) {
                val message = "${found.skippedLines} line(s) over ${Markdown.MAX_LINE_CHARS} characters not scanned"
                notes += Finding(doc.path, null, Severity.LOW, message)
            }
            found.spans.forEach { span(doc.path, dir, it) }
            found.links.forEach { link(doc.path, dir, it) }
        }

        private fun span(doc: String, dir: String, span: DocSpan) {
            val resolution = paths.span(dir, span.segments, span.claimsFile) ?: return
            refs++
            if (!resolution.holds) {
                brokenPaths++
                breaks += finding(doc, span.line, "`${span.text}` names no file of the repo")
                return
            }
            val last = span.lastLine
            val file = resolution.file
            if (last != null && file != null && last > lines(file)) {
                brokenLines++
                breaks += finding(doc, span.line, "`${span.text}`: the file has ${lines(file)} lines")
            }
        }

        private fun link(doc: String, dir: String, link: DocLink) {
            val resolution = paths.link(dir, link.path) ?: return
            refs++
            if (!resolution.holds) {
                brokenLinks++
                breaks += finding(doc, link.line, "the link ${link.target} names no file of the repo")
            }
        }

        /** The lines of [file]: its newlines, and one more for a last line without one. */
        private fun lines(file: RepoFile): Int = lineCounts.getOrPut(file.path) {
            val text = text(file)
            text.count { it == '\n' } + if (text.isEmpty() || text.endsWith("\n")) 0 else 1
        }

        /** The text of [file], counted against the total read. */
        private fun text(file: RepoFile): String {
            totalBytes += file.size
            if (totalBytes > maxTotalBytes) throw UnreadableManifest("the Markdown files read are over $maxTotalBytes bytes in all")
            return ManifestFiles.read(tree, file, maxBytes)
        }

        private fun finding(doc: String, line: Int, message: String) = Finding(doc, line, Severity.MEDIUM, message)

        fun outcome(docs: Int): CheckOutcome {
            val order = compareBy<Finding>({ it.path }, { it.line }, { it.message })
            val sorted = breaks.sortedWith(order) + notes.sortedWith(order)
            val measurements = listOf(
                count("refs", refs),
                count("docs", docs),
                count("broken_links", brokenLinks),
                count("broken_paths", brokenPaths),
                count("broken_lines", brokenLines),
                count("broken_refs", brokenLinks + brokenPaths + brokenLines),
            )
            return CheckOutcome(measurements, DocFindings.capped(sorted), PROVENANCE)
        }

        private fun count(name: String, value: Int) = Measurement(name, value.toDouble(), "count", Direction.LOWER_IS_BETTER)
    }

    companion object {
        val ID = CheckId("doc-references")

        /** The most Markdown documents read: a repo with more is refused, not sampled. */
        const val MAX_DOCS = 2000

        /** The most bytes of Markdown (and of the files a `path:line` points into) read in all: 64 MiB. */
        const val MAX_TOTAL_BYTES = 64L * 1024 * 1024
        private val PROVENANCE = Provenance("repo-files", "markdown-references-1")
    }
}
