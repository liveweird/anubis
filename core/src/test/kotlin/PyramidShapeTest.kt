package ch.nokillswit.anubis

import ch.nokillswit.anubis.checks.PyramidShape
import ch.nokillswit.anubis.checks.ReadBounds
import ch.nokillswit.anubis.engine.LazyRepoSource
import ch.nokillswit.anubis.model.CheckContext
import ch.nokillswit.anubis.model.CheckKind
import ch.nokillswit.anubis.model.CheckOutcome
import ch.nokillswit.anubis.model.Direction
import ch.nokillswit.anubis.model.ReadsRepo
import ch.nokillswit.anubis.model.RepoRef
import ch.nokillswit.anubis.model.RepoTree
import ch.nokillswit.anubis.model.Severity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What `pyramid-shape` measures, over repos held in memory. */
class PyramidShapeTest {
    private val repo = RepoRef.of("https://github.com/liveweird/sample")
    private val harness = "io.ktor.server.testing.testApplication"
    private val config = "export default {}\n"
    private val notMeasured = "the shares and the inversions are not measured"
    private val noSpec = "a Playwright or Cypress config is here, but no test in a .spec. file under it: its tests are not counted"

    private fun run(tree: RepoTree, check: PyramidShape = PyramidShape()): CheckOutcome =
        check.run(CheckContext(repo, LazyRepoSource(FakeWorkspace(mapOf(repo.name to tree)), repo)))

    private fun run(files: Map<String, String>, check: PyramidShape = PyramidShape()) = run(MemoryTree(files), check)

    private fun kotlin(tests: Int, vararg imports: String) =
        imports.joinToString("") { "import $it\n" } + "class T {\n" + (1..tests).joinToString("") { "    @Test fun t$it() {}\n" } + "}\n"

    private fun script(tests: Int, callee: String = "it") = (1..tests).joinToString("") { "$callee(\"t$it\", () => {})\n" }

    private fun CheckOutcome.value(name: String): Double? = measurements.firstOrNull { it.name == name }?.value

    private fun CheckOutcome.lines(): List<String> = findings.map { "${it.severity} ${it.path}: ${it.message}" }

    private val mixed = mapOf(
        "server/src/test/kotlin/ATest.kt" to kotlin(3),
        "server/src/test/kotlin/BTest.kt" to kotlin(2, harness),
        "server/src/test/kotlin/Support.kt" to "fun support() = 1\n",
        "web/src/a.test.ts" to script(4),
        "e2e/playwright.config.ts" to config,
        "e2e/tests/a.spec.ts" to script(1, "test"),
        "server/src/main/kotlin/A.kt" to "@Test fun a() {}\n",
        "web/src/App.tsx" to "it(\"x\", () => {})\n",
    )

    @Test
    fun `a package json the facts cannot read does not cost the count, since the configs are found by name`() {
        val outcome = run(mixed + ("web/package.json" to "{"))
        assertNull(outcome.error)
        assertEquals(10.0, outcome.value("tests"))
        assertEquals(1.0, outcome.value("e2e_tests"))
    }

    /** A tree with [unit], [integration] and [e2e] tests, the last under a Playwright config. */
    private fun layers(unit: Int, integration: Int, e2e: Int) = mapOf(
        "src/test/kotlin/ATest.kt" to kotlin(unit),
        "src/test/kotlin/BTest.kt" to kotlin(integration, harness),
        "e2e/playwright.config.ts" to config,
        "e2e/a.spec.ts" to script(e2e, "test"),
    )

    @Test
    fun `the check is a script that declares what it measures and reads the repo`() {
        val check = PyramidShape()
        assertEquals(CheckKind.SCRIPT, check.kind)
        assertEquals("pyramid-shape", PyramidShape.ID.value)
        assertEquals(PyramidShape.ID, check.id)
        val outcome = run(mixed)
        assertEquals(check.measures, outcome.measurements.map { it.name }.toSet())
        assertEquals(
            listOf(
                "tests count HIGHER_IS_BETTER", "unit_tests count HIGHER_IS_BETTER", "integration_tests count HIGHER_IS_BETTER",
                "e2e_tests count HIGHER_IS_BETTER", "unit_share_pct pct HIGHER_IS_BETTER", "integration_share_pct pct LOWER_IS_BETTER",
                "e2e_share_pct pct LOWER_IS_BETTER", "inversions count LOWER_IS_BETTER", "test_files count HIGHER_IS_BETTER",
            ),
            outcome.measurements.map { "${it.name} ${it.unit} ${it.direction}" },
        )
        assertEquals(Direction.entries.toSet(), outcome.measurements.map { it.direction }.toSet())
        assertEquals("repo-files", outcome.provenance?.source)
        assertEquals("pyramid-shape-1", outcome.provenance?.version)
        assertNull(outcome.error)
        val any: Any = check
        assertTrue(any is ReadsRepo)
    }

