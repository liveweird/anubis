package ch.nokillswit.anubis

import ch.nokillswit.anubis.checks.DocTargets
import ch.nokillswit.anubis.checks.IgnoreBounds
import ch.nokillswit.anubis.checks.NamedTargets
import ch.nokillswit.anubis.engine.LazyRepoSource
import ch.nokillswit.anubis.model.CheckContext
import ch.nokillswit.anubis.model.CheckKind
import ch.nokillswit.anubis.model.CheckOutcome
import ch.nokillswit.anubis.model.Provenance
import ch.nokillswit.anubis.model.ReadsRepo
import ch.nokillswit.anubis.model.RepoRef
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** What `doc-names` measures: `doc-targets`, with more bare names, number patterns and the directories git ignores (M2-6d). */
class NamedTargetsTest {
    private val repo = RepoRef.of("https://github.com/liveweird/docs")

    private fun context(files: Map<String, String>) =
        CheckContext(repo, LazyRepoSource(FakeWorkspace(mapOf(repo.name to MemoryTree(files))), repo))

    private fun run(files: Map<String, String>, check: NamedTargets = NamedTargets()): CheckOutcome = check.run(context(files))

    private fun measured(outcome: CheckOutcome): Map<String, Int> = outcome.measurements.associate { it.name to it.value.toInt() }

    private fun lines(outcome: CheckOutcome): List<String> = outcome.findings.map { it.toString() }

    private fun names(files: Map<String, String>, doc: String) = measured(run(files + ("README.md" to doc))).getValue("names")

    @Test
    fun `the check is a script with eight measurements and its own provenance`() {
        val check = NamedTargets()
        assertEquals(CheckKind.SCRIPT, check.kind)
        assertEquals("doc-names", NamedTargets.ID.value)
        assertEquals(NamedTargets.ID, check.id)
        val order = listOf(
            "anchors", "broken_anchors", "names", "unresolved_names", "pattern_names", "dirs", "missing_dirs", "ignored_dirs",
        )
        val outcome = run(mapOf("README.md" to "x"))
        assertEquals(order, outcome.measurements.map { it.name })
        assertEquals(order.toSet(), check.measures)
        assertEquals(Provenance("repo-files", "doc-names-1"), outcome.provenance)
        val any: Any = check
        assertTrue(any is ReadsRepo)
    }

    @Test
    fun `with no gitignore, no pattern and no script it measures what doc-targets does`() {
        val files = mapOf(
            "README.md" to "# A\n[x](#nope) [y](#a) `Gone.kt` `Main.kt` `src/gone/` `src/`\n", "Main.kt" to "x", "src/f.kt" to "x",
        )
        val old = DocTargets().run(context(files))
        val new = run(files)
        assertEquals(old.measurements, new.measurements.filter { it.name in old.measurements.map { m -> m.name } })
        assertEquals(old.findings, new.findings)
        assertEquals(0, measured(new).getValue("pattern_names"))
        assertEquals(0, measured(new).getValue("ignored_dirs"))
    }

    @Test
    fun `the names of scripts and configuration files are read when an own file has the extension`() {
        val outcome = run(mapOf("README.md" to "`gates.sh` `deploy.sh` `values.yml`", "scripts/gates.sh" to "x"))
        assertEquals(2, measured(outcome).getValue("names"), "values.yml is not read: no own file has the extension")
        assertEquals(1, measured(outcome).getValue("unresolved_names"))
        assertEquals(listOf("README.md:1: `deploy.sh` names no file of the repo"), lines(outcome))
        val all = mapOf("a.sql" to "x", "b.json" to "x", "c.yaml" to "x", "d.yml" to "x", "e.toml" to "x")
        assertEquals(5, names(all, "`a.sql` `b.json` `c.yaml` `d.yml` `e.toml`"))
    }

    @Test
    fun `an extension only a file outside the repo's own has is not read, and a name without a dot has none`() {
        assertEquals(0, names(mapOf("fixtures/x.sh" to "x"), "`gates.sh`"))
        assertEquals(0, names(mapOf("sql" to "x"), "`q.sql`"))
        assertEquals(1, names(mapOf("src/Main.kt" to "x"), "`Main.kt`"))
    }

    @Test
    fun `other extensions are not read, own files of them or not`() {
        val files = mapOf("notes.md" to "x", "gaps.txt" to "x", "schema.properties" to "x", "styles.css" to "x", "x.sh" to "x")
        assertEquals(0, names(files, "`notes.md` `gaps.txt` `schema.properties` `styles.css`"))
        assertEquals(0, names(emptyMap(), "`notes.md` `gaps.txt` `schema.properties` `styles.css`"))
    }

