package ch.nokillswit.anubis

import ch.nokillswit.anubis.checks.AlwaysLoadedDocs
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

/** What `always-loaded-docs` measures: the root CLAUDE.md and what it imports, over repos held in memory. */
class AlwaysLoadedDocsTest {
    private val repo = RepoRef.of("https://github.com/liveweird/docs")

    private fun run(
        files: Map<String, String>,
        check: AlwaysLoadedDocs = AlwaysLoadedDocs(),
        links: Map<String, String> = emptyMap(),
    ): CheckOutcome {
        val workspace = FakeWorkspace(mapOf(repo.name to MemoryTree(files, links = links)))
        return check.run(CheckContext(repo, LazyRepoSource(workspace, repo)))
    }

    private fun measured(outcome: CheckOutcome): Map<String, Int> = outcome.measurements.associate { it.name to it.value.toInt() }

    private fun lines(outcome: CheckOutcome): List<String> = outcome.findings.map { it.toString() }

    @Test
    fun `the check is a script that declares what it measures and reads the repo`() {
        val check = AlwaysLoadedDocs()
        assertEquals(CheckKind.SCRIPT, check.kind)
        assertEquals("always-loaded-docs", AlwaysLoadedDocs.ID.value)
        assertEquals(AlwaysLoadedDocs.ID, check.id)
        val any: Any = check
        assertTrue(any is ReadsRepo)
        assertTrue(run(mapOf("CLAUDE.md" to "x")).measurements.map { it.name }.containsAll(check.measures))
        assertEquals(listOf("bytes", "count", "count", "bytes"), run(mapOf("CLAUDE.md" to "x")).measurements.map { it.unit })
    }

    @Test
    fun `the root file and the files it imports, recursively and relative to the importer, are summed once each`() {
        val root = "# Root\n@docs/a.md\n@docs/a.md\n@b.md more words\n"
        val a = "# A\n@../b.md\n@sub/c.md\n"
        val c = "@../a.md\n"
        val outcome = run(
            mapOf("CLAUDE.md" to root, "docs/a.md" to a, "docs/sub/c.md" to c, "b.md" to "bb", "docs/unread.md" to "never loaded"),
        )
        assertEquals(
            mapOf(
                "always_loaded_bytes" to root.length + a.length + c.length + 2,
                "always_loaded_files" to 4,
                "missing_imports" to 0,
                "nested_claude_md_bytes" to 0,
            ),
            measured(outcome),
        )
        assertEquals(emptyList(), outcome.findings)
        assertEquals(null, outcome.error)
    }

    @Test
    fun `an import of a file the repo does not have is missing, wherever it is written`() {
        val outcome = run(
            mapOf(
                "CLAUDE.md" to "@docs/a.md\n@gone.md\n@docs/../../up.md\n",
                "docs/a.md" to "x\n@docs/gone.md\n",
            ),
        )
        assertEquals(3, measured(outcome).getValue("missing_imports"))
        assertEquals(
            listOf(
                "CLAUDE.md:2: import @gone.md names no file of the repo",
                "CLAUDE.md:3: import @docs/../../up.md names no file of the repo",
                "docs/a.md:2: import @docs/gone.md names no file of the repo",
            ),
            lines(outcome),
        )
        assertEquals(setOf(Severity.MEDIUM), outcome.findings.map { it.severity }.toSet())
    }

    @Test
    fun `an import into the home directory or an absolute path is outside the repo, a finding and no count`() {
        val outcome = run(mapOf("CLAUDE.md" to "@~/.claude/global.md\n@/etc/x.md\n"))
        assertEquals(0, measured(outcome).getValue("missing_imports"))
        assertEquals(1, measured(outcome).getValue("always_loaded_files"))
        assertEquals(
            listOf(
                "CLAUDE.md:1: import @~/.claude/global.md is outside the repo and not measured",
                "CLAUDE.md:2: import @/etc/x.md is outside the repo and not measured",
            ),
            lines(outcome),
        )
        assertEquals(setOf(Severity.LOW), outcome.findings.map { it.severity }.toSet())
    }

    @Test
    fun `imports in a fenced block, a code annotation and prose are no imports`() {
        val outcome = run(mapOf("CLAUDE.md" to "```\n@fenced.md\n```\n@Suppress(\"x\")\nsee @inline.md\n"))
        assertEquals(1, measured(outcome).getValue("always_loaded_files"))
        assertEquals(0, measured(outcome).getValue("missing_imports"))
    }

    @Test
    fun `an import cycle loads each file once`() {
        val outcome = run(mapOf("CLAUDE.md" to "@a.md\n", "a.md" to "@b.md\n", "b.md" to "@a.md\n@CLAUDE.md\n"))
        assertEquals(3, measured(outcome).getValue("always_loaded_files"))
        assertEquals(6 + 6 + 17, measured(outcome).getValue("always_loaded_bytes"))
    }

