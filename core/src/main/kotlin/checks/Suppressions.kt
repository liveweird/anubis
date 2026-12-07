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
 * the first read. The files are read in path order in batches of at most [batchBytes], each scanned and dropped before the next.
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
        val found = SourceFiles.batches(files, batchBytes).flatMap { batch ->
            tree.read(batch).flatMap { (path, text) -> inFile(path, text) }
        }
        val kinds = SuppressionKind.entries.associateWith { kind -> found.count { it.second.kind == kind } }
        val unjustified = found.filterNot { it.second.justified }.map { (path, one) -> finding(path, one) }
        return outcome(files.size, kinds, unjustified)
    }

    private fun inFile(path: String, text: String): List<Pair<String, Suppression>> {
        val kotlin = SourceFiles.language(path) == SourceLanguage.KOTLIN
        return (if (kotlin) KotlinSuppressions.find(text) else ScriptSuppressions.find(text)).map { path to it }
    }

    private fun finding(path: String, found: Suppression) =
        Finding(path, found.line, Severity.MEDIUM, "${found.text} has no comment that says why")

    private fun outcome(sourceFiles: Int, kinds: Map<SuppressionKind, Int>, unjustified: List<Finding>): CheckOutcome {
        val sorted = unjustified.sortedWith(compareBy({ it.path }, { it.line }, { it.message }))
        val notes = if (sourceFiles == 0) listOf(Finding(".", null, Severity.LOW, NO_SOURCE)) else DocFindings.capped(sorted)
        val measurements = listOf(count("count", kinds.values.sum()), count("unjustified", unjustified.size)) +
            SuppressionKind.entries.map { count(it.measurement, kinds.getValue(it)) } + count("source_files", sourceFiles)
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
