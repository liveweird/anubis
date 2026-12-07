package ch.nokillswit.anubis

import ch.nokillswit.anubis.checks.DocFindings
import ch.nokillswit.anubis.checks.ManifestFiles
import ch.nokillswit.anubis.checks.SourceFiles
import ch.nokillswit.anubis.checks.SourceLanguage
import ch.nokillswit.anubis.checks.Suppressions
import ch.nokillswit.anubis.engine.LazyRepoSource
import ch.nokillswit.anubis.model.CheckContext
import ch.nokillswit.anubis.model.CheckKind
import ch.nokillswit.anubis.model.CheckOutcome
import ch.nokillswit.anubis.model.Direction
import ch.nokillswit.anubis.model.ReadsRepo
import ch.nokillswit.anubis.model.RepoFile
import ch.nokillswit.anubis.model.RepoRef
import ch.nokillswit.anubis.model.RepoTree
import ch.nokillswit.anubis.model.Severity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What `suppressions` measures, over repos held in memory. */
class SuppressionsTest {
    private val repo = RepoRef.of("https://github.com/liveweird/suppressed")

    private fun run(tree: RepoTree, check: Suppressions = Suppressions()): CheckOutcome =
        check.run(CheckContext(repo, LazyRepoSource(FakeWorkspace(mapOf(repo.name to tree)), repo)))

    private fun run(files: Map<String, String>, check: Suppressions = Suppressions()) = run(MemoryTree(files), check)

    private fun measured(outcome: CheckOutcome): Map<String, Int> = outcome.measurements.associate { it.name to it.value.toInt() }

    private fun lines(outcome: CheckOutcome): List<String> = outcome.findings.map { it.toString() }

    private fun counts(sourceFiles: Int, kotlin: Int = 0, eslint: Int = 0, ts: Int = 0, unjustified: Int = 0) = mapOf(
        "count" to kotlin + eslint + ts, "unjustified" to unjustified, "kotlin_suppress" to kotlin, "eslint_disable" to eslint,
        "ts_directive" to ts, "source_files" to sourceFiles,
    )

    private val bare = "@Suppress(\"x\")\nfun f() = 1\n"

    @Test
    fun `the check is a script that declares what it measures and reads the repo`() {
        val check = Suppressions()
        assertEquals(CheckKind.SCRIPT, check.kind)
        assertEquals("suppressions", Suppressions.ID.value)
        assertEquals(Suppressions.ID, check.id)
        val outcome = run(mapOf("A.kt" to bare))
        assertEquals(check.measures, outcome.measurements.map { it.name }.toSet())
        assertEquals(listOf("count"), outcome.measurements.map { it.unit }.distinct())
        assertEquals(setOf(Direction.LOWER_IS_BETTER), outcome.measurements.map { it.direction }.toSet())
        assertEquals("suppressions-1", outcome.provenance?.version)
        assertNull(outcome.error)
        val any: Any = check
        assertTrue(any is ReadsRepo)
    }

    @Test
    fun `each kind is counted on its own, and the kinds sum to the count`() {
        val outcome = run(
            mapOf(
                "src/Main.kt" to "// why\n@Suppress(\"a\")\nfun a() = 1\n\n@SuppressWarnings(\"b\")\nfun b() = 2\n",
                "web/app.ts" to "// @ts-ignore\nconst x = 1\n// @ts-expect-error: the type is wrong\nconst y = 2\n",
                "web/b.js" to "// eslint-disable-next-line no-x -- legacy\nfoo()\n/* eslint-disable */\n",
            ),
        )
        assertEquals(counts(sourceFiles = 3, kotlin = 2, eslint = 2, ts = 2, unjustified = 3), measured(outcome))
        assertEquals(
            listOf(
                "src/Main.kt:5: @SuppressWarnings(\"b\") has no comment that says why",
                "web/app.ts:1: @ts-ignore has no comment that says why",
                "web/b.js:3: eslint-disable has no comment that says why",
            ),
            lines(outcome),
        )
    }