    @Test
    fun `imports are followed five levels deep, and no deeper`() {
        val chain = (0..7).associate { n -> (if (n == 0) "CLAUDE.md" else "f$n.md") to "@f${n + 1}.md\n" } + ("f8.md" to "end")
        val outcome = run(chain)
        assertEquals(6, measured(outcome).getValue("always_loaded_files"))
        assertEquals(0, measured(outcome).getValue("missing_imports"))
        val missingAtFive = run(chain + ("f5.md" to "@gone.md\n"))
        assertEquals(1, measured(missingAtFive).getValue("missing_imports"))
        val missingAtSix = run(chain + ("f6.md" to "@gone.md\n"))
        assertEquals(0, measured(missingAtSix).getValue("missing_imports"))
    }

    @Test
    fun `a file imported at several depths is loaded at the shallowest, whatever the order of the imports`() {
        val chain = mapOf(
            "p1.md" to "@p2.md\n", "p2.md" to "@t.md\n", "t.md" to "@c1.md\n", "c1.md" to "@c2.md\n", "c2.md" to "@c3.md\n",
            "c3.md" to "@c4.md\n", "c4.md" to "@c5.md\n", "c5.md" to "@c6.md\n", "c6.md" to "end",
        )
        val deepFirst = run(chain + ("CLAUDE.md" to "@p1.md\n@t.md\n"))
        val shallowFirst = run(chain + ("CLAUDE.md" to "@t.md\n@p1.md\n"))
        assertEquals(8, measured(deepFirst).getValue("always_loaded_files"), "the root, p1, p2, t, and c1 to c4 (depth 5)")
        assertEquals(measured(shallowFirst), measured(deepFirst))
        assertEquals(deepFirst.findings, shallowFirst.findings)
        assertEquals(0, measured(deepFirst).getValue("missing_imports"))
    }

    @Test
    fun `findings are in the order of their file and line, whatever the order of the imports`() {
        val one = run(mapOf("CLAUDE.md" to "@z.md\n@a.md\n@gone1.md\n", "z.md" to "@gone2.md\n", "a.md" to "@gone3.md\n"))
        assertEquals(
            listOf(
                "CLAUDE.md:3: import @gone1.md names no file of the repo",
                "a.md:1: import @gone3.md names no file of the repo",
                "z.md:1: import @gone2.md names no file of the repo",
            ),
            lines(one),
        )
    }

    @Test
    fun `a name that is no document is no import`() {
        val outcome = run(mapOf("CLAUDE.md" to "@name.surname\n@param.x\n@README.md.\n", "README.md" to "xx"))
        assertEquals(0, measured(outcome).getValue("missing_imports"))
        assertEquals(2, measured(outcome).getValue("always_loaded_files"))
    }

    @Test
    fun `a CLAUDE-md that is a symlink to a file in the repo loads that file, once however it is reached`() {
        val agents = "# Agents\n@docs/a.md\n@AGENTS.md\n"
        val outcome = run(mapOf("AGENTS.md" to agents, "docs/a.md" to "aa"), links = mapOf("CLAUDE.md" to "AGENTS.md"))
        assertEquals(
            mapOf(
                "always_loaded_bytes" to agents.length + 2, "always_loaded_files" to 2, "missing_imports" to 0,
                "nested_claude_md_bytes" to 0,
            ),
            measured(outcome),
        )
        assertEquals(emptyList(), outcome.findings)
    }

    @Test
    fun `an import through a symlink loads the target, whose imports are relative to the target's directory`() {
        val files = mapOf(
            "CLAUDE.md" to "@docs/link.md\n@shared/real.md\n@docs/dir-link/sibling.md\n@docs/dir-link/x.md\n@dir-chain/real.md\n",
            "shared/real.md" to "@sibling.md\n",
            "shared/sibling.md" to "sss",
        )
        val links = mapOf("docs/link.md" to "../shared/real.md", "docs/dir-link" to "../shared", "dir-chain" to "docs/dir-link")
        val outcome = run(files, links = links)
        assertEquals(3, measured(outcome).getValue("always_loaded_files"), "the root, shared/real.md and shared/sibling.md, once each")
        assertEquals(1, measured(outcome).getValue("missing_imports"), "shared/x.md is not there")
        assertEquals(listOf("CLAUDE.md:4: import @docs/dir-link/x.md names no file of the repo"), lines(outcome))
    }

    @Test
    fun `an import through a symlinked directory that leaves the repo is missing, and the finding says why`() {
        val outcome = run(
            mapOf("CLAUDE.md" to "@out/y.md\n@a/y.md\n"),
            links = mapOf("out" to "../elsewhere", "a" to "b", "b" to "c", "c" to "d", "d" to "e", "e" to "f"),
        )
        assertEquals(2, measured(outcome).getValue("missing_imports"))
        assertEquals(
            listOf(
                "CLAUDE.md:1: import @out/y.md is a symlink that leaves the repo",
                "CLAUDE.md:2: import @a/y.md is a chain of more than 4 symlinks",
            ),
            lines(outcome),
        )
    }

