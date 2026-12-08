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
import java.util.TreeMap

/** The bounds on what a check of the repo's source reads, as [Suppressions] holds them; a test narrows them. */
class ReadBounds(
    val maxFiles: Int = Suppressions.MAX_FILES,
    val maxBytes: Int = ManifestFiles.MAX_BYTES,
    val maxTotalBytes: Long = Suppressions.MAX_TOTAL_BYTES,
    val batchBytes: Long = Suppressions.BATCH_BYTES,
)

/** The size and the decisions over which a function is flagged. */
internal class FunctionLimits(val lines: Int, val decisions: Int)

/** What differs between the two checks: the language, the limits, the words, who measured, and the scanner. */
internal class FunctionFamily(
    val language: SourceLanguage,
    val limits: FunctionLimits,
    val noSource: String,
    val provenance: Provenance,
    val scan: (String) -> List<FunctionSpan>,
)

/**
 * What the batches of functions found so far, in bounded memory: the counts, the lengths as a histogram (a length and how many
 * functions have it, so the 90th percentile needs no list of functions), and only the first [DocFindings.CAP] + 1 findings in path,
 * line and message order (the one past the cap names where "and N more" points).
 */
internal class FunctionTally(private val limits: FunctionLimits) {
    private var functions = 0
    private var longFunctions = 0
    private var complexFunctions = 0
    private var maxLines = 0
    private var maxDecisions = 0
    private val lengths = TreeMap<Int, Int>()
    private var kept = emptyList<Finding>()

    fun add(path: String, spans: List<FunctionSpan>) {
        val flagged = mutableListOf<Finding>()
        for (span in spans) {
            functions++
            lengths.merge(span.lines, 1, Int::plus)
            maxLines = maxOf(maxLines, span.lines)
            maxDecisions = maxOf(maxDecisions, span.decisions)
            if (span.lines > limits.lines) {
                longFunctions++
                flagged += finding(path, span, "${span.lines} lines (over ${limits.lines})")
            }
            if (span.decisions > limits.decisions) {
                complexFunctions++
                flagged += finding(path, span, "${span.decisions} decision points (over ${limits.decisions})")
            }
        }
        kept = (kept + flagged).sortedWith(FINDING_ORDER).take(DocFindings.CAP + 1)
    }

    private fun finding(path: String, span: FunctionSpan, what: String) =
        Finding(path, span.firstLine, Severity.MEDIUM, "${span.label}: $what")

    /** The first [DocFindings.CAP] findings, then "and N more" at the first omitted one's file. */
    fun findings(): List<Finding> {
        val more = kept.getOrNull(DocFindings.CAP)?.let {
            Finding(it.path, null, Severity.LOW, "and ${longFunctions + complexFunctions - DocFindings.CAP} more")
        }
        return kept.take(DocFindings.CAP) + listOfNotNull(more)
    }

    /** The length under which 90% of the functions lie, nearest rank: the smallest length with at least that share at or under it. */
    private fun linesP90(): Int {
        val rank = (RANK_NUMERATOR * functions + RANK_ROUNDING) / RANK_DENOMINATOR
        val cumulative = lengths.values.runningFold(0, Int::plus).drop(1)
        return if (functions == 0) 0 else lengths.keys.elementAt(cumulative.indexOfFirst { it >= rank })
    }

    fun measurements(): List<Measurement> = listOf(
        measurement("functions", functions, "count"),
        measurement("long_functions", longFunctions, "count"),
        measurement("complex_functions", complexFunctions, "count"),
        measurement("function_lines_p90", linesP90(), "lines"),
        measurement("function_lines_max", maxLines, "lines"),
        measurement("decision_points_max", maxDecisions, "count"),
    )

    private fun measurement(name: String, value: Int, unit: String) = Measurement(name, value.toDouble(), unit, Direction.LOWER_IS_BETTER)

    private companion object {
        /** The rank of the 90th percentile of n items, nearest rank: ceil(0.9 n) = (9 n + 9) / 10 in whole numbers. */
        const val RANK_NUMERATOR = 9
        const val RANK_ROUNDING = 9
        const val RANK_DENOMINATOR = 10
    }
}

/** Reads one language's main source files of a repo in batches and tallies its functions. */
internal class FunctionMeasure(private val family: FunctionFamily, private val bounds: ReadBounds) {
    fun run(context: CheckContext): CheckOutcome = try {
        measure(context.source.tree)
    } catch (e: UnreadableManifest) {
        CheckOutcome.failed(e.reason, family.provenance)
    }

