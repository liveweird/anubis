package ch.nokillswit.anubis.checks

import ch.nokillswit.anubis.model.Check
import ch.nokillswit.anubis.model.CheckContext
import ch.nokillswit.anubis.model.CheckId
import ch.nokillswit.anubis.model.CheckKind
import ch.nokillswit.anubis.model.CheckOutcome
import ch.nokillswit.anubis.model.Direction
import ch.nokillswit.anubis.model.Finding
import ch.nokillswit.anubis.model.Measurement
import ch.nokillswit.anubis.model.Provenance
import ch.nokillswit.anubis.model.ReadsRepo
import ch.nokillswit.anubis.model.RepoTree
import ch.nokillswit.anubis.model.Severity

/**
 * The suppressions in the repo's own Kotlin, TypeScript and JavaScript, and whether each says why (DESIGN.md M2-7): a Kotlin
 * `@Suppress` or `@SuppressWarnings`, an ESLint `eslint-disable` comment, a TypeScript `@ts-expect-error`, `@ts-ignore` or
 * `@ts-nocheck` comment ([KotlinSuppressions], [ScriptSuppressions] hold the rules and their known errors). A suppression
 * without a comment that says why is a MEDIUM finding at its line.
 *
 * A pure function of the tree, so a commit and its directory measure the same. A bound is never a partial count: more than
 * [maxFiles] source files, a file over [maxBytes] or more than [maxTotalBytes] in all is an error, found on the listing before
 * the first read. The files are read in path order in batches of at most [batchBytes], each scanned and dropped before the next;
 * what is kept between batches is bounded too (counts, and the findings up to the cap).
 *
 * Measurements: `count` (every suppression), `unjustified`, `kotlin_suppress`, `eslint_disable` and `ts_directive` (which sum to
 * `count`), and `source_files`.
 */
class Suppressions(
    private val maxFiles: Int = MAX_FILES,
    private val maxBytes: Int = ManifestFiles.MAX_BYTES,
    private val maxTotalBytes: Long = MAX_TOTAL_BYTES,
    private val batchBytes: Long = BATCH_BYTES,
) : Check, ReadsRepo {
    override val id = ID
    override val kind = CheckKind.SCRIPT
    override val measures = setOf("count", "unjustified", "kotlin_suppress", "eslint_disable", "ts_directive", "source_files")

    override fun run(context: CheckContext): CheckOutcome = try {
        measure(context.source.tree)
    } catch (e: UnreadableManifest) {
        CheckOutcome.failed(e.reason, PROVENANCE)
    }

    private fun measure(tree: RepoTree): CheckOutcome {
        val files = SourceFiles.of(tree, maxFiles, maxBytes, maxTotalBytes)
        val tally = Tally()
        SourceFiles.batches(files, batchBytes).forEach { batch ->
            tally.add(tree.read(batch).flatMap { (path, text) -> inFile(path, text) })
        }
        return outcome(files.size, tally)
    }

    private fun inFile(path: String, text: String): List<Pair<String, Suppression>> {
        val kotlin = SourceFiles.language(path) == SourceLanguage.KOTLIN
        return (if (kotlin) KotlinSuppressions.find(text) else ScriptSuppressions.find(text)).map { path to it }
    }

    private fun outcome(sourceFiles: Int, tally: Tally): CheckOutcome {
        val notes = if (sourceFiles == 0) listOf(Finding(".", null, Severity.LOW, NO_SOURCE)) else tally.findings()
        val measurements = listOf(count("count", tally.kinds.values.sum()), count("unjustified", tally.unjustified)) +
            SuppressionKind.entries.map { count(it.measurement, tally.kinds.getValue(it)) } + count("source_files", sourceFiles)
        return CheckOutcome(measurements, notes, PROVENANCE)
    }

    private fun count(name: String, value: Int) = Measurement(name, value.toDouble(), "count", Direction.LOWER_IS_BETTER)

    companion object {
        val ID = CheckId("suppressions")

        /** The most source files read: a repo with more is refused, not sampled. */
        const val MAX_FILES = 20_000

        /** The most bytes of source read in all: 256 MiB. */
        const val MAX_TOTAL_BYTES = 256L * 1024 * 1024

        /** The most bytes read at a time: 8 MiB, well under the 64 MiB one `git cat-file --batch` answer is held to. */
        const val BATCH_BYTES = 8L * 1024 * 1024
        private const val NO_SOURCE = "the repo has no Kotlin, TypeScript or JavaScript source of its own"
        private val PROVENANCE = Provenance("repo-files", "suppressions-1")
    }
}

/**
 * What the batches found so far, held in bounded memory: the count per kind, the number without a reason, and only the first
 * [DocFindings.CAP] + 1 of their findings in path, line and message order (the one past the cap names where "and N more" points).
 */
private class Tally {
    val kinds = SuppressionKind.entries.associateWith { 0 }.toMutableMap()
    var unjustified = 0
        private set
    private var kept = emptyList<Finding>()

    fun add(found: List<Pair<String, Suppression>>) {
        found.forEach { (_, one) -> kinds[one.kind] = kinds.getValue(one.kind) + 1 }
        val bare = found.filterNot { it.second.justified }.map { (path, one) -> finding(path, one) }
        unjustified += bare.size
        kept = (kept + bare).sortedWith(ORDER).take(DocFindings.CAP + 1)
    }

    /** The first [DocFindings.CAP] findings, then "and N more" at the first omitted one's file. */
    fun findings(): List<Finding> {
        val more = kept.getOrNull(DocFindings.CAP)?.let {
            Finding(it.path, null, Severity.LOW, "and ${unjustified - DocFindings.CAP} more")
        }
        return kept.take(DocFindings.CAP) + listOfNotNull(more)
    }

    private fun finding(path: String, found: Suppression) =
        Finding(path, found.line, Severity.MEDIUM, "${found.text} has no comment that says why")
}

private val ORDER = compareBy<Finding>({ it.path }, { it.line }, { it.message })
