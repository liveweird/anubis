package ch.nokillswit.anubis

import ch.nokillswit.anubis.checks.DocTargets
import ch.nokillswit.anubis.engine.LazyRepoSource
import ch.nokillswit.anubis.model.CheckContext
import ch.nokillswit.anubis.model.CheckKind
import ch.nokillswit.anubis.model.CheckOutcome
import ch.nokillswit.anubis.model.ReadsRepo
import ch.nokillswit.anubis.model.RepoRef
import ch.nokillswit.anubis.model.Severity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** What `doc-targets` measures: anchors, bare file names and directories the documents name, over repos held in memory. */
class DocTargetsTest {
    private val repo = RepoRef.of("https://github.com/liveweird/docs")

    private fun run(
        files: Map<String, String>,
        links: Map<String, String> = emptyMap(),
        check: DocTargets = DocTargets(),
    ): CheckOutcome {
        val workspace = FakeWorkspace(mapOf(repo.name to MemoryTree(files, links = links)))
        return check.run(CheckContext(repo, LazyRepoSource(workspace, repo)))
    }

    private fun measured(outcome: CheckOutcome): Map<String, Int> = outcome.measurements.associate { it.name to it.value.toInt() }

    private fun lines(outcome: CheckOutcome): List<String> = outcome.findings.map { it.toString() }

    /** The six measurements in their order: anchors, broken anchors, names, unresolved names, directories, missing ones. */
    private fun counts(vararg values: Int): Map<String, Int> =
        listOf("anchors", "broken_anchors", "names", "unresolved_names", "dirs", "missing_dirs").zip(values.toList()).toMap()

    private val none = counts(0, 0, 0, 0, 0, 0)

    @Test
    fun `the check is a script that declares what it measures and reads the repo`() {
        val check = DocTargets()
        assertEquals(CheckKind.SCRIPT, check.kind)
        assertEquals("doc-targets", DocTargets.ID.value)
        assertEquals(DocTargets.ID, check.id)
        val any: Any = check
        assertTrue(any is ReadsRepo)
        val outcome = run(mapOf("README.md" to "x"))
        assertEquals(check.measures, outcome.measurements.map { it.name }.toSet())
        assertEquals(listOf("count"), outcome.measurements.map { it.unit }.distinct())
    }

    @Test
    fun `a repo with no documents measures zeros`() {
        val outcome = run(mapOf("src/Main.kt" to "x"))
        assertEquals(none, measured(outcome))
        assertEquals(emptyList(), outcome.findings)
        assertEquals(null, outcome.error)
    }

    @Test
    fun `an anchor holds when the heading is there, and breaks when it is not, in its own document or another`() {
        val readme = "# Title\n## Usage\n## Usage\n## Usage\n[a](#usage) [b](#usage-1) [c](#usage-2) [d](#usage-3)\n" +
            "[e](docs/guide.md#install) [f](docs/guide.md#nope) [g](/docs/guide.md#%49nstall)\n[h]: docs/guide.md#gone\n"
        val guide = "# Guide\n## Install\n[back](../README.md#title) [self](guide.md#guide) [bad](#nothing)\n"
        val outcome = run(mapOf("README.md" to readme, "docs/guide.md" to guide))
        assertEquals(counts(11, 4, 0, 0, 0, 0), measured(outcome))
        assertEquals(
            listOf(
                "README.md:5: the link #usage-3 names no heading of this document",
                "README.md:6: the link docs/guide.md#nope names no heading of docs/guide.md",
                "README.md:7: the link docs/guide.md#gone names no heading of docs/guide.md",
                "docs/guide.md:3: the link #nothing names no heading of this document",
            ),
            lines(outcome),
        )
        assertEquals(setOf(Severity.MEDIUM), outcome.findings.map { it.severity }.toSet())
    }

    @Test
    fun `a fragment that names no heading is not read, nor is a link to what is no own document`() {
        val readme = "[a](#top) [b](#L12) [c](#) [d](missing.md#x) [e](https://x.io/a.md#x) [f](src/Main.kt#L3) [g](docs/#x)\n" +
            "[h](../outside.md#x) [i](fixtures/sample.md#nope) [j](node_modules/p/README.md#nope) [k](docs/guide.md)\n" +
            "`[l](#code)`\n```\n[m](#fenced)\n```\n<!-- [n](#hidden) -->\n"
        val files = mapOf(
            "README.md" to readme, "docs/guide.md" to "# Guide\n", "src/Main.kt" to "x", "fixtures/sample.md" to "# Sample\n",
            "node_modules/p/README.md" to "# P\n",
        )
        val outcome = run(files)
        assertEquals(none, measured(outcome))
        assertEquals(emptyList(), outcome.findings)
    }

