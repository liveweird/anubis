package ch.nokillswit.anubis

import ch.nokillswit.anubis.checks.DocFindings
import ch.nokillswit.anubis.checks.DocReferences
import ch.nokillswit.anubis.checks.Markdown
import ch.nokillswit.anubis.engine.LazyRepoSource
import ch.nokillswit.anubis.model.CheckContext
import ch.nokillswit.anubis.model.CheckKind
import ch.nokillswit.anubis.model.CheckOutcome
import ch.nokillswit.anubis.model.ReadsRepo
import ch.nokillswit.anubis.model.RepoRef
import ch.nokillswit.anubis.model.RepoTree
import ch.nokillswit.anubis.model.Severity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** What `doc-references` measures, over repos held in memory. */
class DocReferencesTest {
    private val repo = RepoRef.of("https://github.com/liveweird/docs")

    private fun run(tree: RepoTree, check: DocReferences = DocReferences()): CheckOutcome =
        check.run(CheckContext(repo, LazyRepoSource(FakeWorkspace(mapOf(repo.name to tree)), repo)))

    private fun run(files: Map<String, String>, check: DocReferences = DocReferences()) = run(MemoryTree(files), check)

    private fun measured(outcome: CheckOutcome): Map<String, Int> = outcome.measurements.associate { it.name to it.value.toInt() }

    private fun lines(outcome: CheckOutcome): List<String> = outcome.findings.map { it.toString() }

    private val sources = mapOf(
        "src/Main.kt" to "a\nb\nc\n", "src/util/Text.kt" to "one\ntwo", "src/Empty.kt" to "", "docs/assets/logo.png" to "x",
    )

    private val none = mapOf("broken_links" to 0, "broken_paths" to 0, "broken_lines" to 0, "broken_refs" to 0)

    @Test
    fun `the check is a script that declares what it measures and reads the repo`() {
        val check = DocReferences()
        assertEquals(CheckKind.SCRIPT, check.kind)
        assertEquals("doc-references", DocReferences.ID.value)
        assertEquals(DocReferences.ID, check.id)
        assertTrue(run(sources).measurements.map { it.name }.containsAll(check.measures))
        val any: Any = check
        assertTrue(any is ReadsRepo)
    }

    @Test
    fun `references that resolve are counted and break nothing`() {
        val outcome = run(
            sources + mapOf(
                "README.md" to "See [the guide](docs/guide.md#top), `src/Main.kt`, `src/…/Text.kt` and [web]\n\n[web]: src/Main.kt\n",
                "docs/guide.md" to
                    "Back to [the readme](../README.md?x=1) and ![logo](assets/logo.png) and `assets/logo.png` and `src/util/`.",
            ),
        )
        assertEquals(mapOf("refs" to 8, "docs" to 2) + none, measured(outcome))
        assertEquals(emptyList(), outcome.findings)
        assertEquals(null, outcome.error)
        assertEquals(listOf("count"), outcome.measurements.map { it.unit }.distinct())
    }

    @Test
    fun `a link, a span and a line past the end of its file each break once, and are found at their line`() {
        val outcome = run(
            sources + mapOf(
                "README.md" to "intro\n[old](docs/gone.md) and `src/Gone.kt`\n`src/Main.kt:3` holds, `src/Main.kt:4` does not\n",
                "docs/guide.md" to "`../src/Main.kt` is not rooted, and [up](../../outside.md) leaves the repo",
            ),
        )
        val broken = mapOf("broken_links" to 2, "broken_paths" to 1, "broken_lines" to 1, "broken_refs" to 4)
        assertEquals(mapOf("refs" to 5, "docs" to 2) + broken, measured(outcome))
        assertEquals(
            listOf(
                "README.md:2: `src/Gone.kt` names no file of the repo",
                "README.md:2: the link docs/gone.md names no file of the repo",
                "README.md:3: `src/Main.kt:4`: the file has 3 lines",
                "docs/guide.md:1: the link ../../outside.md names no file of the repo",
            ),
            lines(outcome),
        )
        assertEquals(setOf(Severity.MEDIUM), outcome.findings.map { it.severity }.toSet())
    }

