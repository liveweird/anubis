package ch.nokillswit.anubis.checks

import ch.nokillswit.anubis.model.CheckOutcome
import ch.nokillswit.anubis.model.Direction
import ch.nokillswit.anubis.model.Finding
import ch.nokillswit.anubis.model.Measurement
import ch.nokillswit.anubis.model.OwnFiles
import ch.nokillswit.anubis.model.Provenance
import ch.nokillswit.anubis.model.RepoFile
import ch.nokillswit.anubis.model.RepoTree
import ch.nokillswit.anubis.model.Severity

/** The bounds `doc-references` and `doc-paths` read within. */
internal data class ReferenceBounds(val maxDocs: Int, val maxBytes: Int, val maxTotalBytes: Long, val batchBytes: Long)

/**
 * What the repo's own Markdown documents say of files and lines (DESIGN.md M2-6a), as read by [provenance]. With [ignore] the
 * scan also excuses a path under a directory git ignores and a number pattern a file fits (M2-6d, `doc-paths`): the bounds on
 * the `.gitignore` files it may read. Without it, exactly what `doc-references` has always measured.
 */
internal fun referencesOf(tree: RepoTree, bounds: ReferenceBounds, provenance: Provenance, ignore: IgnoreBounds? = null): CheckOutcome {
    val docs = tree.files.filter { it.path.endsWith(".md") && OwnFiles.isOwn(it.path) }
    if (docs.size > bounds.maxDocs) throw UnreadableManifest("the repo has ${docs.size} Markdown files, over the ${bounds.maxDocs} read")
    val scan = ReferenceScan(tree, bounds, ignore)
    scan.readAll(docs)
    return scan.outcome(docs.size, provenance)
}

/** What the documents say so far. */
internal class ReferenceScan(private val tree: RepoTree, private val bounds: ReferenceBounds, ignore: IgnoreBounds?) {
    private val paths = RepoPaths(tree.files, tree.links)
    private val excuses = ignore?.let { PathExcuses(tree, paths, it) }
    private val lineCounts = mutableMapOf<String, Int>()
    private val breaks = mutableListOf<Finding>()
    private val notes = mutableListOf<Finding>()
    private val budget = ReadBudget(bounds.maxBytes, bounds.maxTotalBytes)
    private var refs = 0
    private var brokenLinks = 0
    private var brokenPaths = 0
    private var brokenLines = 0
    private var ignoredRefs = 0
    private var patternRefs = 0

    /**
     * Every document of [docs] in order. A document is counted against the bounds when its turn comes
     * ([ReadBudget.admit]), so the bound that fails first is the one the scan reaches first; only the fetching runs ahead.
     * The documents after the first that fit the bounds as they stand (each within [ReferenceBounds.maxBytes], and in all within
     * what is left of [ReferenceBounds.maxTotalBytes] and [ReferenceBounds.batchBytes]) come with it, in one [RepoTree.read]. The
     * files a `path:line` points into may still push the total over its bound before such a document's turn: it is then fetched
     * and refused, a wasted read of at most [ReferenceBounds.batchBytes] with the same error in the same order.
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
            val room = batch.isEmpty() || bytes + doc.size <= bounds.batchBytes
            if (doc.size > bounds.maxBytes || budget.refuses(bytes + doc.size) || !room) break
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
            unresolved(doc, dir, span)
            return
        }
        val last = span.lastLine
        val file = resolution.file
        if (last != null && file != null && last > lineCounts.getValue(file.path)) {
            brokenLines++
            breaks += medium(doc, span.line, "`${span.text}`: the file has ${lineCounts.getValue(file.path)} lines")
        }
    }

    /**
     * A span that names no file: a number pattern that a file fits (`pattern_refs`, no finding), else a path under a directory git
     * ignores (`ignored_refs`, a LOW finding that names the line), else broken. The last two are only for `doc-paths`.
     */
    private fun unresolved(doc: String, dir: String, span: DocSpan) {
        if (excuses != null && excuses.fitsPattern(dir, span.segments)) {
            patternRefs++
            return
        }
        val ignored = excuses?.ignored(dir, span.segments, namesFile = true)
        if (ignored == null) {
            brokenPaths++
            breaks += medium(doc, span.line, "`${span.text}` names no file of the repo")
        } else {
            ignoredRefs++
            val where = "${ignored.dir} (${ignored.file}:${ignored.line})"
            notes += Finding(doc, span.line, Severity.LOW, "`${span.text}` is not checked: git ignores $where")
        }
    }

    private fun link(doc: String, dir: String, link: DocLink) {
        val resolution = paths.link(dir, link.path) ?: return
        refs++
        if (!resolution.holds) {
            brokenLinks++
            breaks += medium(doc, link.line, "the link ${link.target} names no file of the repo")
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
     * first a bound refuses is the first the spans would have needed; then they are read in batches of at most
     * [ReferenceBounds.batchBytes].
     */
    private fun countLines(files: List<RepoFile>) {
        files.forEach(budget::admit)
        SourceFiles.batches(files, bounds.batchBytes).forEach { batch ->
            tree.read(batch).forEach { (path, text) ->
                lineCounts[path] = text.count { it == '\n' } + if (text.isEmpty() || text.endsWith("\n")) 0 else 1
            }
        }
    }

    fun outcome(docs: Int, provenance: Provenance): CheckOutcome {
        val order = compareBy<Finding>({ it.path }, { it.line }, { it.message })
        val sorted = breaks.sortedWith(order) + notes.sortedWith(order)
        val measurements = listOf(
            count("refs", refs),
            count("docs", docs),
            count("broken_links", brokenLinks),
            count("broken_paths", brokenPaths),
            count("broken_lines", brokenLines),
            count("broken_refs", brokenLinks + brokenPaths + brokenLines),
        ) + if (excuses == null) emptyList() else listOf(count("ignored_refs", ignoredRefs), count("pattern_refs", patternRefs))
        return CheckOutcome(measurements, DocFindings.capped(sorted), provenance)
    }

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


private fun medium(doc: String, line: Int, message: String) = Finding(doc, line, Severity.MEDIUM, message)

private fun count(name: String, value: Int) = Measurement(name, value.toDouble(), "count", Direction.LOWER_IS_BETTER)
