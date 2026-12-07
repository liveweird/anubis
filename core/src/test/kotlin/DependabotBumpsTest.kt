package ch.nokillswit.anubis

import ch.nokillswit.anubis.checks.DependabotBumps
import ch.nokillswit.anubis.engine.LazyRepoSource
import ch.nokillswit.anubis.github.PullRequest
import ch.nokillswit.anubis.model.CheckContext
import ch.nokillswit.anubis.model.CheckOutcome
import ch.nokillswit.anubis.model.Provenance
import ch.nokillswit.anubis.model.RepoRef
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DependabotBumpsTest {
    private val repo = RepoRef.of("https://github.com/liveweird/flow")
    private val now = Instant.parse("2026-12-07T12:00:00Z")
    private val clock = Clock.fixed(now, ZoneOffset.UTC)

    private fun context(configured: Boolean = true, at: RepoRef = repo, config: String = ".github/dependabot.yml"): CheckContext {
        val files = if (configured) mapOf(config to "version: 2") else mapOf("README.md" to "")
        return CheckContext(at, LazyRepoSource(FakeWorkspace(mapOf(at.name to MemoryTree(files))), at))
    }

    private fun bump(number: Int, age: Duration) = PullRequest(number, "Bump $number", now.minus(age))

    private fun measured(outcome: CheckOutcome): Map<String, Double> = outcome.measurements.associate { it.name to it.value }

    @Test
    fun `no open bump measures zero and says nothing`() {
        val github = FakeGitHub()
        val check = DependabotBumps(github, clock)
        val outcome = check.run(context())
        assertEquals(mapOf("open_bumps" to 0.0, "oldest_bump_days" to 0.0), measured(outcome))
        assertEquals(emptyList(), outcome.findings)
        assertEquals(Provenance("github-issues-api", "2022-11-28"), outcome.provenance)
        assertEquals(listOf("pulls liveweird/flow dependabot[bot] limit 100"), github.asked)
        assertTrue(outcome.measurements.map { it.name }.containsAll(check.measures), "every declared measurement is reported")
        assertEquals(listOf("count", "days"), outcome.measurements.map { it.unit })
    }

    @Test
    fun `the oldest bump sets the age, in whole days since it was opened, whatever the order it is listed in`() {
        val pulls = listOf(bump(3, Duration.ofHours(2)), bump(1, Duration.ofHours(10 * 24 + 23)), bump(2, Duration.ofDays(4)))
        val outcome = DependabotBumps(FakeGitHub(pulls = pulls), clock).run(context())
        assertEquals(mapOf("open_bumps" to 3.0, "oldest_bump_days" to 10.0), measured(outcome))
        assertEquals(emptyList(), outcome.findings)
    }

    @Test
    fun `a bump dated after now is no age at all`() {
        val outcome = DependabotBumps(FakeGitHub(pulls = listOf(bump(1, Duration.ofDays(-2)))), clock).run(context())
        assertEquals(mapOf("open_bumps" to 1.0, "oldest_bump_days" to 0.0), measured(outcome))
    }

    @Test
    fun `a queue of a hundred is counted by its oldest hundred, and says so`() {
        val queue = (1..150).map { bump(it, Duration.ofDays(200L - it)) }
        val outcome = DependabotBumps(FakeGitHub(pulls = queue.take(100)), clock).run(context())
        assertEquals(mapOf("open_bumps" to 100.0, "oldest_bump_days" to 199.0), measured(outcome))
        assertEquals(
            listOf(".github/dependabot.yml: at least 100 Dependabot pull requests are open; only the oldest 100 are counted"),
            outcome.findings.map { it.toString() },
        )
        val short = DependabotBumps(FakeGitHub(pulls = queue.take(99)), clock).run(context())
        assertEquals(99.0, measured(short).getValue("open_bumps"))
        assertEquals(emptyList(), short.findings)
    }

    @Test
    fun `a finding points at the configuration file the repo has, yml or yaml`() {
        val queue = (1..100).map { bump(it, Duration.ofDays(200L - it)) }
        val outcome = DependabotBumps(FakeGitHub(pulls = queue), clock).run(context(config = ".github/dependabot.yaml"))
        assertEquals(
            listOf(".github/dependabot.yaml: at least 100 Dependabot pull requests are open; only the oldest 100 are counted"),
            outcome.findings.map { it.toString() },
        )
    }

    @Test
    fun `a repo without a dependabot configuration has no bumps, with a finding that says why, and GitHub is not asked`() {
        val github = FakeGitHub(pulls = listOf(bump(1, Duration.ofDays(90))))
        val outcome = DependabotBumps(github, clock).run(context(configured = false))
        assertEquals(mapOf("open_bumps" to 0.0, "oldest_bump_days" to 0.0), measured(outcome))
        assertEquals(
            listOf(".github/dependabot.yml: the repo has no Dependabot configuration (.github/dependabot.yml)"),
            outcome.findings.map { it.toString() },
        )
        assertEquals(emptyList(), github.asked)
    }

    @Test
    fun `a repo that is not on github cannot be measured`() {
        val local = RepoRef.of("/Users/me/Sources/flow")
        val github = FakeGitHub()
        val outcome = DependabotBumps(github, clock).run(context(at = local))
        assertEquals(CheckOutcome.failed("/Users/me/Sources/flow is not a github.com repository"), outcome)
        assertEquals(emptyList(), github.asked)
    }
}