    @Test
    fun `the line of a path is in the file up to its last line, with or without a final newline, and a range ends at its last`() {
        val doc = "`src/Main.kt:3` `src/Main.kt:4` `src/Main.kt:1-3` `src/Main.kt:2-4` `src/util/Text.kt:2` `src/util/Text.kt:3` " +
            "`src/Empty.kt:1` `src/Main.kt:0`"
        val outcome = run(sources + ("README.md" to doc))
        assertEquals(
            listOf(
                "README.md:1: `src/Empty.kt:1`: the file has 0 lines",
                "README.md:1: `src/Main.kt:2-4`: the file has 3 lines",
                "README.md:1: `src/Main.kt:4`: the file has 3 lines",
                "README.md:1: `src/util/Text.kt:3`: the file has 2 lines",
            ),
            lines(outcome),
        )
        assertEquals(8, measured(outcome).getValue("refs"))
        assertEquals(4, measured(outcome).getValue("broken_lines"))
    }

    @Test
    fun `a line number on a directory or an elision is not checked`() {
        val outcome = run(sources + ("README.md" to "`src/util/:99` `src/…/Text.kt:99` `src/Main.kt:3`"))
        assertEquals(0, measured(outcome).getValue("broken_refs"))
        assertEquals(3, measured(outcome).getValue("refs"))
    }

    @Test
    fun `only what resolves exactly counts`() {
        val doc = """
            `Main.kt` `src/gone/` `src/nothing` `web/build/app.js` `web/node_modules/x/y.js` `elsewhere/Foo.kt` `other/dir/`
            [site](https://example.com/x.md) [mail](mailto:a@b.c) [anchor](#top) [there](web/build/gone.html)
            [nm](web/node_modules/x/gone.md) `.../Main.kt`
        """.trimIndent()
        val outcome = run(sources + mapOf("web/keep.txt" to "", "README.md" to doc))
        assertEquals(mapOf("refs" to 0, "docs" to 1) + none, measured(outcome))
    }

    @Test
    fun `a span is also tried from the directory of its doc`() {
        val outcome = run(sources + ("docs/guide.md" to "`assets/logo.png` `assets/missing.png` `src/Main.kt`"))
        assertEquals(listOf("docs/guide.md:1: `assets/missing.png` names no file of the repo"), lines(outcome))
        assertEquals(3, measured(outcome).getValue("refs"))
    }

    @Test
    fun `another repo's file written with its repo is never read as this repo's, even under a directory this repo also has`() {
        val doc = "Hammurabi's `~/Sources/hammurabi/src/Gone.kt`, every repo's `<repo>/src/Gone.kt`, and this one's `src/Gone.kt`"
        val outcome = run(sources + ("README.md" to doc))
        assertEquals(listOf("README.md:1: `src/Gone.kt` names no file of the repo"), lines(outcome))
        assertEquals(1, measured(outcome).getValue("refs"))
    }

    @Test
    fun `fenced blocks hold no references`() {
        val outcome = run(sources + ("README.md" to "```\n[x](gone.md) `src/Gone.kt`\n```\n~~~\n`src/Gone2.kt`\n"))
        assertEquals(0, measured(outcome).getValue("refs"))
    }

    @Test
    fun `only the repo's own documents are read`() {
        val tree = MemoryTree(
            sources + mapOf(
                "README.md" to "`src/Main.kt`",
                "docs/a.md" to "[gone](gone.md)",
                "fixtures/repos/x/README.md" to "[gone](gone.md)",
                "samples/README.md" to "[gone](gone.md)",
                "web/node_modules/pkg/README.md" to "[gone](gone.md)",
                "src/test/resources/CLAUDE.md" to "[gone](gone.md)",
                "notes.txt" to "[gone](gone.md)",
            ),
        )
        val outcome = run(tree)
        assertEquals(2, measured(outcome).getValue("docs"))
        assertEquals(2, tree.reads, "the two own documents, and no source file for a line number")
        assertEquals(listOf("docs/a.md:1: the link gone.md names no file of the repo"), lines(outcome))
    }

    @Test
    fun `the file a line number points into is read once, however often it is named`() {
        val tree = MemoryTree(sources + ("README.md" to "`src/Main.kt:1` `src/Main.kt:2`\n`src/Main.kt:9`"))
        run(tree)
        assertEquals(2, tree.reads)
    }

    @Test
    fun `a break counts once in refs, and a repo with no documents measures zeros`() {
        val outcome = run(sources)
        assertEquals(mapOf("refs" to 0, "docs" to 0) + none, measured(outcome))
    }

