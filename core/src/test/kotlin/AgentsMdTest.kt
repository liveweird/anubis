package ch.nokillswit.anubis

import ch.nokillswit.anubis.checks.AgentsMd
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

/** What `agents-md` measures: the root `AGENTS.md` and the largest nested one, over repos held in memory. */
class AgentsMdTest {
    private val repo = RepoRef.of("https://github.com/liveweird/docs")

    private fun run(files: Map<String, String>, links: Map<String, String> = emptyMap()): CheckOutcome {
        val workspace = FakeWorkspace(mapOf(repo.name to MemoryTree(files, links = links)))
        return AgentsMd().run(CheckContext(repo, LazyRepoSource(workspace, repo)))
    }

    private fun measured(outcome: CheckOutcome): Map<String, Int> = outcome.measurements.associate { it.name to it.value.toInt() }

    private fun lines(outcome: CheckOutcome): List<String> = outcome.findings.map { it.toString() }

    @Test
    fun `the check is a script that declares what it measures and reads the repo`() {
        val check = AgentsMd()
        assertEquals(CheckKind.SCRIPT, check.kind)
        assertEquals("agents-md", AgentsMd.ID.value)
        assertEquals(AgentsMd.ID, check.id)
        val any: Any = check
        assertTrue(any is ReadsRepo)
        val outcome = run(mapOf("AGENTS.md" to "x"))
        assertEquals(check.measures, outcome.measurements.map { it.name }.toSet())
        assertEquals(listOf("bytes", "bytes"), outcome.measurements.map { it.unit })
    }

    @Test
    fun `the root file counts its own bytes, and nothing it names`() {
        val root = "# Agents\n@docs/a.md\n@b.md\n"
        val outcome = run(mapOf("AGENTS.md" to root, "docs/a.md" to "x".repeat(500), "b.md" to "y".repeat(40)))
        assertEquals(mapOf("agents_md_bytes" to root.length, "nested_agents_md_bytes" to 0), measured(outcome))
        assertEquals(emptyList(), outcome.findings)
        assertEquals(null, outcome.error)
    }

    @Test
    fun `a repo without an AGENTS-md measures zero, with a finding`() {
        val outcome = run(mapOf("CLAUDE.md" to "x".repeat(900), "README.md" to "x"))
        assertEquals(mapOf("agents_md_bytes" to 0, "nested_agents_md_bytes" to 0), measured(outcome))
        assertEquals(listOf("AGENTS.md: the repo has no AGENTS.md"), lines(outcome))
        assertEquals(Severity.LOW, outcome.findings.single().severity)
    }

    @Test
    fun `an AGENTS-md that is a symlink to a file in the repo counts its target`() {
        val outcome = run(mapOf("CLAUDE.md" to "x".repeat(70)), links = mapOf("AGENTS.md" to "CLAUDE.md"))
        assertEquals(70, measured(outcome).getValue("agents_md_bytes"))
        assertEquals(emptyList(), outcome.findings)
        val chained = run(mapOf("docs/real.md" to "x".repeat(9)), links = mapOf("AGENTS.md" to "docs/link.md", "docs/link.md" to "real.md"))
        assertEquals(9, measured(chained).getValue("agents_md_bytes"))
    }

    @Test
    fun `a symlink that leaves the repo, is too long a chain or points nowhere is zero, with a finding saying which`() {
        val out = run(mapOf("x" to "y"), links = mapOf("AGENTS.md" to "/etc/hosts"))
        assertEquals(0, measured(out).getValue("agents_md_bytes"))
        assertEquals(listOf("AGENTS.md: AGENTS.md is a symlink that leaves the repo, not measured"), lines(out))
        val up = run(mapOf("x" to "y"), links = mapOf("AGENTS.md" to "../elsewhere.md"))
        assertEquals(listOf("AGENTS.md: AGENTS.md is a symlink that leaves the repo, not measured"), lines(up))
        val chain = run(
            mapOf("end.md" to "z"),
            links = mapOf("AGENTS.md" to "a", "a" to "b", "b" to "c", "c" to "d", "d" to "end.md"),
        )
        assertEquals(0, measured(chain).getValue("agents_md_bytes"))
        assertEquals(listOf("AGENTS.md: AGENTS.md is a chain of more than 4 symlinks, not measured"), lines(chain))
        val nowhere = run(mapOf("x" to "y"), links = mapOf("AGENTS.md" to "nowhere.md"))
        assertEquals(0, measured(nowhere).getValue("agents_md_bytes"))
        assertEquals(listOf("AGENTS.md: the repo has no AGENTS.md"), lines(nowhere))
    }

    @Test
    fun `the nested AGENTS-md is the largest own one below the root`() {
        val outcome = run(
            mapOf(
                "AGENTS.md" to "x".repeat(100),
                "a/AGENTS.md" to "x".repeat(2),
                "web/AGENTS.md" to "x".repeat(5),
                "server/deep/AGENTS.md" to "x".repeat(9),
                "fixtures/repos/r/AGENTS.md" to "x".repeat(500),
                "src/test/resources/AGENTS.md" to "x".repeat(600),
                "web/node_modules/p/AGENTS.md" to "x".repeat(700),
                "docs/CLAUDE.md" to "x".repeat(800),
            ),
        )
        assertEquals(mapOf("agents_md_bytes" to 100, "nested_agents_md_bytes" to 9), measured(outcome))
    }

    @Test
    fun `a nested AGENTS-md that is a symlink counts as its target, and one that cannot be followed counts nothing`() {
        val outcome = run(
            mapOf("AGENTS.md" to "x", "shared.md" to "x".repeat(40), "api/AGENTS.md" to "x".repeat(7)),
            links = mapOf("web/AGENTS.md" to "../shared.md", "docs/AGENTS.md" to "gone.md", "out/AGENTS.md" to "/etc/hosts"),
        )
        assertEquals(40, measured(outcome).getValue("nested_agents_md_bytes"))
    }
}
