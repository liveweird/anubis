package ch.nokillswit.anubis

import ch.nokillswit.anubis.checks.DependabotBumps
import ch.nokillswit.anubis.checks.GradleUpdateGap
import ch.nokillswit.anubis.checks.NpmUpdateGap
import ch.nokillswit.anubis.engine.Assessor
import ch.nokillswit.anubis.engine.Catalog
import ch.nokillswit.anubis.engine.CheckRuntime
import ch.nokillswit.anubis.engine.Planner
import ch.nokillswit.anubis.github.PullRequest
import ch.nokillswit.anubis.model.PackId
import ch.nokillswit.anubis.model.PackResult
import ch.nokillswit.anubis.model.PackStatus
import ch.nokillswit.anubis.model.RepoRef
import ch.nokillswit.anubis.model.RunId
import ch.nokillswit.anubis.model.ThresholdOutcome
import ch.nokillswit.anubis.model.Verdict
import ch.nokillswit.anubis.registry.MavenModule
import ch.nokillswit.anubis.registry.NpmPackument
import ch.nokillswit.anubis.workspace.DirectoryTree
import ch.nokillswit.anubis.workspace.Workspace
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals

/** `deps.v1` as the engine runs it: the three checks through the planner and the assessor, over the fixture repos. */
class DepsPackTest {
    private val now = Instant.parse("2026-12-07T12:00:00Z")
    private val clock = Clock.fixed(now, ZoneOffset.UTC)
    private val year = 31_557_600L

    private fun repo(name: String) = RepoRef.of("https://github.com/liveweird/$name")

    private fun at(seconds: Long): Instant = Instant.ofEpochSecond(seconds)

    private fun releases(vararg versions: Pair<String, Long>): Map<String, Instant> = versions.associate { (v, s) -> v to at(s) }

    /** The registries as of the fixture: Ktor and Kotlin a little behind, React a major behind, the rest current. */
    private val maven = FakeMavenRepository(
        mapOf(
            MavenModule("io.ktor", "ktor-server-core") to releases("3.5.0" to 0, "3.6.2" to year),
            MavenModule("io.ktor", "ktor-server-netty") to releases("3.5.0" to 0, "3.6.2" to year),
            MavenModule("io.ktor", "ktor-version-catalog") to releases("3.5.0" to 0, "3.6.2" to year),
            MavenModule("org.jetbrains.kotlin.jvm", "org.jetbrains.kotlin.jvm.gradle.plugin") to releases("2.5.0" to 0),
        ),
    )
    private val npm = FakeNpmRegistry(
        mapOf(
            "react" to NpmPackument("20.0.0", releases("19.2.0" to 0, "20.0.0" to 2 * year)),
            "react-dom" to NpmPackument("19.2.0", releases("19.2.0" to 0)),
            "@playwright/test" to NpmPackument("1.60.0", releases("1.60.0" to 0)),
            "typescript" to NpmPackument("6.0.0", releases("6.0.0" to 0)),
            "vite" to NpmPackument("8.0.0", releases("8.0.0" to 0)),
        ),
    )

    private fun assess(fixture: String, pulls: List<PullRequest> = emptyList()): PackResult {
        val catalog = Catalog.builtIn(FakeGitHub(pulls = pulls), maven, npm, clock)
        val workspace = Workspace { DirectoryTree(TestGit.fixture(fixture)) }
        val plan = Planner(catalog).plan(listOf(repo(fixture)), listOf(PackId("deps.v1")))
        val run = Assessor(CheckRuntime(Duration.ofSeconds(5)), "9.9.9", clock, workspace) { RunId("test-run") }.run(plan)
        return run.results.single()
    }

    @Test
    fun `the pack is incubating, so no rule can adopt it yet, and lists the three checks`() {
        val pack = Catalog.builtIn(FakeGitHub(), maven, npm, clock).pack(PackId("deps.v1"))!!
        assertEquals(PackStatus.INCUBATING, pack.status)
        assertEquals("dependencies", pack.dimension)
        assertEquals(listOf("gradle-update-gap", "npm-update-gap", "dependabot-bumps"), pack.checks.map { it.value })
        assertEquals(
            listOf("gradle-update-gap.libyears <= 3", "gradle-update-gap.majors_behind <= 2", "npm-update-gap.libyears <= 6"),
            pack.thresholds.take(3).map { "${it.measurement} <= ${it.bound.limit.toInt()}" },
        )
    }

    @Test
    fun `a repo with gradle and npm is measured by all three checks, and passes within the provisional thresholds`() {
        val result = assess("kotlin-service", listOf(PullRequest(7, "Bump vite", now.minus(Duration.ofDays(12)))))
        assertEquals(Verdict.PASS, result.verdict, result.toString())
        assertEquals(100, result.score)
        assertEquals(List(5) { ThresholdOutcome.HOLDS }, result.thresholds.map { it.outcome })
        assertEquals(emptyMap(), result.notApplicable)
        val byCheck = result.checks.associate { it.check.value to it.outcome.measurements.associate { m -> m.name to m.value } }
        assertEquals(
            mapOf("libyears" to 3.0, "majors_behind" to 0.0, "outdated" to 3.0, "dependencies" to 4.0, "unresolved" to 0.0),
            byCheck.getValue("gradle-update-gap"),
        )
        assertEquals(
            mapOf("libyears" to 2.0, "majors_behind" to 1.0, "outdated" to 1.0, "dependencies" to 5.0, "unresolved" to 0.0),
            byCheck.getValue("npm-update-gap"),
        )
        assertEquals(mapOf("open_bumps" to 1.0, "oldest_bump_days" to 12.0), byCheck.getValue("dependabot-bumps"))
    }

    @Test
    fun `a repo without npm has the npm thresholds not applicable, and one with neither has only the bump threshold`() {
        val gradleOnly = assess("kotlin-cli")
        val checks = gradleOnly.checks.map { it.check }
        assertEquals(listOf(GradleUpdateGap.ID, DependabotBumps.ID), checks)
        assertEquals(mapOf(NpmUpdateGap.ID to "needs npm"), gradleOnly.notApplicable)
        // The fixture's clikt is not in the fake Central: unresolved, which is no breach.
        assertEquals(1.0, gradleOnly.checks.first().measurement("unresolved")?.value)
        assertEquals(
            listOf(ThresholdOutcome.HOLDS, ThresholdOutcome.HOLDS, ThresholdOutcome.NOT_APPLICABLE, ThresholdOutcome.NOT_APPLICABLE) +
                ThresholdOutcome.HOLDS,
            gradleOnly.thresholds.map { it.outcome },
        )

        val docsOnly = assess("docs-only")
        assertEquals(listOf(DependabotBumps.ID), docsOnly.checks.map { it.check })
        assertEquals(setOf(GradleUpdateGap.ID, NpmUpdateGap.ID), docsOnly.notApplicable.keys)
        assertEquals(Verdict.PASS, docsOnly.verdict)
        assertEquals(
            List(4) { ThresholdOutcome.NOT_APPLICABLE } + ThresholdOutcome.HOLDS,
            docsOnly.thresholds.map { it.outcome },
        )
        assertEquals(
            listOf(".github/dependabot.yml: the repo has no Dependabot configuration (.github/dependabot.yml)"),
            docsOnly.checks.single().outcome.findings.map { it.toString() },
        )
    }

    @Test
    fun `two runs over the same repo and the same answers measure the same`() {
        val pulls = listOf(PullRequest(7, "Bump vite", now.minus(Duration.ofDays(3))))
        fun measurements() = assess("kotlin-service", pulls).checks.map { it.outcome }
        assertEquals(measurements(), measurements())
    }
}
