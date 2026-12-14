package ch.nokillswit.anubis

import ch.nokillswit.anubis.checks.DocFindings
import ch.nokillswit.anubis.checks.KotlinFunctions
import ch.nokillswit.anubis.checks.ReadBounds
import ch.nokillswit.anubis.checks.ScriptFunctions
import ch.nokillswit.anubis.engine.LazyRepoSource
import ch.nokillswit.anubis.model.Check
import ch.nokillswit.anubis.model.CheckContext
import ch.nokillswit.anubis.model.CheckKind
import ch.nokillswit.anubis.model.CheckOutcome
import ch.nokillswit.anubis.model.Direction
import ch.nokillswit.anubis.model.ReadsRepo
import ch.nokillswit.anubis.model.RepoRef
import ch.nokillswit.anubis.model.Severity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What `kotlin-functions` and `script-functions` measure, over repos held in memory: the same rules for the two languages. */
class FunctionChecksTest {
    private val repo = RepoRef.of("https://github.com/liveweird/complicated")

    /** One language's check, how its functions are written and its limits, so that a test is written once. */
    private class Language(
        val check: (ReadBounds) -> Check,
        val extension: String,
        val keyword: String,
        val maxLines: Int,
        val maxDecisions: Int,
        val other: String,
    ) {
        /** A function of [lines] lines (at least 3) that makes [ifs] decisions. */
        fun function(name: String, lines: Int, ifs: Int = 0): String =
            "$keyword $name() {\n" + "    if (x) {}\n".repeat(ifs) + "    work()\n".repeat(lines - 2 - ifs) + "}\n"

        val id: String get() = check(ReadBounds()).id.value

        fun path(name: String) = "src/$name.$extension"
    }

    private val kotlin = Language({ KotlinFunctions(it) }, "kt", "fun", 100, 25, "ts")
    private val script = Language({ ScriptFunctions(it) }, "ts", "function", 360, 50, "kt")
    private val languages = listOf(kotlin, script)

    private fun run(language: Language, files: Map<String, String>, bounds: ReadBounds = ReadBounds()): CheckOutcome =
        run(language, MemoryTree(files), bounds)

    private fun run(language: Language, tree: MemoryTree, bounds: ReadBounds = ReadBounds()): CheckOutcome =
        language.check(bounds).run(CheckContext(repo, LazyRepoSource(FakeWorkspace(mapOf(repo.name to tree)), repo)))

    private fun measured(outcome: CheckOutcome): Map<String, Int> = outcome.measurements.associate { it.name to it.value.toInt() }

    private fun lines(outcome: CheckOutcome): List<String> = outcome.findings.map { it.toString() }

    /** The measurements: the 90th percentile and the maximum of the lengths are [lines] when they are one function's or all alike. */
    private fun counts(functions: Int = 0, long: Int = 0, complex: Int = 0, lines: Int = 0, decisions: Int = 0) = mapOf(
        "functions" to functions, "long_functions" to long, "complex_functions" to complex, "function_lines_p90" to lines,
        "function_lines_max" to lines, "decision_points_max" to decisions,
    )

    @Test
    fun `each check is a script that declares what it measures and reads the repo`() {
        for (language in languages) {
            val check = language.check(ReadBounds())
            assertEquals(CheckKind.SCRIPT, check.kind)
            assertEquals(language.id, check.id.value)
            val outcome = run(language, mapOf(language.path("A") to language.function("a", 5)))
            assertEquals(check.measures, outcome.measurements.map { it.name }.toSet())
            assertEquals(
                listOf("count", "count", "count", "lines", "lines", "count"),
                outcome.measurements.map { it.unit },
            )
            assertEquals(setOf(Direction.LOWER_IS_BETTER), outcome.measurements.map { it.direction }.toSet())
            assertEquals("${language.id}-1", outcome.provenance?.version)
            assertEquals("repo-files", outcome.provenance?.source)
            assertNull(outcome.error)
            val any: Any = check
            assertTrue(any is ReadsRepo)
        }
        assertEquals(KotlinFunctions.ID, KotlinFunctions().id)
        assertEquals(ScriptFunctions.ID, ScriptFunctions().id)
    }

    @Test
    fun `the limits are the family's consensus`() {
        assertEquals(100, KotlinFunctions.MAX_LINES)
        assertEquals(25, KotlinFunctions.MAX_DECISIONS)
        assertEquals(360, ScriptFunctions.MAX_LINES)
        assertEquals(50, ScriptFunctions.MAX_DECISIONS)
    }

