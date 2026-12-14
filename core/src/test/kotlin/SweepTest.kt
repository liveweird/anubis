package ch.nokillswit.anubis

import ch.nokillswit.anubis.engine.Assessor
import ch.nokillswit.anubis.engine.Catalog
import ch.nokillswit.anubis.engine.CheckRuntime
import ch.nokillswit.anubis.engine.Planner
import ch.nokillswit.anubis.github.Job
import ch.nokillswit.anubis.github.WorkflowRun
import ch.nokillswit.anubis.model.PackStatus
import ch.nokillswit.anubis.model.RepoRef
import ch.nokillswit.anubis.model.Run
import ch.nokillswit.anubis.model.RunId
import ch.nokillswit.anubis.workspace.DirectoryTree
import ch.nokillswit.anubis.workspace.Workspace
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The advisory sweep as the engine runs it (M2-9a, DESIGN.md §5.5): every shipped pack that is not deprecated over the fixture
 * repos in one run, through the shipped catalogue on the fakes.
 */
class SweepTest {
    private val clock = Clock.fixed(Instant.parse("2026-12-07T12:00:00Z"), ZoneOffset.UTC)
    private val start = Instant.parse("2026-12-01T00:00:00Z")
    private val fixtures = listOf("kotlin-service", "kotlin-cli", "docs-only", "docs-drift")

    private fun github() = FakeGitHub(
        budgets = """{"budgets":{"ci":{"build":{"target":300,"alarm":600}}}}""",
        runs = mapOf("ci.yml" to listOf(2L, 1L).map { WorkflowRun(it, start.plusSeconds(it * 3600)) }),
        jobs = listOf(1L, 2L).associateWith { listOf(Job("build", "success", start, start.plusSeconds(200 + it * 10))) },
    )

    private val opens = mutableMapOf<String, Int>()

    private fun sweep(): Run {
        val catalog = Catalog.builtIn(testClients(github()), clock)
        val packIds = catalog.packs.filter { it.status != PackStatus.DEPRECATED }.map { it.id }
        val plan = Planner(catalog).plan(fixtures.map { RepoRef.of("https://github.com/liveweird/$it") }, packIds)
        val workspace = Workspace { repo ->
            opens.merge(repo.name, 1, Int::plus)
            DirectoryTree(TestGit.fixture(repo.name))
        }
        return Assessor(CheckRuntime(Duration.ofSeconds(5)), "9.9.9", clock, workspace) { RunId("sweep-run") }.run(plan)
    }

    @Test
    fun `the shipped packs sweep the fixture repos in one run, repos in order and packs by id`() {
        val run = sweep()
        val packs = listOf(
            "buildtime.v0", "buildtime.v1", "buildtime.v2", "complexity.v1", "conventions.v1", "deps.v1", "deps.v2", "docs.v1", "docs.v2",
            "docs.v3", "tests.v1", "tests.v2",
        )
        assertEquals(fixtures.flatMap { repo -> packs.map { "$repo $it" } }, run.results.map { "${it.repo} ${it.pack}" })
        assertEquals("sweep-run", run.id.value)
    }

    @Test
    fun `a repo is opened once for all its packs, and a sweep of a snapshot is the same twice`() {
        val first = sweep()
        assertEquals(fixtures.associateWith { 1 }, opens)
        val second = sweep()
        assertEquals(first.results.map { it.verdict }, second.results.map { it.verdict })
        assertEquals(first.results.map { r -> r.checks.map { it.outcome } }, second.results.map { r -> r.checks.map { it.outcome } })
        assertEquals(first.results.map { it.thresholds }, second.results.map { it.thresholds })
        assertEquals(fixtures.associateWith { 2 }, opens)
    }
}
