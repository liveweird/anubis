package ch.nokillswit.anubis

import ch.nokillswit.anubis.checks.Budgets
import ch.nokillswit.anubis.github.GitHub
import ch.nokillswit.anubis.github.Job
import ch.nokillswit.anubis.github.PullRequest
import ch.nokillswit.anubis.github.WorkflowRun
import ch.nokillswit.anubis.registry.MavenModule
import ch.nokillswit.anubis.registry.MavenRepository
import ch.nokillswit.anubis.registry.NpmPackument
import ch.nokillswit.anubis.registry.NpmRegistry
import java.nio.file.Files
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset

/**
 * The canned answers of the golden measurements (`fixtures/README.md`, [Goldens]): the clock, what GitHub says of each fixture repo
 * (its budgets file, its CI runs, its open Dependabot pull requests) and what Maven Central and the npm registry say of the
 * versions the fixture repos pin. They are the one place these answers live, so a golden changes only when a check, a fixture repo
 * or an answer here does. A repo with no entry has no runs and no pull requests.
 */
internal object GoldenAnswers {
    val now: Instant = Instant.parse("2026-12-07T12:00:00Z")
    val clock: Clock = Clock.fixed(now, ZoneOffset.UTC)

    private val start = Instant.parse("2026-12-01T00:00:00Z")
    private const val YEAR = 31_557_600L
    private const val HOUR = 3600L

    /** The seconds each successful `ci.yml` run's `build` job took, oldest first. */
    private val builds = mapOf(
        "kotlin-service" to listOf(200L, 250L, 300L),
        "slow-ci" to listOf(700L, 650L, 720L),
        "neglected" to listOf(100L, 110L, 120L),
    )

    /** The days each open Dependabot pull request has waited, oldest first. */
    private val bumps = mapOf(
        "kotlin-service" to listOf(12L),
        "neglected" to listOf(45L, 3L),
    )

    /** GitHub as it answers for the fixture repo [repo]: its own budgets file, when it has one, and the runs and pull requests above. */
    fun github(repo: String): GitHub {
        val budgets = TestGit.fixture(repo).resolve(Budgets.PATH).let { if (Files.exists(it)) Files.readString(it) else null }
        val seconds = builds[repo].orEmpty()
        val ids = seconds.indices.map { it + 1L }
        val runs = ids.reversed().map { WorkflowRun(it, start.plusSeconds(it * HOUR)) }
        return FakeGitHub(
            budgets = budgets,
            runs = if (runs.isEmpty()) emptyMap() else mapOf("ci.yml" to runs),
            jobs = ids.associateWith { listOf(Job("build", "success", start, start.plusSeconds(seconds[it.toInt() - 1]))) },
            pulls = bumps[repo].orEmpty().mapIndexed { index, days ->
                PullRequest(index + 1, "Bump a dependency", now.minus(Duration.ofDays(days)))
            },
        )
    }

    private fun releases(vararg versions: Pair<String, Long>): Map<String, Instant> =
        versions.associate { (version, seconds) -> version to Instant.ofEpochSecond(seconds) }

    /** Maven Central: Ktor and Kotlin as the fixture repos pin them, a little behind; the CLI library is absent on purpose (unresolved). */
    fun maven(): MavenRepository = FakeMavenRepository(
        mapOf(
            MavenModule("io.ktor", "ktor-server-core") to releases("2.3.0" to -2 * YEAR, "3.5.0" to 0, "3.6.2" to YEAR),
            MavenModule("io.ktor", "ktor-server-netty") to releases("2.3.0" to -2 * YEAR, "3.5.0" to 0, "3.6.2" to YEAR),
            MavenModule("io.ktor", "ktor-version-catalog") to releases("3.5.0" to 0, "3.6.2" to YEAR),
            MavenModule("org.jetbrains.kotlin.jvm", "org.jetbrains.kotlin.jvm.gradle.plugin") to
                releases("1.9.0" to -2 * YEAR, "2.5.0" to 0),
        ),
    )

    /** The npm registry: React a major behind and TypeScript old for the neglected repo, the rest current. */
    fun npm(): NpmRegistry = FakeNpmRegistry(
        mapOf(
            "react" to NpmPackument("20.0.0", releases("17.0.2" to -4 * YEAR, "19.2.0" to 0, "20.0.0" to 2 * YEAR)),
            "react-dom" to NpmPackument("19.2.0", releases("19.2.0" to 0)),
            "@playwright/test" to NpmPackument("1.60.0", releases("1.60.0" to 0)),
            "typescript" to NpmPackument("6.0.0", releases("4.9.5" to -3 * YEAR, "6.0.0" to 0)),
            "vite" to NpmPackument("8.0.0", releases("8.0.0" to 0)),
        ),
    )
}