    @Test
    fun `a function is long over the limit and complex over the limit, not at it`() {
        for (language in languages) {
            val atLimits = run(
                language,
                mapOf(
                    language.path("Lines") to language.function("lines", language.maxLines),
                    language.path("Branches") to language.function("branches", 3 + language.maxDecisions, language.maxDecisions - 1),
                ),
            )
            assertEquals(
                counts(functions = 2, lines = language.maxLines, decisions = language.maxDecisions),
                measured(atLimits),
            )
            assertEquals(emptyList(), atLimits.findings)
            val over = run(
                language,
                mapOf(
                    language.path("Lines") to language.function("lines", language.maxLines + 1),
                    language.path("Branches") to language.function("branches", 3 + language.maxDecisions, language.maxDecisions),
                ),
            )
            assertEquals(
                counts(
                    functions = 2, long = 1, complex = 1, lines = language.maxLines + 1,
                    decisions = language.maxDecisions + 1,
                ),
                measured(over),
            )
            assertEquals(
                listOf(
                    "src/Branches.${language.extension}:1: ${language.keyword} branches: ${language.maxDecisions + 1} decision points " +
                        "(over ${language.maxDecisions})",
                    "src/Lines.${language.extension}:1: ${language.keyword} lines: ${language.maxLines + 1} lines " +
                        "(over ${language.maxLines})",
                ),
                lines(over),
            )
            assertEquals(setOf(Severity.MEDIUM), over.findings.map { it.severity }.toSet())
        }
    }

    @Test
    fun `a function that is both long and complex is two findings, at its first line`() {
        for (language in languages) {
            val both = "\n" + language.function("both", language.maxLines + 5, language.maxDecisions + 5)
            val outcome = run(language, mapOf(language.path("A") to both))
            assertEquals(2, outcome.findings.size)
            assertEquals(listOf(2, 2), outcome.findings.map { it.line })
            assertEquals(
                counts(
                    functions = 1, long = 1, complex = 1, lines = language.maxLines + 5,
                    decisions = language.maxDecisions + 6,
                ),
                measured(outcome),
            )
        }
    }

    @Test
    fun `the 90th percentile is the nearest rank over the lengths of all the functions of all the files`() {
        for (language in languages) {
            fun p90(lengths: List<Int>): Int {
                val files = lengths.mapIndexed { index, length -> language.path("F$index") to language.function("f$index", length) }
                return measured(run(language, files.toMap())).getValue("function_lines_p90")
            }
            assertEquals(5, p90(listOf(5)))
            assertEquals(11, p90((3..12).toList()))
            assertEquals(12, p90((3..13).toList()))
            assertEquals(3, p90(List(9) { 3 } + 50))
            assertEquals(50, p90(List(8) { 3 } + listOf(50, 50)))
        }
    }

    @Test
    fun `several functions in a file, nested ones included, are all counted`() {
        val outcome = run(
            kotlin,
            mapOf("src/A.kt" to "fun a() {\n    fun b() = 1\n    if (x) {}\n}\nfun c() = 2\n"),
        )
        assertEquals(counts(functions = 3, lines = 4, decisions = 2), measured(outcome))
    }

    @Test
    fun `only main code is read`() {
        for (language in languages) {
            val big = language.function("big", language.maxLines + 1)
            val ext = language.extension
            val outcome = run(
                language,
                mapOf(
                    "src/Main.$ext" to big,
                    "src/test/Main.$ext" to big,
                    "tests/Main.$ext" to big,
                    "web/src/Main.test.$ext" to big,
                    "web/src/Main.spec.$ext" to big,
                    "e2e/tests/Main.$ext" to big,
                    "dist/Main.$ext" to big,
                    "build/Main.$ext" to big,
                    "node_modules/x/Main.$ext" to big,
                    "src/generated/Main.$ext" to big,
                    "src/integrationTest/Main.$ext" to big,
                    "fixtures/repos/x/Main.$ext" to big,
                    "web/src/api/schema.ts" to big,
                    "build.gradle.kts" to big,
                    "types.d.ts" to big,
                    "src/Main.${language.other}" to big,
                    "README.md" to big,
                ),
            )
            assertEquals(listOf("src/Main.$ext"), outcome.findings.map { it.path })
            assertEquals(1, measured(outcome).getValue("functions"))
        }
    }

    @Test
    fun `a non-Gradle Kotlin script and every script extension is read`() {
        val kotlinFiles = mapOf(
            "tools/run.main.kts" to "fun a() = 1\n", "A.kt" to "fun b() = 1\n", "settings.gradle.kts" to "fun c() = 1\n",
        )
        assertEquals(2, measured(run(kotlin, kotlinFiles)).getValue("functions"))
        val scriptFiles = listOf("a.ts", "b.tsx", "c.mts", "d.cts", "e.js", "f.jsx", "g.mjs", "h.cjs").associateWith { "function f() {}\n" }
        assertEquals(8, measured(run(script, scriptFiles)).getValue("functions"))
    }