    @Test
    fun `fifty findings are listed, and one line says how many more there are`() {
        val doc = (1..52).joinToString("\n") { "[l$it](gone$it.md)" }
        val outcome = run(mapOf("README.md" to doc))
        assertEquals(52, measured(outcome).getValue("broken_links"))
        assertEquals(DocFindings.CAP + 1, outcome.findings.size)
        assertEquals("README.md:1: the link gone1.md names no file of the repo", lines(outcome).first())
        assertEquals("README.md: and 2 more", lines(outcome).last())
        assertEquals(Severity.LOW, outcome.findings.last().severity)
        assertEquals(50, run(mapOf("README.md" to doc.lines().take(50).joinToString("\n"))).findings.size)
    }

    @Test
    fun `more documents than the bound, a document over the bound, or a referenced file over it, is an error and no partial count`() {
        val three = mapOf("a.md" to "x", "b.md" to "x", "c.md" to "x")
        val tooMany = run(three, DocReferences(maxDocs = 2))
        assertEquals("the repo has 3 Markdown files, over the 2 read", tooMany.error)
        assertEquals(emptyList(), tooMany.measurements)
        assertEquals(null, run(three, DocReferences(maxDocs = 3)).error)

        val big = run(mapOf("README.md" to "x".repeat(11)), DocReferences(maxBytes = 10))
        assertEquals("README.md is 11 bytes, over the 10 bytes read", big.error)

        val pointed = run(mapOf("README.md" to "`src/Main.kt:1`", "src/Main.kt" to "x".repeat(21)), DocReferences(maxBytes = 20))
        assertEquals("src/Main.kt is 21 bytes, over the 20 bytes read", pointed.error)
    }

    @Test
    fun `a line too long to scan is a LOW finding per document, after the breaks`() {
        val over = "[x](docs/never-read.md) " + "y".repeat(Markdown.MAX_LINE_CHARS)
        val outcome = run(mapOf("README.md" to "$over\n$over\n[old](gone.md)", "docs/a.md" to "$over\nfine", "docs/b.md" to "fine"))
        assertEquals(1, measured(outcome).getValue("broken_refs"))
        assertEquals(
            listOf(
                "README.md:3: the link gone.md names no file of the repo",
                "README.md: 2 line(s) over 65536 characters not scanned",
                "docs/a.md: 1 line(s) over 65536 characters not scanned",
            ),
            lines(outcome),
        )
        assertEquals(listOf(Severity.MEDIUM, Severity.LOW, Severity.LOW), outcome.findings.map { it.severity })
    }

    @Test
    fun `more bytes of Markdown than the total bound is an error and no partial count`() {
        val three = mapOf("a.md" to "x".repeat(10), "b.md" to "x".repeat(10), "c.md" to "x".repeat(10))
        assertEquals(null, run(three, DocReferences(maxTotalBytes = 30)).error)
        val over = run(three, DocReferences(maxTotalBytes = 29))
        assertEquals("the Markdown files read are over 29 bytes in all", over.error)
        assertEquals(emptyList(), over.measurements)
        val pointed = mapOf("README.md" to "`src/Main.kt:1`", "src/Main.kt" to "x".repeat(10))
        assertEquals(null, run(pointed, DocReferences(maxTotalBytes = 25)).error)
        assertEquals("the Markdown files read are over 24 bytes in all", run(pointed, DocReferences(maxTotalBytes = 24)).error)
        assertEquals(64L * 1024 * 1024, DocReferences.MAX_TOTAL_BYTES)
    }

    @Test
    fun `a symlink is a path that exists, a line number counts the lines of its target, and a dangling one holds too`() {
        val tree = MemoryTree(
            sources + mapOf(
                "AGENTS.md" to "a\nb\nc\n",
                "README.md" to "[agents](notes/CLAUDE.md) `notes/CLAUDE.md:3` `notes/CLAUDE.md:4` [gone](dangling.md) `src/Link.kt` " +
                    "[t](shared/x.md) `shared/gone.md`",
            ),
            links = mapOf(
                "notes/CLAUDE.md" to "../AGENTS.md", "dangling.md" to "nowhere.md", "src/Link.kt" to "Main.kt", "shared" to "../elsewhere",
            ),
        )
        val outcome = run(tree)
        assertEquals(listOf("README.md:1: `notes/CLAUDE.md:4`: the file has 3 lines"), lines(outcome))
        assertEquals(5, measured(outcome).getValue("refs"))
    }