    private fun measure(tree: RepoTree): CheckOutcome {
        val files = SourceFiles.of(tree, bounds.maxFiles, bounds.maxBytes, bounds.maxTotalBytes) {
            SourceFiles.language(it) == family.language && MainSources.isMain(it)
        }
        val tally = FunctionTally(family.limits)
        SourceFiles.batches(files, bounds.batchBytes).forEach { batch ->
            tree.read(batch).forEach { (path, text) -> tally.add(path, family.scan(text)) }
        }
        val notes = if (files.isEmpty()) listOf(Finding(".", null, Severity.LOW, family.noSource)) else tally.findings()
        return CheckOutcome(tally.measurements(), notes, family.provenance)
    }

    companion object {
        val MEASURES = setOf(
            "functions", "long_functions", "complex_functions", "function_lines_p90", "function_lines_max", "decision_points_max",
        )
    }
}

/**
 * The size of the functions in the repo's own main Kotlin (DESIGN.md M2-6b): how many there are, how many are long or complex, and
 * how long and branchy the worst are. Which files: the repo's own Kotlin ([SourceFiles], with its bounds), main code only
 * ([MainSources]: no tests, generated files or `*.gradle.kts` build scripts). What a function is and how it is measured:
 * [KotlinFunctionScan]. A function is LONG over [MAX_LINES] lines and COMPLEX over [MAX_DECISIONS] decision points, the family's
 * consensus on 2026-12-08 from the siblings' `detekt.yml`: `LongMethod` 100 in six of eight (Toadie and Astrid 80),
 * `CyclomaticComplexMethod` 25 in six (Astrid sets none). detekt counts code lines; this counts the lines a function spans, so it
 * is the stricter of the two.
 *
 * A pure function of the tree, so a commit and its directory measure the same. A bound is an error, never a partial count (as for
 * [Suppressions]). A repo with no Kotlin main source measures zeros, with one LOW finding that says so; one with source but no
 * function measures zeros without it (the 90th percentile and the maximum of nothing are 0).
 *
 * Measurements: `functions`, `long_functions`, `complex_functions`, `function_lines_p90` (nearest rank), `function_lines_max` and
 * `decision_points_max`. Findings: each long or complex function at its first line, MEDIUM, at most [DocFindings.CAP] and then
 * "and N more".
 */
class KotlinFunctions(private val bounds: ReadBounds = ReadBounds()) : Check, ReadsRepo {
    override val id = ID
    override val kind = CheckKind.SCRIPT
    override val measures = FunctionMeasure.MEASURES

    override fun run(context: CheckContext): CheckOutcome = FunctionMeasure(FAMILY, bounds).run(context)

    companion object {
        val ID = CheckId("kotlin-functions")

        /** Over this many lines a function is long: detekt's `LongMethod` in the family, at its consensus bar. */
        const val MAX_LINES = 100

        /** Over this many decision points a function is complex: detekt's `CyclomaticComplexMethod` in the family. */
        const val MAX_DECISIONS = 25
        private val FAMILY = FunctionFamily(
            SourceLanguage.KOTLIN,
            FunctionLimits(MAX_LINES, MAX_DECISIONS),
            "the repo has no Kotlin main source of its own",
            Provenance("repo-files", "kotlin-functions-1"),
            KotlinFunctionScan::find,
        )
    }
}

/**
 * The size of the functions in the repo's own main TypeScript and JavaScript (DESIGN.md M2-6b), as [KotlinFunctions] measures
 * Kotlin's: the same files rule and bounds ([SourceFiles], [MainSources]), measurements and findings, over what [ScriptFunctionScan]
 * reads as a function. A function is LONG over [MAX_LINES] lines and COMPLEX over [MAX_DECISIONS] decision points, the family's
 * consensus on 2026-12-08 from the siblings' `eslint.config.js`: `max-lines-per-function` 360 in four of eight (the others 250 to
 * 700), `complexity` 50 in five (35 to 40 in the others). ESLint skips blank and comment lines; this counts the lines a function
 * spans, so it is the stricter of the two.
 */
class ScriptFunctions(private val bounds: ReadBounds = ReadBounds()) : Check, ReadsRepo {
    override val id = ID
    override val kind = CheckKind.SCRIPT
    override val measures = FunctionMeasure.MEASURES

    override fun run(context: CheckContext): CheckOutcome = FunctionMeasure(FAMILY, bounds).run(context)

    companion object {
        val ID = CheckId("script-functions")

        /** Over this many lines a function is long: ESLint's `max-lines-per-function` in the family. */
        const val MAX_LINES = 360

        /** Over this many decision points a function is complex: ESLint's `complexity` in the family. */
        const val MAX_DECISIONS = 50
        private val FAMILY = FunctionFamily(
            SourceLanguage.SCRIPT,
            FunctionLimits(MAX_LINES, MAX_DECISIONS),
            "the repo has no TypeScript or JavaScript main source of its own",
            Provenance("repo-files", "script-functions-1"),
            ScriptFunctionScan::find,
        )
    }
}

private val FINDING_ORDER = compareBy<Finding>({ it.path }, { it.line }, { it.message })
