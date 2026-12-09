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
 * What the repo's own Markdown documents point at that [DocReferences] does not read (DESIGN.md M2-6c), three kinds, each judged
 * against the tree:
 *
 * - **Anchors**: a link `file.md#fragment` or `#fragment` to a heading of one of the repo's own Markdown documents ([DocAnchors]:
 *   GitHub's slugs, repeats numbered, `id=` and `name=` attributes, a lenient match). Not counted: `#top`, `#L12`, a link to
 *   something that is not an own Markdown document (a missing file is `doc-references`' `broken_links`), an external link.
 * - **Bare file names**: a code span that is one file name (`Main.kt`, `Foo.kt:12`) whose extension is a source extension
 *   ([SourceFiles]) one of the repo's own files has. It resolves when any file or symlink of the tree has that name, wherever it is.
 *   A name no file has is `unresolved_names`: some are drift, some are another repo's file or a file that does not live in git, so
 *   the pack ratchets it rather than bars it.
 * - **Directories**: a path-shaped code span that names no file (`src/main/`, `docs/guide`), rooted as in `doc-references`; one
 *   ending in `…` is not read. A missing one is a LOW finding and `missing_dirs`, which no pack bars.
 *
 * A pure function of the tree, over the same documents and the same bounds as [DocReferences] (more than [maxDocs] documents, one
 * over [maxBytes] or [maxTotalBytes] in all is an error, found on the listing before the first read, never a partial count). The
 * documents are read in batches of at most [batchBytes], each scanned and dropped before the next; what is kept between batches is
 * each document's anchors, and the links to the headings of a document not read yet, which a second pass judges (a link to a document
 * already read, itself included, is judged at once). More than [maxLinks] of those waiting links is an error too. A line over
 * [Markdown.MAX_LINE_CHARS] characters is not scanned: a LOW finding per document says how many.
 *
 * Measurements: `anchors`, `broken_anchors`, `names`, `unresolved_names`, `dirs` and `missing_dirs`.
 */
class DocTargets(
    private val maxDocs: Int = DocReferences.MAX_DOCS,
    private val maxBytes: Int = ManifestFiles.MAX_BYTES,
    private val maxTotalBytes: Long = DocReferences.MAX_TOTAL_BYTES,
    private val batchBytes: Long = ReadBounds.BATCH_BYTES,
    private val maxLinks: Int = MAX_LINKS,
) : Check, ReadsRepo {
    override val id = ID
    override val kind = CheckKind.SCRIPT
    override val measures = setOf("anchors", "broken_anchors", "names", "unresolved_names", "dirs", "missing_dirs")

    override fun run(context: CheckContext): CheckOutcome = try {
        measure(context.source.tree)
    } catch (e: UnreadableManifest) {
        CheckOutcome.failed(e.reason, PROVENANCE)
    }

    private fun measure(tree: RepoTree): CheckOutcome {
        val docs = tree.files.filter { it.path.endsWith(".md") && OwnFiles.isOwn(it.path) }
        refusal(docs)?.let { throw UnreadableManifest(it) }
        val scan = DocTargetScan(tree, docs.mapTo(HashSet()) { it.path }, maxLinks)
        SourceFiles.batches(docs, batchBytes).forEach { batch -> tree.read(batch).forEach { (path, text) -> scan.read(path, text) } }
        scan.judgeWaiting()
        return CheckOutcome(scan.measurements(), DocFindings.capped(scan.findings()), PROVENANCE)
    }

    /** Why [docs] are not read, when a bound says so: checked on the listing, before the first read. */
    private fun refusal(docs: List<RepoFile>): String? {
        val big = docs.firstOrNull { it.size > maxBytes }
        return when {
            docs.size > maxDocs -> "the repo has ${docs.size} Markdown files, over the $maxDocs read"
            big != null -> "${big.path} is ${big.size} bytes, over the $maxBytes bytes read"
            docs.sumOf { it.size } > maxTotalBytes -> "the Markdown files read are over $maxTotalBytes bytes in all"
            else -> null
        }
    }

    companion object {
        val ID = CheckId("doc-targets")

        /** The most links to the headings of a document not read yet held until every document is: 200,000. */
        const val MAX_LINKS = 200_000
        private val PROVENANCE = Provenance("repo-files", "doc-targets-1")
    }
}

/** A link of the document [doc] to the own document [file], whose anchors are not all known yet. */
private class CrossLink(val doc: String, val file: String, val link: FragmentLink)

/** What the documents say so far: counts, findings, the anchors of every document read and the links waiting to be judged. */
private class DocTargetScan(private val tree: RepoTree, private val docs: Set<String>, private val maxLinks: Int) {
    private val paths = RepoPaths(tree.files, tree.links)
    private val names: Set<String> = (tree.files.map { it.path } + tree.links.keys).mapTo(HashSet()) { it.substringAfterLast('/') }
    private val extensions: Set<String> = tree.files
        .filter { SourceFiles.language(it.path) != null && OwnFiles.isOwn(it.path) }
        .mapTo(HashSet()) { DocNames.extension(it.path) }
    private val anchors = HashMap<String, DocAnchors>()
    private val waiting = mutableListOf<CrossLink>()
    private val found = mutableListOf<Finding>()
    private var anchorCount = 0
    private var brokenAnchors = 0
    private var nameCount = 0
    private var unresolvedNames = 0
    private var dirCount = 0
    private var missingDirs = 0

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
        if (name !in names) {
            unresolvedNames++
            found += Finding(doc, line, Severity.LOW, "`$span` names no file of the repo")
        }
    }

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
        if (!resolution.holds) {
            missingDirs++
            found += Finding(doc, span.line, Severity.LOW, "`${span.text}` names no directory of the repo")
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

    /** The measurements, after [judgeWaiting]. */
    fun measurements(): List<Measurement> = listOf(
        count("anchors", anchorCount),
        count("broken_anchors", brokenAnchors),
        count("names", nameCount),
        count("unresolved_names", unresolvedNames),
        count("dirs", dirCount),
        count("missing_dirs", missingDirs),
    )

    private fun count(name: String, value: Int) = Measurement(name, value.toDouble(), "count", Direction.LOWER_IS_BETTER)
}