    @Test
    fun `a symlink that leaves the repo, loops or is too long a chain is missing, and the finding says why`() {
        val outcome = run(
            mapOf("CLAUDE.md" to "@out.md\n@loop.md\n@dangling.md\n@abs.md\n"),
            links = mapOf("out.md" to "../x.md", "loop.md" to "loop.md", "dangling.md" to "nowhere.md", "abs.md" to "/etc/hosts"),
        )
        assertEquals(4, measured(outcome).getValue("missing_imports"))
        assertEquals(
            listOf(
                "CLAUDE.md:1: import @out.md is a symlink that leaves the repo",
                "CLAUDE.md:2: import @loop.md is a chain of more than 4 symlinks",
                "CLAUDE.md:3: import @dangling.md names no file of the repo",
                "CLAUDE.md:4: import @abs.md is a symlink that leaves the repo",
            ),
            lines(outcome),
        )
    }

    @Test
    fun `a CLAUDE-md symlink that leaves the repo or points nowhere measures zeros, with a finding saying which`() {
        val zeros = mapOf("always_loaded_bytes" to 0, "always_loaded_files" to 0, "missing_imports" to 0, "nested_claude_md_bytes" to 0)
        val out = run(emptyMap(), links = mapOf("CLAUDE.md" to "/etc/hosts"))
        assertEquals(zeros, measured(out))
        assertEquals(listOf("CLAUDE.md: CLAUDE.md is a symlink that leaves the repo, not measured"), lines(out))
        assertEquals(Severity.LOW, out.findings.single().severity)
        val nowhere = run(emptyMap(), links = mapOf("CLAUDE.md" to "nowhere.md"))
        assertEquals(zeros, measured(nowhere))
        assertEquals(listOf("CLAUDE.md: the repo has no CLAUDE.md"), lines(nowhere))
    }

    @Test
    fun `a nested CLAUDE-md that is a symlink counts as its target`() {
        val outcome = run(
            mapOf("CLAUDE.md" to "x", "AGENTS.md" to "x".repeat(40), "api/CLAUDE.md" to "x".repeat(7)),
            links = mapOf("web/CLAUDE.md" to "../AGENTS.md", "docs/CLAUDE.md" to "gone.md", "out/CLAUDE.md" to "/etc/hosts"),
        )
        assertEquals(40, measured(outcome).getValue("nested_claude_md_bytes"))
    }

    @Test
    fun `a repo without a CLAUDE-md measures zeros, with a finding`() {
        val outcome = run(mapOf("README.md" to "@x.md", "web/CLAUDE.md" to "xx"))
        assertEquals(
            mapOf("always_loaded_bytes" to 0, "always_loaded_files" to 0, "missing_imports" to 0, "nested_claude_md_bytes" to 2),
            measured(outcome),
        )
        assertEquals(listOf("CLAUDE.md: the repo has no CLAUDE.md"), lines(outcome))
        assertEquals(Severity.LOW, outcome.findings.single().severity)
    }

    @Test
    fun `the nested CLAUDE-md is the largest own one below the root`() {
        val outcome = run(
            mapOf(
                "CLAUDE.md" to "x".repeat(100),
                "a/CLAUDE.md" to "x".repeat(2),
                "web/CLAUDE.md" to "x".repeat(5),
                "server/deep/CLAUDE.md" to "x".repeat(9),
                "fixtures/repos/r/CLAUDE.md" to "x".repeat(500),
                "src/test/resources/CLAUDE.md" to "x".repeat(600),
                "web/node_modules/p/CLAUDE.md" to "x".repeat(700),
            ),
        )
        assertEquals(9, measured(outcome).getValue("nested_claude_md_bytes"))
        assertEquals(100, measured(outcome).getValue("always_loaded_bytes"))
    }

    @Test
    fun `fifty findings are listed, and one line says how many more there are`() {
        val outcome = run(mapOf("CLAUDE.md" to (1..53).joinToString("\n") { "@gone$it.md" }))
        assertEquals(53, measured(outcome).getValue("missing_imports"))
        assertEquals(51, outcome.findings.size)
        assertEquals("CLAUDE.md: and 3 more", lines(outcome).last())
    }

    @Test
    fun `a loaded file over the bound is an error and no partial count`() {
        val over = run(mapOf("CLAUDE.md" to "@a.md\n", "a.md" to "x".repeat(11)), AlwaysLoadedDocs(maxBytes = 10))
        assertEquals("a.md is 11 bytes, over the 10 bytes read", over.error)
        assertEquals(emptyList(), over.measurements)
        assertEquals(null, run(mapOf("CLAUDE.md" to "@a.md\n", "a.md" to "x".repeat(10)), AlwaysLoadedDocs(maxBytes = 10)).error)
    }
}