    @Test
    fun `a line number on a name is no part of it`() {
        val outcome = run(mapOf("README.md" to "`gates.sh:3`", "scripts/gates.sh" to "x"))
        assertEquals(1, measured(outcome).getValue("names"))
        assertEquals(0, measured(outcome).getValue("unresolved_names"))
    }

    @Test
    fun `a name with N holds when some file fits it, and is unresolved otherwise`() {
        val fits = run(mapOf("README.md" to "`format-N.json` `format-N.json:3`", "data/outline/format-1.json" to "x", "a.json" to "x"))
        assertEquals(2, measured(fits).getValue("names"))
        assertEquals(2, measured(fits).getValue("pattern_names"))
        assertEquals(0, measured(fits).getValue("unresolved_names"))
        assertEquals(emptyList(), fits.findings)
        val none = run(mapOf("README.md" to "`format-N.json`", "data/format-1.yaml" to "x", "a.json" to "x"))
        assertEquals(1, measured(none).getValue("unresolved_names"))
        assertEquals(0, measured(none).getValue("pattern_names"))
        assertEquals(listOf("README.md:1: `format-N.json` names no file of the repo"), lines(none))
    }

    private val ignores = mapOf(
        "web/App.tsx" to "x", "e2e/a.ts" to "x", ".gitignore" to "stack-logs/\n", "web/.gitignore" to "dist\n.eslintcache\n",
    )

    @Test
    fun `a directory git ignores is counted, not missing, and has no finding`() {
        val outcome = run(ignores + ("README.md" to "`web/dist` `web/.eslintcache` `e2e/stack-logs/`"))
        assertEquals(3, measured(outcome).getValue("dirs"))
        assertEquals(3, measured(outcome).getValue("ignored_dirs"))
        assertEquals(0, measured(outcome).getValue("missing_dirs"))
        assertEquals(emptyList(), outcome.findings)
    }

    @Test
    fun `a directory nothing ignores is missing, with the finding of doc-targets`() {
        val outcome = run(mapOf("web/App.tsx" to "x", "README.md" to "`web/dist`"))
        assertEquals(1, measured(outcome).getValue("missing_dirs"))
        assertEquals(0, measured(outcome).getValue("ignored_dirs"))
        assertEquals(listOf("README.md:1: `web/dist` names no directory of the repo"), lines(outcome))
    }

    @Test
    fun `a directory span with an elision, or one under an ignored directory that holds a file, is missing`() {
        val elided = run(ignores + ("README.md" to "`web/.../dist`"))
        assertEquals(1, measured(elided).getValue("missing_dirs"))
        assertEquals(0, measured(elided).getValue("ignored_dirs"))
        val held = run(ignores + ("web/dist/index.html" to "x") + ("README.md" to "`web/dist/assets`"))
        assertEquals(1, measured(held).getValue("missing_dirs"))
        assertEquals(0, measured(held).getValue("ignored_dirs"))
    }

    @Test
    fun `a directory under a directory the commit lacks is missing, even when its own name is ignored`() {
        val outcome = run(ignores + ("README.md" to "`web/oldmodule/dist`"))
        assertEquals(1, measured(outcome).getValue("missing_dirs"))
        assertEquals(0, measured(outcome).getValue("ignored_dirs"))
        assertEquals(listOf("README.md:1: `web/oldmodule/dist` names no directory of the repo"), lines(outcome))
    }

    @Test
    fun `a gitignore over its bound is an error, and the refusals of the documents and links are those of doc-targets`() {
        val files = ignores + ("README.md" to "`web/dist`")
        val over = run(files, NamedTargets(ignore = IgnoreBounds(maxBytes = 3)))
        assertEquals(".gitignore is 12 bytes, over the 3 bytes read", over.error)
        assertEquals(emptyList(), over.measurements)
        val three = mapOf("a.md" to "x", "b.md" to "x", "c.md" to "x")
        assertEquals("the repo has 3 Markdown files, over the 2 read", run(three, NamedTargets(maxDocs = 2)).error)
        assertEquals("a.md is 20 bytes, over the 15 bytes read", run(mapOf("a.md" to "x".repeat(20)), NamedTargets(maxBytes = 15)).error)
        val links = mapOf("a.md" to "# A\n[x](b.md#x) [y](b.md#x)\n", "b.md" to "# X\n")
        assertEquals(
            "the Markdown files hold more than 1 links to headings of documents read later",
            run(links, NamedTargets(maxLinks = 1)).error,
        )
    }

    @Test
    fun `the batches change nothing, and two runs over the same tree are equal`() {
        val files = ignores + mapOf("README.md" to "# A\n[x](docs/b.md#nope) `web/dist` `gates.sh` `format-N.json`", "docs/b.md" to "# B\n")
        assertEquals(run(files), run(files, NamedTargets(batchBytes = 1)))
        assertEquals(run(files), run(files))
    }
}