    @Test
    fun `the tests of each layer are counted, with each layer's share`() {
        val outcome = run(mixed)
        assertEquals(
            listOf(
                "tests", "unit_tests", "integration_tests", "e2e_tests", "unit_share_pct", "integration_share_pct", "e2e_share_pct",
                "inversions", "test_files",
            ),
            outcome.measurements.map { it.name },
        )
        assertEquals(listOf(10.0, 7.0, 2.0, 1.0, 70.0, 20.0, 10.0, 0.0, 5.0), outcome.measurements.map { it.value })
        assertEquals(emptyList(), outcome.lines())
        assertNull(outcome.error)
    }

    @Test
    fun `a layer with more tests than the one beneath it is an inversion, each with a finding`() {
        val both = run(layers(unit = 1, integration = 2, e2e = 3))
        assertEquals(2.0, both.value("inversions"))
        assertEquals(
            listOf(
                "MEDIUM .: 2 integration test(s), more than the 1 unit test(s) beneath them",
                "MEDIUM .: 3 e2e test(s), more than the 2 integration test(s) beneath them",
            ),
            both.lines(),
        )
        val equal = run(layers(unit = 2, integration = 2, e2e = 2))
        assertEquals(0.0, equal.value("inversions"))
        assertEquals(emptyList(), equal.lines())
        val middle = run(layers(unit = 0, integration = 1, e2e = 0))
        assertEquals(1.0, middle.value("inversions"))
        val inversion = "MEDIUM .: 1 integration test(s), more than the 0 unit test(s) beneath them"
        assertTrue(inversion in middle.lines(), middle.lines().toString())
    }

    @Test
    fun `a repo that declares no test measures the counts and no share, with a note`() {
        val cases = listOf(
            emptyMap<String, String>() to 0,
            mapOf("README.md" to "# x\n", "src/main/kotlin/A.kt" to "fun a() = 1\n", "web/src/App.tsx" to "export const a = 1\n") to 0,
            mapOf("src/test/kotlin/Support.kt" to "fun support() = 1\n") to 1,
        )
        cases.forEach { (files, testFiles) ->
            val outcome = run(files)
            assertEquals(
                listOf("tests", "unit_tests", "integration_tests", "e2e_tests", "test_files"),
                outcome.measurements.map { it.name },
            )
            assertEquals(listOf(0.0, 0.0, 0.0, 0.0, testFiles.toDouble()), outcome.measurements.map { it.value })
            assertEquals(listOf("LOW .: no test was found in $testFiles test file(s): $notMeasured"), outcome.lines())
            assertNull(outcome.error)
        }
    }

    @Test
    fun `an e2e config with no counted test under it is said, one with tests is not`() {
        val beneath = mapOf("src/test/kotlin/ATest.kt" to kotlin(3), "src/test/kotlin/BTest.kt" to kotlin(2, harness))
        val none = run(beneath + mapOf("web/playwright.config.ts" to config))
        assertEquals(listOf("LOW web: $noSpec"), none.lines())
        assertEquals(60.0, none.value("unit_share_pct"))
        val twoDirs = run(
            beneath + mapOf(
                "a/playwright.config.ts" to config, "b/cypress.config.js" to "module.exports = {}\n",
                "a/x.spec.ts" to script(1, "test"), "b/y.spec.ts" to "test.skip(\"later\", () => {})\n",
            ),
        )
        assertEquals(listOf("LOW b: $noSpec"), twoDirs.lines())
        val root = run(beneath + mapOf("playwright.config.ts" to config, "x.spec.ts" to script(1, "test")))
        assertEquals(emptyList(), root.lines())
        assertEquals(1.0, root.value("e2e_tests"))
    }