    @Test
    fun `a path through a symlinked directory is the path behind it, and one that leaves the repo is not judged`() {
        val tree = MemoryTree(
            sources + ("README.md" to "[a](docs-link/assets/logo.png) `docs-link/assets/logo.png` [b](docs-link/gone.md) [c](out/x.md)"),
            links = mapOf("docs-link" to "docs", "out" to "../elsewhere"),
        )
        val outcome = run(tree)
        assertEquals(listOf("README.md:1: the link docs-link/gone.md names no file of the repo"), lines(outcome))
        assertEquals(3, measured(outcome).getValue("refs"))
    }

    /** The seconds [block] took: the bounds are generous, the quadratic and exponential scans they guard against took minutes. */
    private fun seconds(block: () -> Unit): Double {
        val start = System.nanoTime()
        block()
        return (System.nanoTime() - start) / 1e9
    }

    @Test
    fun `references with thousands of segments or elisions are read in no time, with symlinks or without`() {
        val deep = List(2046) { "a" }.joinToString("/")
        val elided = "a/" + "…/".repeat(30) + "c.kt"
        val doc = (1..300).joinToString("\n") { "`$deep` [x]($deep/b.md) `$elided` `a/.../.../.../.../c.kt` `a/.../x/.../c.kt`" }
        val files = mapOf("README.md" to doc, "a/b.kt" to "x", "a/x/y/z/c.kt" to "x") + ("a/" + "a/".repeat(39) + "b.kt" to "x")
        val tree = MemoryTree(files, links = mapOf("x/a" to "../a"))
        val took = seconds {
            listOf(MemoryTree(files), tree).forEach { assertEquals(0, measured(run(it)).getValue("broken_refs")) }
        }
        assertTrue(took < 30.0, "took $took s")
    }

    @Test
    fun `the worst references are read on a thread with a small stack, and are no error`() {
        val span = "a/".repeat(2043) + "b.kt:12"
        val doc = "`$span`\n[x](${"a/".repeat(1000)}b.md)\n[x](${"%41".repeat(680)})\n[a]: ${"a/".repeat(1000)}b.md\n"
        val files = mapOf("README.md" to doc, "CLAUDE.md" to "@${"a/".repeat(1000)}b.md\n")
        var outcome: CheckOutcome? = null
        val thread = Thread(null, { outcome = run(files) }, "small-stack", 64 * 1024L)
        thread.start()
        thread.join()
        assertEquals(null, outcome?.error)
        assertEquals(1, measured(checkNotNull(outcome))["broken_links"], "the escaped name; paths of 1,000 segments are none")
    }

    @Test
    fun `two runs over the same tree measure the same`() {
        val files = sources + ("README.md" to "[a](gone.md) `src/Gone.kt` `src/Main.kt:9`")
        assertEquals(run(files), run(files))
    }

    /** The error of [files] under the bounds, which must be the same however the documents are batched (one byte or the default). */
    private fun refusal(files: Map<String, String>, maxBytes: Int, maxTotalBytes: Long): String? {
        val single = run(files, DocReferences(maxBytes = maxBytes, maxTotalBytes = maxTotalBytes, batchBytes = 1)).error
        assertEquals(single, run(files, DocReferences(maxBytes = maxBytes, maxTotalBytes = maxTotalBytes)).error)
        return single
    }

    private fun total(bytes: Long) = "the Markdown files read are over $bytes bytes in all"

    @Test
    fun `of two bounds a document breaks, the total is reported before its size`() {
        val files = mapOf("a.md" to "x".repeat(10), "b.md" to "x".repeat(20))
        assertEquals(total(25), refusal(files, maxBytes = 15, maxTotalBytes = 25))
        assertEquals("b.md is 20 bytes, over the 15 bytes read", refusal(files, maxBytes = 15, maxTotalBytes = 30))
    }

    @Test
    fun `of two documents that break a bound, the first in path order is reported`() {
        val twenty = mapOf("a.md" to "x".repeat(20), "b.md" to "x".repeat(20))
        assertEquals("a.md is 20 bytes, over the 15 bytes read", refusal(twenty, maxBytes = 15, maxTotalBytes = 30))
        val late = mapOf("a.md" to "x".repeat(10), "b.md" to "x".repeat(10), "c.md" to "x".repeat(30))
        assertEquals(total(25), refusal(late, maxBytes = 20, maxTotalBytes = 25))
        assertEquals("c.md is 30 bytes, over the 20 bytes read", refusal(late, maxBytes = 20, maxTotalBytes = 100))
    }

