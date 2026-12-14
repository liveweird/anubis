package ch.nokillswit.anubis.checks

import ch.nokillswit.anubis.model.Check
import ch.nokillswit.anubis.model.CheckContext
import ch.nokillswit.anubis.model.CheckId
import ch.nokillswit.anubis.model.CheckKind
import ch.nokillswit.anubis.model.CheckOutcome
import ch.nokillswit.anubis.model.Provenance
import ch.nokillswit.anubis.model.ReadsRepo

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
        val bounds = TargetBounds(maxDocs, maxBytes, maxTotalBytes, batchBytes, maxLinks)
        targetsOf(context.source.tree, bounds, PROVENANCE, DocNames.sourceExtensions(context.source.tree))
    } catch (e: UnreadableManifest) {
        CheckOutcome.failed(e.reason, PROVENANCE)
    }

    companion object {
        val ID = CheckId("doc-targets")

        /** The most links to the headings of a document not read yet held until every document is: 200,000. */
        const val MAX_LINKS = 200_000
        private val PROVENANCE = Provenance("repo-files", "doc-targets-1")
    }
}