    @Test
    fun `only the repo's own test files are read`() {
        val files = mapOf(
            "fixtures/repos/x/src/test/kotlin/ATest.kt" to kotlin(1), "node_modules/x/a.test.js" to script(1),
            "src/test/resources/a.spec.ts" to script(1, "test"), "build/x/src/test/kotlin/A.kt" to kotlin(1),
            "sample-data/x/a.test.mjs" to script(1), "src/test/kotlin/RealTest.kt" to kotlin(1),
        ) + (1..10).associate { "src/main/kotlin/M$it.kt" to "fun m$it() = $it\n" }
        val tree = MemoryTree(files)
        val outcome = run(tree)
        assertEquals(1.0, outcome.value("tests"))
        assertEquals(1.0, outcome.value("test_files"))
        assertEquals(1, tree.reads)
    }

    @Test
    fun `a bound is an error with no measurement, found before the first read`() {
        val files = mapOf("src/test/kotlin/A.kt" to "0123456789", "src/test/kotlin/B.kt" to "012", "src/test/kotlin/C.kt" to "0") +
            (1..40).associate { "src/main/kotlin/M$it.kt" to "fun m$it() = $it // a main file longer than any bound here\n" }
        listOf(
            ReadBounds(maxFiles = 2) to "the repo has 3 files to read, over the 2 read",
            ReadBounds(maxBytes = 5) to "src/test/kotlin/A.kt is 10 bytes, over the 5 bytes read",
            ReadBounds(maxTotalBytes = 13) to "the files to read are 14 bytes in all, over the 13 read",
        ).forEach { (bounds, reason) ->
            val tree = MemoryTree(files)
            val outcome = run(tree, PyramidShape(bounds))
            assertEquals(reason, outcome.error)
            assertEquals(emptyList(), outcome.measurements)
            assertEquals("pyramid-shape-1", outcome.provenance?.version)
            assertEquals(0, tree.reads)
        }
        listOf(ReadBounds(maxFiles = 3), ReadBounds(maxBytes = 10), ReadBounds(maxTotalBytes = 14)).forEach {
            assertNull(run(files, PyramidShape(it)).error)
        }
    }

    @Test
    fun `every test file is read once across the batches, and the batch size changes no number`() {
        val files = (1..8).associate { "src/test/kotlin/U${it}Test.kt" to kotlin(it) } +
            (1..6).associate { "src/test/kotlin/I${it}Test.kt" to kotlin(it, harness) } +
            (1..3).associate { "web/src/s$it.test.ts" to script(it) } +
            (1..3).associate { "e2e/tests/e$it.spec.ts" to script(it, "test") } + ("e2e/playwright.config.ts" to config)
        val whole = run(files)
        listOf(kotlin(3).toByteArray().size * 3L, 1L).forEach { batchBytes ->
            val tree = MemoryTree(files)
            assertEquals(whole, run(tree, PyramidShape(ReadBounds(batchBytes = batchBytes))))
            assertEquals(20, tree.reads)
        }
        assertEquals(20.0, whole.value("test_files"))
    }

    @Test
    fun `the test files are asked for one batch at a time`() {
        val files = (1..6).associate { "src/test/kotlin/T$it.kt" to kotlin(1) }
        val size = kotlin(1).toByteArray().size.toLong()
        val tree = BatchRecordingTree(MemoryTree(files))
        run(tree, PyramidShape(ReadBounds(batchBytes = 2 * size)))
        assertEquals(listOf(2, 2, 2), tree.batches)
        val whole = BatchRecordingTree(MemoryTree(files))
        run(whole)
        assertEquals(listOf(6), whole.batches)
    }

    @Test
    fun `more e2e configs without a test than the cap end in one more line`() {
        val files = (1..51).associate { "d%02d/playwright.config.ts".format(it) to config } + ("src/a.test.ts" to script(1))
        val outcome = run(files)
        assertEquals(51, outcome.findings.size)
        assertEquals((1..50).map { "d%02d".format(it) }, outcome.findings.take(50).map { it.path })
        assertTrue(outcome.findings.take(50).all { it.severity == Severity.LOW && it.message == noSpec })
        assertEquals("LOW d51: and 1 more", outcome.lines().last())
    }

    @Test
    fun `two runs over the same tree are equal`() {
        assertEquals(run(mixed), run(mixed))
    }
}
