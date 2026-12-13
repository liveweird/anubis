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
import ch.nokillswit.anubis.model.RepoSource
import ch.nokillswit.anubis.model.Severity

/**
 * The shape of a repo's test pyramid (DESIGN.md M2-5c, `tests.v1`): how many tests it declares in each layer (unit, integration,
 * end-to-end), each layer's share of them, and how many layers hold more tests than the one beneath them. Read from the test
 * files of the snapshot alone ([TestFiles] holds the layer rule, which is provisional: Q18): nothing is built or run, no artifact
 * is read and nothing is asked of GitHub, so every repo is measured. A test is one the code declares ([KotlinTests],
 * [ScriptTests]), whether or not a run executes it.
 *
 * A pure function of the tree, so a commit and its directory measure the same. A bound is never a partial count: more than
 * [ReadBounds.maxFiles] test files, a test file over [ReadBounds.maxBytes] or more than [ReadBounds.maxTotalBytes] of them in all
 * is an error, found on the listing before the first read (as for [Suppressions]); only test files are listed and read. What is
 * kept between batches is three counts and the directories of the end-to-end configs.
 *
 * Measurements: `tests`, `unit_tests`, `integration_tests`, `e2e_tests` and `test_files` (the test files read, with or without a
 * test) always; `unit_share_pct`, `integration_share_pct`, `e2e_share_pct` (of `tests`) and `inversions` (0 to 2: integration over
 * unit, end-to-end over integration) only when the repo declares a test. With none they are left out and a LOW finding says so: a
 * share of nothing is no number, and a pyramid of nothing is no pass. Findings: one MEDIUM for each inversion, and one LOW for each
 * directory that holds a Playwright or Cypress config with no counted test under it (its tests are named another way), at most
 * [DocFindings.CAP] and then "and N more".
 */
class PyramidShape(private val bounds: ReadBounds = ReadBounds()) : Check, ReadsRepo {
    override val id = ID
    override val kind = CheckKind.SCRIPT

    /** The three shares and `inversions` are left out, with a finding, when the repo declares no test. */
    override val measures = setOf(
        "tests", "unit_tests", "integration_tests", "e2e_tests", "unit_share_pct", "integration_share_pct", "e2e_share_pct",
        "inversions", "test_files",
    )

    override fun run(context: CheckContext): CheckOutcome = try {
        measure(context.source)
    } catch (e: UnreadableManifest) {
        CheckOutcome.failed(e.reason, PROVENANCE)
    }

    private fun measure(source: RepoSource): CheckOutcome {
        val tree = source.tree
        val files = SourceFiles.of(tree, bounds.maxFiles, bounds.maxBytes, bounds.maxTotalBytes, TestFiles::isTestFile)
        // From the names alone, not `source.facts`: a malformed package.json must not cost the count (the facts parse it).
        val e2eDirs = TestFiles.e2eConfigDirs(tree.files.map { it.path }.filter(OwnFiles::isOwn))
        val tally = ShapeTally(e2eDirs)
        SourceFiles.batches(files, bounds.batchBytes).forEach { batch ->
            tree.read(batch).forEach { (path, text) -> tally.add(path, TestFiles.shape(path, text, e2eDirs)) }
        }
        return CheckOutcome(tally.measurements(files.size), tally.findings(files.size), PROVENANCE)
    }

    companion object {
        val ID = CheckId("pyramid-shape")
        private val PROVENANCE = Provenance("repo-files", "pyramid-shape-1")
    }
}

/**
 * What the batches found so far, in bounded memory: the tests of each layer, and the directories with an end-to-end config under
 * which no test has been counted yet.
 */
private class ShapeTally(e2eDirs: List<String>) {
    private val tests = TestLayer.entries.associateWith { 0 }.toMutableMap()
    private val untested = e2eDirs.toSortedSet()

    fun add(path: String, file: TestFileShape) {
        tests[file.layer] = tests.getValue(file.layer) + file.tests
        if (file.layer == TestLayer.E2E && file.tests > 0) untested.removeAll { TestFiles.isUnder(path, it) }
    }

    /** The counts, then the shares and the inversions when there is a test to share, then the files read. */
    fun measurements(files: Int): List<Measurement> {
        val counts = listOf(count("tests", total())) + TestLayer.entries.map { count("${it.key}_tests", tests.getValue(it)) }
        val shape = if (total() == 0) emptyList() else TestLayer.entries.map { share(it) } + inversions()
        return counts + shape + count("test_files", files)
    }

    fun findings(files: Int): List<Finding> {
        val none = if (total() == 0) listOf(note(ROOT, "no test was found in $files test file(s): $NOT_MEASURED")) else emptyList()
        val upsideDown = inverted().map { (lower, upper) ->
            val message = "${tests.getValue(upper)} ${upper.key} test(s), more than the ${tests.getValue(lower)} ${lower.key} test(s)"
            Finding(ROOT, null, Severity.MEDIUM, "$message beneath them")
        }
        return none + upsideDown + DocFindings.capped(untested.map { note(it, NO_SPEC) })
    }

    private fun total() = tests.values.sum()

    private fun share(layer: TestLayer): Measurement {
        val direction = if (layer == TestLayer.UNIT) Direction.HIGHER_IS_BETTER else Direction.LOWER_IS_BETTER
        return Measurement("${layer.key}_share_pct", tests.getValue(layer) * PERCENT / total(), "pct", direction)
    }

    /** The neighbouring layers, bottom to top, whose upper one holds more tests than the one beneath it. */
    private fun inverted(): List<Pair<TestLayer, TestLayer>> =
        TestLayer.entries.zipWithNext().filter { (lower, upper) -> tests.getValue(upper) > tests.getValue(lower) }

    private fun inversions() = Measurement("inversions", inverted().size.toDouble(), COUNT, Direction.LOWER_IS_BETTER)

    private fun count(name: String, value: Int) = Measurement(name, value.toDouble(), COUNT, Direction.HIGHER_IS_BETTER)

    private fun note(path: String, message: String) = Finding(path, null, Severity.LOW, message)

    private companion object {
        const val PERCENT = 100.0
        const val COUNT = "count"
        const val ROOT = "."
        const val NOT_MEASURED = "the shares and the inversions are not measured"
        const val NO_SPEC = "a Playwright or Cypress config is here, but no test in a .spec. file under it: its tests are not counted"
    }
}
