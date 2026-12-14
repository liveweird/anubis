package ch.nokillswit.anubis

import ch.nokillswit.anubis.checks.DocFindings
import ch.nokillswit.anubis.checks.DocPaths
import ch.nokillswit.anubis.checks.DocReferences
import ch.nokillswit.anubis.checks.IgnoreBounds
import ch.nokillswit.anubis.engine.LazyRepoSource
import ch.nokillswit.anubis.model.CheckContext
import ch.nokillswit.anubis.model.CheckKind
import ch.nokillswit.anubis.model.CheckOutcome
import ch.nokillswit.anubis.model.Provenance
import ch.nokillswit.anubis.model.ReadsRepo
import ch.nokillswit.anubis.model.RepoRef
import ch.nokillswit.anubis.model.RepoTree
import ch.nokillswit.anubis.model.Severity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** What `doc-paths` measures: `doc-references`, and the paths git ignores and the number patterns it does not count (M2-6d). */
class DocPathsTest {
    private val repo = RepoRef.of("https://github.com/liveweird/docs")

    private fun run(tree: RepoTree, check: DocPaths = DocPaths()): CheckOutcome =
        check.run(CheckContext(repo, LazyRepoSource(FakeWorkspace(mapOf(repo.name to tree)), repo)))

    private fun run(files: Map<String, String>, check: DocPaths = DocPaths()) = run(MemoryTree(files), check)

    private fun measured(outcome: CheckOutcome): Map<String, Int> = outcome.measurements.associate { it.name to it.value.toInt() }

    private fun lines(outcome: CheckOutcome): List<String> = outcome.findings.map { it.toString() }

    private val base = mapOf("web/App.tsx" to "x\n", "other/a.txt" to "x\n")

    /** The tree of [base], a `README.md` with [doc], and the rest of [files]. */
    private fun withDoc(doc: String, files: Map<String, String> = emptyMap()) = base + files + ("README.md" to doc)

    private fun counts(outcome: CheckOutcome) = measured(outcome).filterKeys { it in setOf("refs", "ignored_refs", "pattern_refs") }
    private fun broken(outcome: CheckOutcome) = measured(outcome).getValue("broken_refs")

    @Test
    fun `the check is a script with eight measurements and its own provenance`() {
        val check = DocPaths()
        assertEquals(CheckKind.SCRIPT, check.kind)
        assertEquals("doc-paths", DocPaths.ID.value)
        assertEquals(DocPaths.ID, check.id)
        val names = listOf("refs", "docs", "broken_links", "broken_paths", "broken_lines", "broken_refs", "ignored_refs", "pattern_refs")
        val outcome = run(base)
        assertEquals(names, outcome.measurements.map { it.name })
        assertEquals(check.measures, names.toSet())
        assertEquals(Provenance("repo-files", "doc-paths-1"), outcome.provenance)
        val any: Any = check
        assertTrue(any is ReadsRepo)
    }

    @Test
    fun `with no gitignore and no pattern it measures what doc-references does`() {
        val files = mapOf(
            "src/Main.kt" to "a\nb\nc\n", "docs/guide.md" to "`../src/Main.kt`, [up](../../outside.md)",
            "README.md" to "[old](docs/gone.md) [ok](docs/guide.md) `src/Gone.kt` `src/Main.kt:3` `src/Main.kt:4` `src/Other-N.kt`",
        )
        val paths = run(files)
        val references = DocReferences().run(CheckContext(repo, LazyRepoSource(FakeWorkspace(mapOf(repo.name to MemoryTree(files))), repo)))
        assertEquals(references.measurements, paths.measurements.take(6))
        assertEquals(references.findings, paths.findings)
        assertEquals(listOf(0, 0), paths.measurements.takeLast(2).map { it.value.toInt() })
    }

    @Test
    fun `a path under an ignored directory is counted, not broken, with a finding that names the line`() {
        val outcome = run(withDoc("`web/coverage/x.json`", mapOf(".gitignore" to "# builds\ncoverage\n")))
        assertEquals(mapOf("refs" to 1, "ignored_refs" to 1, "pattern_refs" to 0), counts(outcome))
        assertEquals(0, broken(outcome))
        assertEquals(listOf("README.md:1: `web/coverage/x.json` is not checked: git ignores web/coverage (.gitignore:2)"), lines(outcome))
        assertEquals(Severity.LOW, outcome.findings.single().severity)
        assertEquals(0, broken(run(withDoc("`web/coverage/x.json:5`", mapOf(".gitignore" to "coverage\n")))), "a line on it is not checked")
    }

    @Test
    fun `a path through a directory the commit lacks is broken, whatever the ignore line says`() {
        for (ignore in listOf("dist\n", "web/**/dist/\n", "/web/oldmodule/dist/\n")) {
            val outcome = run(withDoc("`web/oldmodule/dist/app.js`", mapOf(".gitignore" to ignore)))
            assertEquals(1, broken(outcome), ignore)
            assertEquals(0, measured(outcome).getValue("ignored_refs"), ignore)
        }
        assertEquals(0, broken(run(withDoc("`web/sub/dist/app.js`", mapOf(".gitignore" to "dist\n", "web/sub/y.ts" to "x")))))
    }