    @Test
    fun `at most fifty findings are listed and one line counts the rest`() {
        for (language in languages) {
            val long = language.function("f", language.maxLines + 1)
            val files = (1..60).associate { language.path("F${it.toString().padStart(2, '0')}") to long }
            val outcome = run(language, files)
            assertEquals(60, measured(outcome).getValue("long_functions"))
            assertEquals(DocFindings.CAP + 1, outcome.findings.size)
            assertEquals(
                "${language.path("F01")}:1: ${language.keyword} f: ${language.maxLines + 1} lines (over ${language.maxLines})",
                lines(outcome).first(),
            )
            assertEquals("${language.path("F51")}: and 10 more", lines(outcome).last())
            assertEquals(Severity.LOW, outcome.findings.last().severity)
            assertEquals(outcome, run(language, files, ReadBounds(batchBytes = 1)))
            assertEquals(outcome, run(language, files.toList().reversed().toMap(), ReadBounds(batchBytes = 1)))
        }
    }

    @Test
    fun `a repo with no main source of the language measures zeros and says so`() {
        val expected = mapOf(
            kotlin to ".: the repo has no Kotlin main source of its own",
            script to ".: the repo has no TypeScript or JavaScript main source of its own",
        )
        for (language in languages) {
            val outcome = run(language, mapOf("README.md" to "# hi\n", "src/test/A.${language.extension}" to language.function("a", 5)))
            assertEquals(counts(), measured(outcome))
            assertEquals(listOf(expected.getValue(language)), lines(outcome))
            assertEquals(Severity.LOW, outcome.findings.single().severity)
            assertEquals(measured(run(language, emptyMap())), measured(outcome))
        }
    }

    @Test
    fun `a repo with source and no function measures zeros without a finding`() {
        for (language in languages) {
            val outcome = run(language, mapOf(language.path("A") to "val x = 1\n", language.path("B") to ""))
            assertEquals(counts(), measured(outcome))
            assertEquals(emptyList(), outcome.findings)
            assertNull(outcome.error)
        }
    }

    private fun refused(language: Language, tree: MemoryTree, bounds: ReadBounds, reason: String) {
        val outcome = run(language, tree, bounds)
        assertEquals(reason, outcome.error)
        assertEquals(emptyList(), outcome.measurements)
        assertNotNull(outcome.provenance)
        assertEquals(0, tree.reads)
    }

    @Test
    fun `a bound is an error with no measurement, found before the first read, and counts only the files the check reads`() {
        for (language in languages) {
            val files = mapOf(
                language.path("A") to "0123456789", language.path("B") to "abc", language.path("C") to "x",
                "src/Other.${language.other}" to "a".repeat(1000), "src/test/T.${language.extension}" to "a".repeat(1000),
            )
            val tree = MemoryTree(files)
            refused(language, tree, ReadBounds(maxFiles = 2), "the repo has 3 files to read, over the 2 read")
            refused(language, tree, ReadBounds(maxBytes = 5), "${language.path("A")} is 10 bytes, over the 5 bytes read")
            refused(language, tree, ReadBounds(maxTotalBytes = 13), "the files to read are 14 bytes in all, over the 13 read")
            val atTheLimits = run(language, tree, ReadBounds(maxFiles = 3, maxBytes = 10, maxTotalBytes = 14))
            assertNull(atTheLimits.error)
        }
    }

    @Test
    fun `every file is read once across the batches, and the batch size changes no number`() {
        for (language in languages) {
            val long = language.maxLines + 1
            val files = (1..20).associate { language.path("F$it") to language.function("f$it", if (it % 3 == 0) long else 5) }
            val whole = run(language, MemoryTree(files))
            val tree = MemoryTree(files)
            val small = run(language, tree, ReadBounds(batchBytes = 30))
            assertEquals(20, tree.reads)
            assertEquals(whole, small)
            assertEquals(counts(functions = 20, long = 6, lines = long, decisions = 1), measured(small))
        }
    }

    @Test
    fun `two runs over the same tree are equal`() {
        val files = mapOf("A.kt" to "fun a() = 1\n", "b.ts" to "const f = () => 1\n")
        assertEquals(run(kotlin, files), run(kotlin, files))
        assertEquals(run(script, files), run(script, files))
    }
}