    @Test
    fun `only the repo's own documents are read`() {
        val files = mapOf(
            "README.md" to "# Own\n",
            "fixtures/repos/r/README.md" to "[x](#nope) `Gone.kt` `gone/`",
            "src/test/resources/doc.md" to "[x](#nope)",
            "node_modules/p/README.md" to "[x](#nope)",
            "web/build/docs.md" to "[x](#nope)",
            "Main.kt" to "x",
        )
        assertEquals(none, measured(run(files)))
    }

    @Test
    fun `a link through a symlink to a document, or through a symlinked directory, is judged against the real document`() {
        val files = mapOf(
            "README.md" to "[a](docs/alias.md#install) [b](docs/alias.md#nope) [c](shared/guide.md#install) [d](dangling.md#x)\n",
            "docs/guide.md" to "# Guide\n## Install\n",
        )
        val outcome = run(files, links = mapOf("docs/alias.md" to "guide.md", "shared" to "docs", "dangling.md" to "nowhere.md"))
        assertEquals(counts(3, 1, 0, 0, 0, 0), measured(outcome))
        assertEquals(listOf("README.md:1: the link docs/alias.md#nope names no heading of docs/guide.md"), lines(outcome))
    }

    @Test
    fun `a bare file name holds when any file or symlink has it, and counts only for an extension the repo's own sources have`() {
        val files = mapOf(
            "README.md" to "`Main.kt` `app.tsx:12` `Gone.kt` `Gone.kt:3-5` `build.gradle.kts` `Link.kt` `Other.kt` `x.py` `index.js` " +
                "`b.mjs` `.hidden.kt` `src/Main.kt` `Main.kt()` `v1.2.3` ``\n",
            "src/main/kotlin/Main.kt" to "x", "web/src/app.tsx" to "x", "build.gradle.kts" to "x", "fixtures/repos/x/Other.kt" to "x",
            "fixtures/a/b.mjs" to "x", "scripts/x.py" to "x",
        )
        val outcome = run(files, links = mapOf("src/Link.kt" to "main/kotlin/Main.kt"))
        assertEquals(counts(0, 0, 7, 2, 0, 0), measured(outcome))
        assertEquals(
            listOf("README.md:1: `Gone.kt:3-5` names no file of the repo", "README.md:1: `Gone.kt` names no file of the repo"),
            lines(outcome),
        )
        assertEquals(setOf(Severity.LOW), outcome.findings.map { it.severity }.toSet())
    }

    @Test
    fun `a directory holds when the tree has it, and a missing one is a LOW finding`() {
        val files = mapOf(
            "README.md" to "`src/main/` `src/gone/` `docs/guide` `src/…/kotlin` `src/main/…` `nothing/here/` `src/main/kotlin/Main.kt` " +
                "`a/b` `web/src/x` `node_modules/x/` `build/out/` `api/kotlin/` `scripts/gates.sh` `./docs/`\n```\n`src/fenced/`\n```\n",
            "docs/guide.md" to "`sub/` `sub/gone/` `sub/f.md`\n",
            "docs/sub/f.md" to "x", "src/main/kotlin/Main.kt" to "x", "web/src/a.ts" to "x", "node_modules/p/i.js" to "x",
            "build/x.txt" to "x", "scripts/gates.sh" to "x",
        )
        val outcome = run(files, links = mapOf("api" to "src/main"))
        assertEquals(counts(0, 0, 0, 0, 9, 4), measured(outcome))
        assertEquals(
            listOf(
                "README.md:1: `docs/guide` names no directory of the repo",
                "README.md:1: `src/gone/` names no directory of the repo",
                "README.md:1: `web/src/x` names no directory of the repo",
                "docs/guide.md:1: `sub/gone/` names no directory of the repo",
            ),
            lines(outcome),
        )
        assertEquals(setOf(Severity.LOW), outcome.findings.map { it.severity }.toSet())
    }

    @Test
    fun `the broken anchors come first, then the rest, each in the order of file, line and message`() {
        val files = mapOf(
            "a.md" to "`Zed.kt` `Aaa.kt`\n`gone/dir/`\n[x](#no)\n",
            "b.md" to "[x](#nope)\n[y](#alsonope)\n",
            "Main.kt" to "x", "gone/f.md" to "x",
        )
        assertEquals(
            listOf(
                "a.md:3: the link #no names no heading of this document",
                "b.md:1: the link #nope names no heading of this document",
                "b.md:2: the link #alsonope names no heading of this document",
                "a.md:1: `Aaa.kt` names no file of the repo",
                "a.md:1: `Zed.kt` names no file of the repo",
                "a.md:2: `gone/dir/` names no directory of the repo",
            ),
            lines(run(files)),
        )
    }