    @Test
    fun `a link is never excused, nor a span with an elision`() {
        val ignore = mapOf(".gitignore" to "coverage\n")
        val link = run(withDoc("[report](web/coverage/index.html)", ignore))
        assertEquals(1, measured(link).getValue("broken_links"))
        assertEquals(0, measured(link).getValue("ignored_refs"))
        val elided = run(withDoc("`web/.../x.json`", ignore))
        assertEquals(1, measured(elided).getValue("broken_paths"))
        assertEquals(0, measured(elided).getValue("ignored_refs"))
    }

    @Test
    fun `an ignored directory that holds a tracked file excuses nothing`() {
        val outcome = run(withDoc("`web/coverage/x.json`", mapOf(".gitignore" to "coverage\n", "web/coverage/.gitkeep" to "")))
        assertEquals(1, broken(outcome))
        assertEquals(0, measured(outcome).getValue("ignored_refs"))
    }

    @Test
    fun `a later line takes a directory back and the last matching line wins`() {
        val doc = "`web/out/x.json` `web/src/out/x.json`"
        val taken = run(withDoc(doc, mapOf(".gitignore" to "out/\n!**/src/**/out/\n", "web/src/y.ts" to "x")))
        assertEquals(mapOf("refs" to 2, "ignored_refs" to 1, "pattern_refs" to 0), counts(taken))
        assertEquals("README.md:1: `web/src/out/x.json` names no file of the repo", lines(taken).first())
        val swapped = run(withDoc(doc, mapOf(".gitignore" to "!**/src/**/out/\nout/\n", "web/src/y.ts" to "x")))
        assertEquals(mapOf("refs" to 2, "ignored_refs" to 2, "pattern_refs" to 0), counts(swapped))
        assertEquals(0, broken(swapped))
    }

    @Test
    fun `a deeper gitignore decides over a shallower one`() {
        val files = mapOf(".gitignore" to "logs/\n", "web/.gitignore" to "!logs/\n")
        val outcome = run(withDoc("`web/logs/x.json` `other/logs/x.json`", files))
        assertEquals(1, broken(outcome))
        assertEquals(mapOf("refs" to 2, "ignored_refs" to 1, "pattern_refs" to 0), counts(outcome))
        assertEquals("README.md:1: `other/logs/x.json` is not checked: git ignores other/logs (.gitignore:1)", lines(outcome).last())
    }

    @Test
    fun `nothing below an ignored directory is taken back`() {
        val outcome = run(withDoc("`web/gen/keep/x.json`", mapOf(".gitignore" to "/web/gen/\n!/web/gen/keep/\n")))
        assertEquals(0, broken(outcome))
        assertEquals("README.md:1: `web/gen/keep/x.json` is not checked: git ignores web/gen (.gitignore:1)", lines(outcome).single())
    }

    @Test
    fun `a pattern for single files excuses nothing, a directory below one does`() {
        val logs = run(withDoc("`web/logs/app.log`", mapOf(".gitignore" to "*.log\n")))
        assertEquals(1, broken(logs))
        val star = mapOf(".gitignore" to "web/out/*\n")
        assertEquals(1, broken(run(withDoc("`web/out/x.json`", star))))
        assertEquals(0, broken(run(withDoc("`web/out/sub/x.json`", star + ("web/out/keep.txt" to "x")))))
    }

    @Test
    fun `a line outside the subset excuses nothing, and a negated one takes an earlier line back`() {
        for (line in listOf("[c]overage/", "cover\\age/", "cover**age/", "**", "//coverage/", "web//coverage/", "/")) {
            assertEquals(1, broken(run(withDoc("`web/coverage/x.json`", mapOf(".gitignore" to "$line\n")))), line)
        }
        assertEquals(1, broken(run(withDoc("`web/coverage/x.json`", mapOf(".gitignore" to "coverage\n![x]/\n")))))
        assertEquals(1, broken(run(withDoc("`web/coverage/x.json`", mapOf(".gitignore" to "coverage\n!\n")))))
    }

    @Test
    fun `a span is rooted at the doc's directory, and is excused when either rooting is ignored`() {
        val files = mapOf("web/.gitignore" to "/src/gen/\n", "web/src/api/schema.ts" to "x", "web/README.md" to "`src/gen/types.ts`")
        val outcome = run(files)
        assertEquals(0, broken(outcome))
        val note = "web/README.md:1: `src/gen/types.ts` is not checked: git ignores web/src/gen (web/.gitignore:1)"
        assertEquals(note, lines(outcome).single())
        val both = files + mapOf("src/main.kt" to "x")
        assertEquals(0, broken(run(both)), "the root has src too, and does not ignore it; the doc's directory does")
    }

    @Test
    fun `a gitignore that is a symlink is not read`() {
        val tree = MemoryTree(withDoc("`web/coverage/x.json`"), links = mapOf(".gitignore" to "web/real-ignore"))
        assertEquals(1, broken(run(tree)))
    }

