package ch.nokillswit.anubis.checks

import ch.nokillswit.anubis.model.Check
import ch.nokillswit.anubis.model.CheckContext
import ch.nokillswit.anubis.model.CheckId
import ch.nokillswit.anubis.model.CheckKind
import ch.nokillswit.anubis.model.CheckOutcome
import ch.nokillswit.anubis.model.Provenance
import ch.nokillswit.anubis.model.ReadsRepo

/**
 * [DocTargets] with three more cases (DESIGN.md M2-6d, docs.v3), the `doc-names` of the pack; the documents read, the bounds, the
 * anchors and the findings are the same code.
 *
 * - **More bare names (rule X).** A bare name counts when its extension is one an own file of the repo has and that extension is
 *   a source one or one of [DocNames.MORE_EXTENSIONS] (`sh`, `sql`, `json`, `yaml`, `yml`, `toml`), so `gates.sh` and
 *   `compose.yaml` are read. Resolution is unchanged: any file or symlink of the tree with that base name. A closed list: `md`,
 *   `txt` and `properties` were measured and are mostly table columns, exported files and JSON paths.
 * - **A number pattern (rule Q).** A counted name that no file has, and that is a pattern ([NumberPattern]: `format-N.json`)
 *   that the base name of some file fits, counts in `names` and `pattern_names`, with no finding.
 * - **A directory git ignores (rule D).** A directory span that names no directory, whose first ignored directory a committed
 *   `.gitignore` ignores and the commit holds nothing of, under a directory the commit has ([IgnoreRules], as in [DocPaths]),
 *   counts in `dirs` and `ignored_dirs`, not `missing_dirs`, with no finding. A span with an elision is missing as before.
 *
 * A `.gitignore` is read only when a missing directory needs it, within [ignore]: over a bound is an error, never a partial count.
 *
 * Measurements: `anchors`, `broken_anchors`, `names`, `unresolved_names`, `pattern_names`, `dirs`, `missing_dirs` and
 * `ignored_dirs`. A pure function of the tree.
 */
class NamedTargets(
    private val maxDocs: Int = DocReferences.MAX_DOCS,
    private val maxBytes: Int = ManifestFiles.MAX_BYTES,
    private val maxTotalBytes: Long = DocReferences.MAX_TOTAL_BYTES,
    private val batchBytes: Long = ReadBounds.BATCH_BYTES,
    private val maxLinks: Int = DocTargets.MAX_LINKS,
    private val ignore: IgnoreBounds = IgnoreBounds(),
) : Check, ReadsRepo {
    override val id = ID
    override val kind = CheckKind.SCRIPT
    override val measures = setOf(
        "anchors", "broken_anchors", "names", "unresolved_names", "pattern_names", "dirs", "missing_dirs", "ignored_dirs",
    )

    override fun run(context: CheckContext): CheckOutcome = try {
        val tree = context.source.tree
        val bounds = TargetBounds(maxDocs, maxBytes, maxTotalBytes, batchBytes, maxLinks)
        targetsOf(tree, bounds, PROVENANCE, DocNames.extensions(tree), ignore)
    } catch (e: UnreadableManifest) {
        CheckOutcome.failed(e.reason, PROVENANCE)
    }

    companion object {
        val ID = CheckId("doc-names")
        private val PROVENANCE = Provenance("repo-files", "doc-names-1")
    }
}