    @Test
    fun `fifty findings are listed, and one line says how many more there are`() {
        val outcome = run(mapOf("README.md" to (1..53).joinToString("\n") { "[x](#gone$it)" }))
        assertEquals(53, measured(outcome).getValue("broken_anchors"))
        assertEquals(51, outcome.findings.size)
        assertEquals("README.md: and 3 more", lines(outcome).last())
        assertEquals(Severity.LOW, outcome.findings.last().severity)
    }

    @Test
    fun `a line too long to scan is a LOW finding per document, after the breaks`() {
        val long = "x".repeat(65_537)
        val outcome = run(mapOf("README.md" to "$long\n[a](#nope)\n$long [b](#nope)\n", "Main.kt" to "x"))
        assertEquals(counts(1, 1, 0, 0, 0, 0), measured(outcome))
        assertEquals(
            listOf(
                "README.md:2: the link #nope names no heading of this document",
                "README.md: 2 line(s) over 65536 characters not scanned",
            ),
            lines(outcome),
        )
    }

    @Test
    fun `more documents than the bound, a document over it or more bytes in all is an error and no partial count`() {
        val files = mapOf("a.md" to "[x](#nope)", "b.md" to "[x](#nope)")
        val docs = run(files, check = DocTargets(maxDocs = 1))
        assertEquals("the repo has 2 Markdown files, over the 1 read", docs.error)
        assertEquals(emptyList(), docs.measurements)
        assertEquals(null, run(files, check = DocTargets(maxDocs = 2)).error)
        val big = run(mapOf("a.md" to "x".repeat(11)), check = DocTargets(maxBytes = 10))
        assertEquals("a.md is 11 bytes, over the 10 bytes read", big.error)
        assertEquals(null, run(mapOf("a.md" to "x".repeat(10)), check = DocTargets(maxBytes = 10)).error)
        val total = run(mapOf("a.md" to "x".repeat(6), "b.md" to "y".repeat(6)), check = DocTargets(maxTotalBytes = 11))
        assertEquals("the Markdown files read are over 11 bytes in all", total.error)
        assertEquals(null, run(mapOf("a.md" to "x".repeat(6), "b.md" to "y".repeat(6)), check = DocTargets(maxTotalBytes = 12)).error)
    }

    @Test
    fun `links to the headings of documents read later are held up to a bound, the rest are judged at once`() {
        val files = mapOf(
            "a.md" to "# A\n[x](#a) [y](#nope) [z](a.md#a)\n[1](b.md#x) [2](b.md#x) [3](b.md#nope)\n",
            "b.md" to "# X\n[back](a.md#a) [self](#x)\n",
        )
        val same = mapOf("a.md" to "# A\n[x](#a) [y](#nope) [z](a.md#a)\n")
        assertEquals(null, run(same, check = DocTargets(maxLinks = 0)).error, "the document itself is read, so nothing waits")
        assertEquals(null, run(files, check = DocTargets(maxLinks = 3)).error)
        val over = run(files, check = DocTargets(maxLinks = 2))
        assertEquals("the Markdown files hold more than 2 links to headings of documents read later", over.error)
        assertEquals(emptyList(), over.measurements)
        assertEquals(counts(8, 2, 0, 0, 0, 0), measured(run(files)))
    }

    @Test
    fun `the batches the documents are read in change nothing, and two runs measure the same`() {
        val files = mapOf(
            "README.md" to "# A\n[x](docs/b.md#b) [y](docs/b.md#nope) `Gone.kt` `src/gone/`\n",
            "docs/b.md" to "# B\n[z](../README.md#a)\n", "Main.kt" to "x", "src/f.kt" to "x",
        )
        val whole = run(files)
        assertEquals(whole, run(files, check = DocTargets(batchBytes = 1)))
        assertEquals(whole, run(files))
        assertEquals(counts(3, 1, 1, 1, 1, 1), measured(whole))
    }

    @Test
    fun `thousands of links and spans are read in no time`() {
        val doc = (1..2_000).joinToString("\n") { "# H$it\n[a](#h$it) [b](#gone$it) `F$it.kt` `d$it/` `Main.kt`" }
        val start = System.nanoTime()
        val outcome = run(mapOf("README.md" to doc, "Main.kt" to "x"))
        val took = (System.nanoTime() - start) / 1e9
        assertEquals(counts(4_000, 2_000, 4_000, 2_000, 0, 0), measured(outcome))
        assertTrue(took < 30.0, "took $took s")
    }
}
