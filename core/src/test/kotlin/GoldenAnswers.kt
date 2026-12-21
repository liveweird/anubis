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
import ch.nokillswit.anubis.github.WorkflowRun
import ch.nokillswit.anubis.registry.ImageRegistry
import ch.nokillswit.anubis.registry.MavenRepository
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
 * requests, and the releases of Gradle and of the actions its workflows use) and what Maven Central, the npm registry and Docker Hub
 * say of the versions the fixture repos pin. The answers are data, `fixtures/answers` ([AnswerFiles]); what is here is how a
 * series of runs becomes the API's runs, and the fakes they are given to. A golden changes only when a check, a fixture repo or an
 * answer file does. A repo with no file has no runs and no pull requests.
 */
internal object GoldenAnswers {
    val now: Instant = AnswerFiles.now()
    val clock: Clock = Clock.fixed(now, ZoneOffset.UTC)

    /** The first hour of the successful runs of a repo's `builds`, one an hour. */
    private val start = Instant.parse("2026-12-01T00:00:00Z")
    private const val HOUR = 3600L

    private const val RUN_IDS = 1000L
    private const val SHA_LENGTH = 40

    private val failedThenPassed =
        AttemptJobs(2, listOf(AttemptJob(1, "build", "failure", "Run tests"), AttemptJob(2, "build", "success", null)))

    private val failedAtTheImages = AttemptJobs(1, listOf(AttemptJob(1, "images", "failure", "Build images")))

    /** Commit [n] as a 40-character sha that starts with the number, so the 7 characters a finding shows tell the commits apart. */
    private fun commit(n: Int) = "%07x".format(n).padEnd(SHA_LENGTH, '0')

    /** The runs, newest first, as the API lists them. */
    private fun RunSeries.listed(): List<CompletedRun> = (count downTo 1).map { n ->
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

    private fun RunSeries.attempts(): Map<Long, AttemptJobs> =
        rerun.associate { RUN_IDS + it to failedThenPassed } + failed.associate { RUN_IDS + it to failedAtTheImages }

    /** GitHub as it answers for the fixture repo [repo]: its own budgets file, when it has one, and the runs and pull requests above. */
    fun github(repo: String): GitHub {
        val budgets = TestGit.fixture(repo).resolve(Budgets.PATH).let { if (Files.exists(it)) Files.readString(it) else null }
        val answers = AnswerFiles.repo(repo)
        val seconds = answers.builds
        val window = answers.completed
        val ids = seconds.indices.map { it + 1L }
        val runs = ids.reversed().map { WorkflowRun(it, start.plusSeconds(it * HOUR)) }
        return FakeGitHub(
            budgets = budgets,
            runs = if (runs.isEmpty()) emptyMap() else mapOf("ci.yml" to runs),
            jobs = ids.associateWith { listOf(Job("build", "success", start, start.plusSeconds(seconds[it.toInt() - 1]))) },
            pulls = answers.bumps.mapIndexed { index, days ->
                PullRequest(index + 1, "Bump a dependency", now.minus(Duration.ofDays(days)))
            },
            releases = AnswerFiles.releases(),
            completed = if (window == null) {
                CompletedRuns()
            } else {
                CompletedRuns(mapOf("ci.yml" to window.listed()), window.attempts())
            },
        )
    }

    /** Maven Central: Ktor and Kotlin as the fixture repos pin them, a little behind; the CLI library is absent on purpose (unresolved). */
    fun maven(): MavenRepository = FakeMavenRepository(AnswerFiles.maven())

    /** The npm registry: React a major behind and TypeScript old for the neglected repo, the rest current. */
    fun npm(): NpmRegistry = FakeNpmRegistry(AnswerFiles.npm())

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

    /** Docker Hub's tags of the base images the fixture repos build from and of their compose files' images (`fixtures/README.md`). */
    fun images(): ImageRegistry = FakeImageRegistry(AnswerFiles.images())
}
