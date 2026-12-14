package ch.nokillswit.anubis.checks

import ch.nokillswit.anubis.model.Check
import ch.nokillswit.anubis.model.CheckContext
import ch.nokillswit.anubis.model.CheckId
import ch.nokillswit.anubis.model.CheckKind
import ch.nokillswit.anubis.model.CheckOutcome
import ch.nokillswit.anubis.model.Provenance
import ch.nokillswit.anubis.model.ReadsRepo

/**
 * [DocReferences] with two cases in which a code span that names no file is not a broken reference (DESIGN.md M2-6d, docs.v3);
 * everything else, the documents read, the bounds, the three kinds of reference and the findings, is the same code.
 *
 * - **An ignored output (rule I).** The path lies under a directory that a committed `.gitignore` ignores ([IgnoreRules]: the
 *   commit's own files only, the last matching line of the deepest file deciding, `!` taking a directory back, nothing below an
 *   ignored directory taken back) and the commit holds nothing of it, under a directory the commit has (a path through a directory
 *   the commit lacks is broken). It counts in `refs` and `ignored_refs`, not in `broken_paths`, and a LOW finding names the
 *   directory and the `.gitignore` line.
 * - **A number pattern (rule P).** A file name with the token `N` (`format-N.json`) holds when a file or symlink directly in
 *   that directory has digits in its place ([NumberPattern]). It counts in `refs` and `pattern_refs`, with no finding; a `:line`
 *   on it is not checked. Tried before the first.
 *
 * Anubis errs strict: a link is never excused (it is dead on GitHub whatever git ignores), nor a span with an elision, nor an
 * ignored directory that holds a tracked file; only a whole ignored directory is a reason, never a pattern for single files, and
 * a `.gitignore` line outside [IgnorePattern]'s subset excuses nothing. A `.gitignore` is read only when a span that does not
 * resolve needs it, within [ignore]: over a bound is an error, never a partial count.
 *
 * Measurements: `refs`, `docs`, `broken_links`, `broken_paths`, `broken_lines`, `broken_refs` (their sum), `ignored_refs` and
 * `pattern_refs`. A pure function of the tree.
 */
class DocPaths(
    private val maxDocs: Int = DocReferences.MAX_DOCS,
    private val maxBytes: Int = ManifestFiles.MAX_BYTES,
    private val maxTotalBytes: Long = DocReferences.MAX_TOTAL_BYTES,
    private val batchBytes: Long = ReadBounds.BATCH_BYTES,
    private val ignore: IgnoreBounds = IgnoreBounds(),
) : Check, ReadsRepo {
    override val id = ID
    override val kind = CheckKind.SCRIPT
    override val measures = setOf(
        "refs", "docs", "broken_links", "broken_paths", "broken_lines", "broken_refs", "ignored_refs", "pattern_refs",
    )

    override fun run(context: CheckContext): CheckOutcome = try {
        referencesOf(context.source.tree, ReferenceBounds(maxDocs, maxBytes, maxTotalBytes, batchBytes), PROVENANCE, ignore)
    } catch (e: UnreadableManifest) {
        CheckOutcome.failed(e.reason, PROVENANCE)
    }

    companion object {
        val ID = CheckId("doc-paths")
        private val PROVENANCE = Provenance("repo-files", "doc-paths-1")
    }
}
