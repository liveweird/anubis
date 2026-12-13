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
    private val batchBytes: Long = ReadBounds.BATCH_BYTES,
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
        val scan = Scan(tree, maxBytes, maxTotalBytes, batchBytes)
        scan.readAll(docs)
        return scan.outcome(docs.size)
    }

    /** What the documents say so far. */
    private class Scan(
        private val tree: RepoTree,
        private val maxBytes: Int,
        private val maxTotalBytes: Long,
        private val batchBytes: Long,
    ) {
        private val paths = RepoPaths(tree.files, tree.links)
        private val lineCounts = mutableMapOf<String, Int>()
        private val breaks = mutableListOf<Finding>()
        private val notes = mutableListOf<Finding>()
        private val budget = ReadBudget(maxBytes, maxTotalBytes)
        private var refs = 0
        private var brokenLinks = 0
        private var brokenPaths = 0
        private var brokenLines = 0

        /**
         * Every document of [docs] in order. A document is counted against the bounds when its turn comes
         * ([ReadBudget.admit]), so the bound that fails first is the one the scan reaches first; only the fetching runs ahead.
         * The documents after the first that fit the bounds as they stand (each within [maxBytes], and in all within what is left
         * of [maxTotalBytes] and [batchBytes]) come with it, in one [RepoTree.read]. The files a `path:line` points into may still
         * push the total over its bound before such a document's turn: it is then fetched and refused, a wasted read of at most
         * [batchBytes] with the same error in the same order.
         */
        fun readAll(docs: List<RepoFile>) {
            var at = 0
            while (at < docs.size) {
                val batch = ahead(docs.subList(at, docs.size))
                val texts = tree.read(batch)
                val turn = maxOf(batch.size, 1)
                docs.subList(at, at + turn).forEach { read(it, texts) }
                at += turn
            }
        }

        /**
         * The documents of [docs] from its first on that fit the bounds as they stand, for one command: none when the first is over a
         * bound. What the `path:line` files will add is not known yet, so a document may still be refused at its turn.
         */
        private fun ahead(docs: List<RepoFile>): List<RepoFile> {
            val batch = mutableListOf<RepoFile>()
            var bytes = 0L
            for (doc in docs) {
                val room = batch.isEmpty() || bytes + doc.size <= batchBytes
                if (doc.size > maxBytes || budget.refuses(bytes + doc.size) || !room) break
                batch += doc
                bytes += doc.size
            }
            return batch
        }

        /** The document [doc], whose text is in [texts] unless a bound refuses it first. */
        private fun read(doc: RepoFile, texts: Map<String, String>) {
            budget.admit(doc)
            val dir = doc.path.substringBeforeLast('/', "")
            val found = Markdown.references(texts.getValue(doc.path))
            if (found.skippedLines > 0) {
                val message = "${found.skippedLines} line(s) over ${Markdown.MAX_LINE_CHARS} characters not scanned"
                notes += Finding(doc.path, null, Severity.LOW, message)
            }
            countLines(lineTargets(dir, found.spans))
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
            if (last != null && file != null && last > lineCounts.getValue(file.path)) {
                brokenLines++
                breaks += finding(doc, span.line, "`${span.text}`: the file has ${lineCounts.getValue(file.path)} lines")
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

        /**
         * The files a `path:line` of [spans] (in the directory [dir]) points into, each once, in the order the spans first need
         * them, and not those whose lines are counted already.
         */
        private fun lineTargets(dir: String, spans: List<DocSpan>): List<RepoFile> = spans
            .mapNotNull { span -> paths.span(dir, span.segments, span.claimsFile)?.takeIf { it.holds && span.lastLine != null }?.file }
            .distinctBy { it.path }
            .filter { it.path !in lineCounts }

        /**
         * The lines of [files]: their newlines, and one more for a last line without one. Each is admitted in turn first, so the
         * first a bound refuses is the first the spans would have needed; then they are read in batches of at most [batchBytes].
         */
        private fun countLines(files: List<RepoFile>) {
            files.forEach(budget::admit)
            SourceFiles.batches(files, batchBytes).forEach { batch ->
                tree.read(batch).forEach { (path, text) ->
                    lineCounts[path] = text.count { it == '\n' } + if (text.isEmpty() || text.endsWith("\n")) 0 else 1
                }
            }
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

    /** What has been read against the bounds, in the order the scan reaches the files. */
    private class ReadBudget(private val maxBytes: Int, private val maxTotalBytes: Long) {
        private var total = 0L

        /** Whether [bytes] more would take the total read over its bound, whatever the files read before them add. */
        fun refuses(bytes: Long): Boolean = total + bytes > maxTotalBytes

        /** [file] counted against the total read, and held to [maxBytes]: [UnreadableManifest] when a bound says no. */
        fun admit(file: RepoFile) {
            total += file.size
            if (total > maxTotalBytes) throw UnreadableManifest("the Markdown files read are over $maxTotalBytes bytes in all")
            ManifestFiles.checkSize(file, maxBytes)
        }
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
