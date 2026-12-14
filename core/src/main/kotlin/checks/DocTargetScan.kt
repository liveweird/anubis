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

/** The bounds `doc-targets` and `doc-names` read within. */
internal data class TargetBounds(val maxDocs: Int, val maxBytes: Int, val maxTotalBytes: Long, val batchBytes: Long, val maxLinks: Int)

/**
 * What the repo's own Markdown documents say of headings, bare names and directories (DESIGN.md M2-6c), as read by [provenance].
 * With [ignore] the scan also reads a number pattern as a name and excuses a directory git ignores (M2-6d, `doc-names`): the
 * bounds on the `.gitignore` files it may read. Without it, exactly what `doc-targets` has always measured.
 */
internal fun targetsOf(
    tree: RepoTree,
    bounds: TargetBounds,
    provenance: Provenance,
    extensions: Set<String>,
    ignore: IgnoreBounds? = null,
): CheckOutcome {
    val docs = tree.files.filter { it.path.endsWith(".md") && OwnFiles.isOwn(it.path) }
    refusal(docs, bounds)?.let { throw UnreadableManifest(it) }
    val scan = DocTargetScan(tree, docs.mapTo(HashSet()) { it.path }, bounds.maxLinks, extensions, ignore)
    SourceFiles.batches(docs, bounds.batchBytes).forEach { batch -> tree.read(batch).forEach { (path, text) -> scan.read(path, text) } }
    scan.judgeWaiting()
    return CheckOutcome(scan.measurements(), DocFindings.capped(scan.findings()), provenance)
}

/** Why [docs] are not read, when a bound says so: checked on the listing, before the first read. */
private fun refusal(docs: List<RepoFile>, bounds: TargetBounds): String? {
    val big = docs.firstOrNull { it.size > bounds.maxBytes }
    return when {
        docs.size > bounds.maxDocs -> "the repo has ${docs.size} Markdown files, over the ${bounds.maxDocs} read"
        big != null -> "${big.path} is ${big.size} bytes, over the ${bounds.maxBytes} bytes read"
        docs.sumOf { it.size } > bounds.maxTotalBytes -> "the Markdown files read are over ${bounds.maxTotalBytes} bytes in all"
        else -> null
    }
}

/** A link of the document [doc] to the own document [file], whose anchors are not all known yet. */
private class CrossLink(val doc: String, val file: String, val link: FragmentLink)

/** What the documents say so far: counts, findings, the anchors of every document read and the links waiting to be judged. */
internal class DocTargetScan(
    private val tree: RepoTree,
    private val docs: Set<String>,
    private val maxLinks: Int,
    private val extensions: Set<String>,
    ignore: IgnoreBounds?,
) {
    private val paths = RepoPaths(tree.files, tree.links)
    private val excuses = ignore?.let { PathExcuses(tree, paths, it) }
    private val fitting = HashMap<String, Boolean>()
    private val names: Set<String> = (tree.files.map { it.path } + tree.links.keys).mapTo(HashSet()) { it.substringAfterLast('/') }
    private val anchors = HashMap<String, DocAnchors>()
    private val waiting = mutableListOf<CrossLink>()
    private val found = mutableListOf<Finding>()
    private var anchorCount = 0
    private var brokenAnchors = 0
    private var nameCount = 0
    private var unresolvedNames = 0
    private var patternNames = 0
    private var dirCount = 0
    private var missingDirs = 0
    private var ignoredDirs = 0

    fun read(doc: String, text: String) {
        val scanned = Unfenced.of(text)
        val dir = doc.substringBeforeLast('/', "")
        anchors[doc] = DocAnchors.of(scanned.lines)
        if (scanned.skipped > 0) {
            val message = "${scanned.skipped} line(s) over ${Markdown.MAX_LINE_CHARS} characters not scanned"
            found += Finding(doc, null, Severity.LOW, message)
        }
        for (line in scanned.lines) {
            val inline = Inline.of(line.text)
            inline.codeSpans.forEach { name(doc, line.number, it.trim()) }
            DocLinks.of(line.number, inline.rest).forEach { link(doc, dir, it) }
        }
        Markdown.references(text).spans.forEach { directory(doc, dir, it) }
    }

    private fun name(doc: String, line: Int, span: String) {
        val name = DocNames.of(span)
        if (name == null || DocNames.extension(name) !in extensions) return
        nameCount++
        when {
            name in names -> Unit
            excuses != null && fitsOne(name) -> patternNames++
            else -> {
                unresolvedNames++
                found += Finding(doc, line, Severity.LOW, "`$span` names no file of the repo")
            }
        }
    }

    /** Whether [name] is a number pattern that the base name of some file or symlink of the tree fits (decided once a name). */
    private fun fitsOne(name: String): Boolean =
        fitting.getOrPut(name) { NumberPattern.of(name)?.let { pattern -> names.any(pattern::matches) } ?: false }

    private fun link(doc: String, dir: String, link: FragmentLink) {
        val file = if (link.path.isEmpty()) doc else paths.followAt(dir, link.path).file?.path
        if (file == null || file !in docs) return
        anchorCount++
        val cross = CrossLink(doc, file, link)
        if (anchors.containsKey(file)) {
            judge(cross)
        } else {
            if (waiting.size >= maxLinks) {
                throw UnreadableManifest("the Markdown files hold more than $maxLinks links to headings of documents read later")
            }
            waiting += cross
        }
    }

    private fun directory(doc: String, dir: String, span: DocSpan) {
        if (span.claimsFile || span.segments.last() == Markdown.ELISION) return
        val resolution = paths.span(dir, span.segments, claimsFile = true) ?: return
        dirCount++
        when {
            resolution.holds -> Unit
            excuses?.ignored(dir, span.segments, namesFile = false) != null -> ignoredDirs++
            else -> {
                missingDirs++
                found += Finding(doc, span.line, Severity.LOW, "`${span.text}` names no directory of the repo")
            }
        }
    }

    /** Once every document is read: the links to a document's anchors are judged against them. */
    fun judgeWaiting() {
        waiting.forEach(::judge)
        waiting.clear()
    }

    /** The findings, the broken anchors first (MEDIUM), then the rest, each in the order of file, line and message. */
    fun findings(): List<Finding> =
        found.sortedWith(compareByDescending<Finding> { it.severity }.thenBy { it.path }.thenBy { it.line }.thenBy { it.message })

    private fun judge(cross: CrossLink) {
        if (anchors.getValue(cross.file).has(cross.link.fragment)) return
        brokenAnchors++
        val where = if (cross.file == cross.doc) "this document" else cross.file
        found += Finding(cross.doc, cross.link.line, Severity.MEDIUM, "the link ${cross.link.target} names no heading of $where")
    }

    /** The measurements, after [judgeWaiting]; the two counts of the excuses only when the scan has them. */
    fun measurements(): List<Measurement> {
        val excused = excuses != null
        return listOfNotNull(
            count("anchors", anchorCount),
            count("broken_anchors", brokenAnchors),
            count("names", nameCount),
            count("unresolved_names", unresolvedNames),
            count("pattern_names", patternNames).takeIf { excused },
            count("dirs", dirCount),
            count("missing_dirs", missingDirs),
            count("ignored_dirs", ignoredDirs).takeIf { excused },
        )
    }

    private fun count(name: String, value: Int) = Measurement(name, value.toDouble(), "count", Direction.LOWER_IS_BETTER)
}