    @Test
    fun `only the repo's own files are read`() {
        val outcome = run(
            mapOf(
                "src/Main.kt" to bare, "node_modules/lib/index.js" to "// @ts-ignore\n", "build/Gen.kt" to bare,
                "fixtures/repos/x/A.kt" to bare, "samples/B.kt" to bare, "src/test/resources/C.ts" to "// @ts-ignore\n",
            ),
        )
        assertEquals(counts(sourceFiles = 1, kotlin = 1, unjustified = 1), measured(outcome))
        assertEquals(listOf("src/Main.kt:1: @Suppress(\"x\") has no comment that says why"), lines(outcome))
    }

    @Test
    fun `each source extension is read, a declaration file too, and a wrong case or another extension is not`() {
        val kotlin = listOf("A.kt", "b.gradle.kts")
        val script = listOf("a.ts", "b.tsx", "c.mts", "d.cts", "e.js", "f.jsx", "g.mjs", "h.cjs", "types.d.ts")
        val tree = kotlin.associateWith { bare } + script.associateWith { "// @ts-ignore\n" } +
            listOf("A.KT", "a.TS", "b.md", "c.json", "Makefile", "dir.kt/readme", "x.kt.txt", "d.java").associateWith { bare }
        val outcome = run(tree)
        assertEquals(counts(sourceFiles = 11, kotlin = 2, ts = 9, unjustified = 11), measured(outcome))
        assertEquals(SourceLanguage.KOTLIN, SourceFiles.language("a/b/Main.kt"))
        assertEquals(SourceLanguage.SCRIPT, SourceFiles.language("a/b/main.mjs"))
        assertNull(SourceFiles.language("a.b/Makefile"))
        assertNull(SourceFiles.language(".kt.bak"))
        assertEquals(SourceLanguage.KOTLIN, SourceFiles.language(".kt"))
    }

    @Test
    fun `findings are ordered by path then line and say what is unexplained`() {
        val outcome = run(
            mapOf(
                "z/Last.kt" to "\n\n@Suppress(\"z\")\nfun z() = 1\n",
                "a/First.ts" to "const a = 1\n// @ts-nocheck\n",
                "a/First.kt" to "@Suppress(\"b\")\n\n\n@Suppress(\"a\", \"UNCHECKED_CAST\") // fine\n@Suppress(\"c\")\n",
            ),
        )
        assertEquals(
            listOf(
                "a/First.kt:1: @Suppress(\"b\") has no comment that says why",
                "a/First.kt:5: @Suppress(\"c\") has no comment that says why",
                "a/First.ts:2: @ts-nocheck has no comment that says why",
                "z/Last.kt:3: @Suppress(\"z\") has no comment that says why",
            ),
            lines(outcome),
        )
        assertEquals(Severity.MEDIUM, outcome.findings.first().severity)
    }

    @Test
    fun `at most fifty findings are listed and one line counts the rest`() {
        val files = (1..60).associate { "src/F${it.toString().padStart(2, '0')}.kt" to bare }
        val outcome = run(files)
        assertEquals(counts(sourceFiles = 60, kotlin = 60, unjustified = 60), measured(outcome))
        assertEquals(DocFindings.CAP + 1, outcome.findings.size)
        assertEquals("src/F01.kt:1: @Suppress(\"x\") has no comment that says why", outcome.findings.first().toString())
        assertEquals("src/F51.kt: and 10 more", outcome.findings.last().toString())
        assertEquals(Severity.LOW, outcome.findings.last().severity)
        assertEquals(outcome, run(files, Suppressions(batchBytes = 1)))
        assertEquals(outcome, run(files.toList().reversed().toMap(), Suppressions(batchBytes = 1)))
    }

    @Test
    fun `a repo with suppressions that all say why has no finding`() {
        val outcome = run(mapOf("A.kt" to "@Suppress(\"x\") // legacy API\nfun f() = 1\n", "b.ts" to "// @ts-ignore: vendor typing\nx()\n"))
        assertEquals(counts(sourceFiles = 2, kotlin = 1, ts = 1), measured(outcome))
        assertEquals(emptyList(), outcome.findings)
    }

    @Test
    fun `a repo with no source of its own measures zeros and says so`() {
        val outcome = run(mapOf("README.md" to "# hi\n", "node_modules/x/index.js" to "// @ts-ignore\n"))
        assertEquals(counts(sourceFiles = 0), measured(outcome))
        assertEquals(listOf(".: the repo has no Kotlin, TypeScript or JavaScript source of its own"), lines(outcome))
        assertEquals(Severity.LOW, outcome.findings.single().severity)
        assertEquals(measured(run(emptyMap())), measured(outcome))
    }

