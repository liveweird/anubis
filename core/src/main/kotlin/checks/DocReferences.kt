package ch.nokillswit.anubis.checks

import ch.nokillswit.anubis.model.Check
import ch.nokillswit.anubis.model.CheckContext
import ch.nokillswit.anubis.model.CheckId
import ch.nokillswit.anubis.model.CheckKind
import ch.nokillswit.anubis.model.CheckOutcome
import ch.nokillswit.anubis.model.Finding
import ch.nokillswit.anubis.model.Provenance
import ch.nokillswit.anubis.model.ReadsRepo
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
        referencesOf(context.source.tree, ReferenceBounds(maxDocs, maxBytes, maxTotalBytes, batchBytes), PROVENANCE)
    } catch (e: UnreadableManifest) {
        CheckOutcome.failed(e.reason, PROVENANCE)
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