    @Test
    fun `the files a document points into are counted before the next document is`() {
        val doc = "`src/Main.kt:1`"
        val files = mapOf("README.md" to doc, "src/Main.kt" to "x".repeat(10), "z.md" to "x".repeat(30))
        assertEquals(total(24), refusal(files, maxBytes = 20, maxTotalBytes = 24))
        assertEquals("z.md is 30 bytes, over the 20 bytes read", refusal(files, maxBytes = 20, maxTotalBytes = 100))
        val big = files + ("src/Main.kt" to "x".repeat(25))
        assertEquals("src/Main.kt is 25 bytes, over the 20 bytes read", refusal(big, maxBytes = 20, maxTotalBytes = 100))
    }

    @Test
    fun `the files a document points into are counted in the order its spans name them`() {
        val doc = "`src/One.kt:1` `web/Two.kt:1`"
        val files = mapOf("README.md" to doc, "src/One.kt" to "x".repeat(50), "web/Two.kt" to "x".repeat(5))
        assertEquals("src/One.kt is 50 bytes, over the 40 bytes read", refusal(files, maxBytes = 40, maxTotalBytes = 1000))
        val second = files + mapOf("src/One.kt" to "x".repeat(5), "web/Two.kt" to "x".repeat(50))
        assertEquals("web/Two.kt is 50 bytes, over the 40 bytes read", refusal(second, maxBytes = 40, maxTotalBytes = 1000))
        val both = files + mapOf("src/One.kt" to "x".repeat(10), "web/Two.kt" to "x".repeat(10))
        assertEquals(total(48), refusal(both, maxBytes = 40, maxTotalBytes = 48))
        assertEquals(null, refusal(both, maxBytes = 40, maxTotalBytes = 49))
        val reversed = files + mapOf("README.md" to "`web/Two.kt:1` `src/One.kt:1`", "web/Two.kt" to "x".repeat(50))
        assertEquals("web/Two.kt is 50 bytes, over the 40 bytes read", refusal(reversed, maxBytes = 40, maxTotalBytes = 1000))
    }

    @Test
    fun `a document that is not read is never fetched, and the rest come in batches`() {
        val ten = "x".repeat(10)
        val three = BatchRecordingTree(MemoryTree(mapOf("a.md" to ten, "b.md" to ten, "c.md" to ten)))
        assertEquals(null, run(three, DocReferences(batchBytes = 20)).error)
        assertEquals(listOf(2, 1), three.batches)
        val whole = BatchRecordingTree(MemoryTree(mapOf("a.md" to ten, "b.md" to ten, "c.md" to ten)))
        run(whole)
        assertEquals(listOf(3), whole.batches)
        val big = BatchRecordingTree(MemoryTree(mapOf("a.md" to ten, "b.md" to ten, "c.md" to ten + ten + ten)))
        assertEquals("c.md is 30 bytes, over the 20 bytes read", run(big, DocReferences(maxBytes = 20)).error)
        assertEquals(listOf(2, 0), big.batches)
        val bigger = BatchRecordingTree(MemoryTree(mapOf("a.md" to ten, "b.md" to ten, "c.md" to ten)))
        assertEquals(total(25), run(bigger, DocReferences(maxTotalBytes = 25)).error)
        assertEquals(listOf(2, 0), bigger.batches)
    }

    @Test
    fun `the files the paths with a line point into are read once for all documents, in batches`() {
        val doc = "`src/Main.kt:1` `src/util/Text.kt:1` `src/Main.kt:2` `src/Empty.kt:1` `src/gone.kt:1` `src/Main.kt`"
        val tree = BatchRecordingTree(MemoryTree(sources + mapOf("README.md" to doc, "docs/a.md" to doc)))
        assertEquals(4, measured(run(tree)).getValue("broken_refs"))
        assertEquals(listOf(2, 3), tree.batches)
        val narrow = BatchRecordingTree(MemoryTree(sources + mapOf("README.md" to doc, "docs/a.md" to doc)))
        run(narrow, DocReferences(batchBytes = 6))
        assertEquals(listOf(1, 1, 1, 1, 1), narrow.batches)
    }
}