    private fun refused(tree: MemoryTree, check: Suppressions, reason: String) {
        val outcome = run(tree, check)
        assertEquals(reason, outcome.error)
        assertEquals(emptyList(), outcome.measurements)
        assertNotNull(outcome.provenance)
        assertEquals(0, tree.reads)
    }

    @Test
    fun `a bound is an error with no measurement, found before the first read`() {
        val tree = MemoryTree(mapOf("A.kt" to "0123456789", "B.kt" to "abc", "C.ts" to "x"))
        refused(tree, Suppressions(maxFiles = 2), "the repo has 3 source files, over the 2 read")
        refused(tree, Suppressions(maxBytes = 5), "A.kt is 10 bytes, over the 5 bytes read")
        refused(tree, Suppressions(maxTotalBytes = 13), "the source files are 14 bytes in all, over the 13 read")
        val atTheLimits = run(tree, Suppressions(maxFiles = 3, maxBytes = 10, maxTotalBytes = 14))
        assertNull(atTheLimits.error)
        assertEquals(3, measured(atTheLimits).getValue("source_files"))
    }

    @Test
    fun `a file is over the bound at its limit plus one, not at its limit`() {
        assertNull(run(mapOf("A.kt" to "12345"), Suppressions(maxBytes = 5)).error)
        assertEquals(ManifestFiles.MAX_BYTES, 4 * 1024 * 1024)
        assertEquals("A.kt is 6 bytes, over the 5 bytes read", run(mapOf("A.kt" to "123456"), Suppressions(maxBytes = 5)).error)
    }

    @Test
    fun `batches are cut greedily in order, and a file larger than a batch has its own`() {
        fun file(name: String, size: Long) = RepoFile(name, size)
        val files = listOf(file("a", 4), file("b", 4), file("c", 4), file("d", 20), file("e", 1), file("f", 0))
        assertEquals(
            listOf(listOf("a", "b"), listOf("c"), listOf("d"), listOf("e", "f")),
            SourceFiles.batches(files, 8).map { batch -> batch.map { it.path } },
        )
        assertEquals(emptyList(), SourceFiles.batches(emptyList(), 8))
        assertEquals(listOf(listOf("a", "b", "c")), SourceFiles.batches(files.take(3), 12).map { batch -> batch.map { it.path } })
    }

    @Test
    fun `every file is read once across the batches, and the batch size changes no number`() {
        val files = (1..20).associate { "src/F$it.kt" to if (it % 3 == 0) bare else "// why\n@Suppress(\"x\")\n" }
        val whole = run(MemoryTree(files))
        val tree = MemoryTree(files)
        val small = run(tree, Suppressions(batchBytes = 30))
        assertEquals(20, tree.reads)
        assertEquals(whole, small)
        assertEquals(counts(sourceFiles = 20, kotlin = 20, unjustified = 6), measured(small))
        assertEquals(small, run(MemoryTree(files), Suppressions(batchBytes = 1)))
    }

    @Test
    fun `the files are asked for one batch at a time`() {
        val files = (1..6).associate { "src/F$it.kt" to "// why\n@Suppress(\"x\")\n" }
        val size = files.values.first().toByteArray().size.toLong()
        val tree = BatchRecordingTree(MemoryTree(files))
        run(tree, Suppressions(batchBytes = 2 * size))
        assertEquals(listOf(2, 2, 2), tree.batches)
        val whole = BatchRecordingTree(MemoryTree(files))
        run(whole)
        assertEquals(listOf(6), whole.batches)
    }

    /** Records the size of each [RepoTree.read] request. */
    private class BatchRecordingTree(private val inner: MemoryTree) : RepoTree by inner {
        val batches = mutableListOf<Int>()

        override fun read(files: List<RepoFile>): Map<String, String> = inner.read(files).also { batches += files.size }
    }

    @Test
    fun `two runs over the same tree are equal`() {
        val files = mapOf("A.kt" to bare, "b.ts" to "// eslint-disable-next-line x\n", "c.js" to "/* @ts-ignore */\n")
        assertEquals(run(files), run(files))
    }
}