    @Test
    fun `a gitignore over its bound is an error, one off the way is not read, and the total is bounded`() {
        val files = withDoc("`web/coverage/x.json`", mapOf(".gitignore" to "coverage\n"))
        val over = run(files, DocPaths(ignore = IgnoreBounds(maxBytes = 5)))
        assertEquals(".gitignore is 9 bytes, over the 5 bytes read", over.error)
        assertEquals(emptyList(), over.measurements)
        val off = files + ("docs/.gitignore" to "x".repeat(100))
        assertEquals(null, run(off, DocPaths(ignore = IgnoreBounds(maxBytes = 50))).error)
        val two = files + ("web/.gitignore" to "distdist\n")
        val tight = DocPaths(ignore = IgnoreBounds(maxTotalBytes = 10))
        assertEquals("the .gitignore files read are over 10 bytes in all", run(two, tight).error)
    }

    @Test
    fun `no gitignore is read when every reference resolves, and one is read once for many`() {
        val ignores = mapOf(".gitignore" to "coverage\n", "web/.gitignore" to "dist\n")
        val resolved = MemoryTree(withDoc("`web/App.tsx` [a](other/a.txt)", ignores))
        assertEquals(0, broken(run(resolved)))
        assertEquals(1, resolved.reads, "the one document")
        val doc = "`web/coverage/a.json` `web/coverage/b.json`\n`web/coverage/sub/c.json`"
        val many = MemoryTree(withDoc(doc, mapOf(".gitignore" to "coverage\n")))
        assertEquals(3, run(many).measurements.first { it.name == "ignored_refs" }.value.toInt())
        assertEquals(2, many.reads, "the document and the gitignore")
    }

    @Test
    fun `a name with N is verified against the files beside it, with no finding and no line check`() {
        val files = mapOf("data/format-1.json" to "x", "data/format-2.json" to "x")
        val outcome = run(withDoc("`data/format-N.json` and `data/format-N.json:999`", files))
        assertEquals(mapOf("refs" to 2, "ignored_refs" to 0, "pattern_refs" to 2), counts(outcome))
        assertEquals(0, measured(outcome).getValue("broken_lines"))
        assertEquals(emptyList(), outcome.findings)
    }

    @Test
    fun `a pattern nothing fits is broken, and so is one a file fits only in a deeper directory or a name that is no pattern`() {
        val files = listOf("data/other.json", "data/sub/format-1.json", "data/version1.json", "data/format-1.json").associateWith { "x" }
        for (span in listOf("data/sub/format-N.yaml", "data/versionN.json", "data/format-N.yaml", "data/other-N.json")) {
            val outcome = run(withDoc("`$span`", files))
            assertEquals(1, broken(outcome), span)
            assertEquals(0, measured(outcome).getValue("pattern_refs"), span)
        }
        val deeper = run(withDoc("`data/format-N.json`", files - "data/format-1.json"))
        assertEquals(1, broken(deeper), "a file that fits only in a deeper directory")
    }

    @Test
    fun `a pattern under an ignored empty directory is an ignored reference`() {
        val outcome = run(withDoc("`web/gen/format-N.json`", mapOf(".gitignore" to "gen/\n")))
        assertEquals(mapOf("refs" to 1, "ignored_refs" to 1, "pattern_refs" to 0), counts(outcome))
        assertEquals(0, broken(outcome))
    }

    @Test
    fun `fifty findings are listed, the breaks first, then the references not checked, then one line for the rest`() {
        val doc = (1..30).joinToString("\n") { "[l$it](gone$it.md)" } + "\n" + (1..30).joinToString("\n") { "`web/coverage/f$it.json`" }
        val outcome = run(withDoc(doc, mapOf(".gitignore" to "coverage\n")))
        assertEquals(DocFindings.CAP + 1, outcome.findings.size)
        assertEquals(Severity.MEDIUM, outcome.findings[29].severity)
        assertEquals(Severity.LOW, outcome.findings[30].severity)
        assertEquals("README.md: and 10 more", lines(outcome).last())
    }

    @Test
    fun `the refusals of the documents are those of doc-references`() {
        val three = mapOf("a.md" to "x", "b.md" to "x", "c.md" to "x")
        assertEquals("the repo has 3 Markdown files, over the 2 read", run(three, DocPaths(maxDocs = 2)).error)
        assertEquals("a.md is 20 bytes, over the 15 bytes read", run(mapOf("a.md" to "x".repeat(20)), DocPaths(maxBytes = 15)).error)
        val twice = mapOf("a.md" to "x".repeat(10), "b.md" to "x".repeat(20))
        assertEquals("the Markdown files read are over 25 bytes in all", run(twice, DocPaths(maxBytes = 30, maxTotalBytes = 25)).error)
    }

    @Test
    fun `the batches change nothing, and two runs over the same tree are equal`() {
        val doc = "`web/coverage/x.json` [a](gone.md) `data/format-N.json`"
        val files = withDoc(doc, mapOf(".gitignore" to "coverage\n", "data/format-1.json" to "x"))
        assertEquals(run(files), run(files, DocPaths(batchBytes = 1)))
        assertEquals(run(files), run(files))
    }
}
