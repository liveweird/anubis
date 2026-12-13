package ch.nokillswit.anubis

import ch.nokillswit.anubis.checks.Budgets
import ch.nokillswit.anubis.ci.CiArtifact
import ch.nokillswit.anubis.ci.CiArtifacts
import ch.nokillswit.anubis.ci.CiRun
import ch.nokillswit.anubis.github.AttemptJob
import ch.nokillswit.anubis.github.AttemptJobs
import ch.nokillswit.anubis.github.CompletedRun
import ch.nokillswit.anubis.github.GitHub
import ch.nokillswit.anubis.github.Job
import ch.nokillswit.anubis.github.PullRequest
import ch.nokillswit.anubis.github.Release
import ch.nokillswit.anubis.github.WorkflowRun
import ch.nokillswit.anubis.registry.HubImage
import ch.nokillswit.anubis.registry.ImageRegistry
import ch.nokillswit.anubis.registry.MavenModule
import ch.nokillswit.anubis.registry.MavenRepository
import ch.nokillswit.anubis.registry.NpmPackument
import ch.nokillswit.anubis.registry.NpmRegistry
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.invariantSeparatorsPathString
import kotlin.io.path.relativeTo
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset

/**
 * The canned answers of the golden measurements (`fixtures/README.md`, [Goldens]): the clock, what GitHub says of each fixture repo
 * (its budgets file, its CI runs, the successful ones and the completed ones with their attempts, its open Dependabot pull
 * requests, and the releases of Gradle and of the actions its workflows use) and what Maven Central and the npm registry say of
 * the versions the fixture repos pin. They are the one place these answers live, so a golden changes only when a check, a fixture
 * repo or an answer here does. A repo with no entry has no runs and no pull requests.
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

    private fun release(tag: String, seconds: Long, prerelease: Boolean = false) = Release(tag, prerelease, Instant.ofEpochSecond(seconds))

    /**
     * The releases of the repositories the fixture repos use, in the API's order (newest by date first), the same for every repo. A
     * backport of an old line is published after the newest major (Gradle 8.14.4, the checkout action's 2.8.0): the newest release
     * is the highest version, never the latest date. A release candidate is flagged, and never the newest.
     */
    private val releases = mapOf(
        "gradle/gradle" to listOf(
            release("v9.11.0-rc-1", YEAR / 2, prerelease = true),
            release("v8.14.4", YEAR / 3),
            release("v9.10.1", YEAR / 4),
            release("v9.9.3", 0),
            release("v8.14.0", -YEAR),
            release("v7.6.0", -3 * YEAR),
        ),
        "actions/checkout" to listOf(
            release("v8.0.0-rc.1", YEAR * 3 / 4, prerelease = true),
            release("v2.8.0", YEAR / 2 + 86_400),
            release("v7.0.1", YEAR / 2),
            release("v6.0.1", 0),
        ),
        "actions/setup-java" to listOf(release("v6.3.0", YEAR / 4), release("v5.0.0", -YEAR), release("v2.5.0", -4 * YEAR)),
        "actions/upload-artifact" to listOf(release("v7.0.2", YEAR / 8), release("v6.0.0", -YEAR / 2), release("v4.6.2", -YEAR)),
        "actions/cache" to listOf(release("v4.2.0", YEAR / 4), release("v3.4.0", -2 * YEAR)),
    )

    /**
     * The default branch's completed `ci.yml` runs of a fixture repo: [count] of them, one every [hours], the newest that long before
     * [now], numbered from the oldest (run `n` has the id 1000 + n and builds commit `n`). The runs in [rerun] passed on their second
     * attempt, after the `build` job failed at "Run tests"; those in [failed] failed; those in [retried] are a manual run of the
     * commit of the run before them.
     */
    private class Completed(
        val count: Int,
        val hours: Long,
        val rerun: Set<Int> = emptySet(),
        val failed: Set<Int> = emptySet(),
        val retried: Set<Int> = emptySet(),
    )

    private val completed = mapOf(
        // Forty runs in twenty days, one of them green only on a re-run: 2.5%.
        "kotlin-service" to Completed(count = 40, hours = 12, rerun = setOf(8)),
        // Twenty-five daily runs, three flaky: two re-runs, and run 17, which failed and passed when run again as run 18: 12%.
        "slow-ci" to Completed(count = 25, hours = 24, rerun = setOf(3, 11), failed = setOf(17), retried = setOf(18)),
        // A run a week: four of the six are in the 30 days, too few for a rate.
        "neglected" to Completed(count = 6, hours = 168, failed = setOf(5)),
    )

    private const val RUN_IDS = 1000L
    private const val SHA_LENGTH = 40

    private val failedThenPassed =
        AttemptJobs(2, listOf(AttemptJob(1, "build", "failure", "Run tests"), AttemptJob(2, "build", "success", null)))

    /** Commit [n] as a 40-character sha that starts with the number, so the 7 characters a finding shows tell the commits apart. */
    private fun commit(n: Int) = "%07x".format(n).padEnd(SHA_LENGTH, '0')

    /** The runs, newest first, as the API lists them. */
    private fun Completed.listed(): List<CompletedRun> = (count downTo 1).map { n ->
        CompletedRun(
            id = RUN_IDS + n,
            createdAt = now.minus(Duration.ofHours((count - n + 1) * hours)),
            conclusion = if (n in failed) "failure" else "success",
            attempt = if (n in rerun) 2 else 1,
            headSha = commit(if (n in retried) n - 1 else n),
            headBranch = "main",
            event = if (n in retried) "workflow_dispatch" else "push",
        )
    }

    /** GitHub as it answers for the fixture repo [repo]: its own budgets file, when it has one, and the runs and pull requests above. */
    fun github(repo: String): GitHub {
        val budgets = TestGit.fixture(repo).resolve(Budgets.PATH).let { if (Files.exists(it)) Files.readString(it) else null }
        val seconds = builds[repo].orEmpty()
        val window = completed[repo]
        val ids = seconds.indices.map { it + 1L }
        val runs = ids.reversed().map { WorkflowRun(it, start.plusSeconds(it * HOUR)) }
        return FakeGitHub(
            budgets = budgets,
            runs = if (runs.isEmpty()) emptyMap() else mapOf("ci.yml" to runs),
            jobs = ids.associateWith { listOf(Job("build", "success", start, start.plusSeconds(seconds[it.toInt() - 1]))) },
            pulls = bumps[repo].orEmpty().mapIndexed { index, days ->
                PullRequest(index + 1, "Bump a dependency", now.minus(Duration.ofDays(days)))
            },
            releases = releases,
            completed = if (window == null) {
                CompletedRuns()
            } else {
                CompletedRuns(mapOf("ci.yml" to window.listed()), window.rerun.associate { RUN_IDS + it to failedThenPassed })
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

    /**
     * The CI as it answers for the fixture repo [repo]: the files under `fixtures/artifacts/<repo>` zipped as the artifact
     * `anubis-reports` of a successful push run 4242 on the default branch, uploaded two days before [now]; a repo with no such
     * directory has no artifact. The directories `<repo>.older-1` and `<repo>.older-2`, when there are any, are the artifacts of the
     * runs 4241 and 4240 before it, uploaded a day apart (the median of `test-times` reads up to three).
     */
    fun artifacts(repo: String): CiArtifacts {
        val newest = artifact(repo, 4242, 2)
        val older = listOfNotNull(artifact("$repo.older-1", 4241, 3, repo), artifact("$repo.older-2", 4240, 4, repo))
        return FakeArtifacts(newest, older, ci = "github-actions")
    }

    private fun artifact(directory: String, id: Long, daysOld: Long, repo: String = directory): CiArtifact? {
        val dir = Path.of(System.getProperty("repo.root"), "fixtures", "artifacts", directory)
        if (!Files.isDirectory(dir)) return null
        val files = Files.walk(dir).use { paths ->
            paths.filter(Files::isRegularFile).toList().sortedBy { it.relativeTo(dir).invariantSeparatorsPathString }
                .associate { it.relativeTo(dir).invariantSeparatorsPathString to Files.readAllBytes(it) }
        }
        val sha = "0123456789abcdef0123456789abcdef01234567"
        val run = CiRun(id, sha, now.minus(Duration.ofDays(daysOld)), "https://github.com/liveweird/$repo/actions/runs/$id")
        return CiArtifact(run, FakeArtifacts.zipBytes(files))
    }

    private fun daysAgo(days: Long): Instant = now.minus(Duration.ofDays(days))

    /**
     * Docker Hub's tags of the base images the fixture repos build from, each with its last push, at round numbers of days before
     * [now]. Node: an exact line (24.22.3, its newest 24.24.0 ninety days after it) under a higher line (26.15.0) pushed before it;
     * an older line (20.19.5) far behind; the floating tags of both; another flavour, a flavourless tag, a pre-release (never
     * measured against a flavoured tag), a name that is no version and `latest`. Temurin: the 21 line is rebuilt after the highest
     * line's last push (26.0.2.1_1), for the JDK and the JRE. The compose files' images: Postgres, an old line far behind a newer
     * one that has a patch of its own (18.2, 18.3), and Mailpit, whose tags have a `v` in front.
     */
    fun images(): ImageRegistry = FakeImageRegistry(
        mapOf(
            HubImage("library", "node") to mapOf(
                "20.5.0-alpine" to daysAgo(800), "20.19.5-alpine" to daysAgo(400), "24.22.3-alpine" to daysAgo(100),
                "24.24.0-alpine" to daysAgo(10), "24-alpine" to daysAgo(10), "26.15.0-alpine" to daysAgo(20), "26-alpine" to daysAgo(20),
                "24.24.0-slim" to daysAgo(10), "24.24.0" to daysAgo(10), "27.0.0-rc.1" to daysAgo(2), "lts-alpine" to daysAgo(10),
                "latest" to daysAgo(1),
            ),
            HubImage("library", "eclipse-temurin") to mapOf(
                "21.0.12_8-jdk-noble" to daysAgo(74), "21.0.13_9-jdk-noble" to daysAgo(44), "21.0.13.1_2-jdk-noble" to daysAgo(30),
                "26.0.2.1_1-jdk-noble" to daysAgo(60), "21.0.13.1_2-jre-noble" to daysAgo(30), "26.0.2.1_1-jre-noble" to daysAgo(60),
                "21-jre-noble" to daysAgo(30), "8u472-b08-jdk" to daysAgo(300),
            ),
            HubImage("library", "postgres") to mapOf(
                "16.2-alpine" to daysAgo(900), "17.6-alpine" to daysAgo(150), "18.2-alpine" to daysAgo(90), "18.3-alpine" to daysAgo(60),
                "18-alpine" to daysAgo(60), "latest" to daysAgo(1),
            ),
            HubImage("axllent", "mailpit") to mapOf("v1.28.0" to daysAgo(200), "v1.29.0" to daysAgo(120), "v1.29.1" to daysAgo(100)),
        ),
    )
}
