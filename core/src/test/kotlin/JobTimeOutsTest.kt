package ch.nokillswit.anubis

import ch.nokillswit.anubis.checks.JobTimeOuts
import ch.nokillswit.anubis.github.AttemptJob
import ch.nokillswit.anubis.github.GitHubRepo
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals

class JobTimeOutsTest {
    private val repo = GitHubRepo("liveweird", "flow")
    private val path = ".github/workflows/ci.yml"
    private val sha = "abc1234" + "0".repeat(33)

    private val workflow = """
        jobs:
          images:
            runs-on: ubuntu-latest
            timeout-minutes: 30
          build:
            runs-on: ubuntu-latest
          matrix:
            runs-on: ubuntu-latest
            timeout-minutes: 10
            strategy:
              matrix:
                os: [a, b]
          dynamic:
            runs-on: ubuntu-latest
            timeout-minutes: ${'$'}{{ vars.MINUTES }}
          call:
            uses: ./.github/workflows/reuse.yml
    """.trimIndent()

    private val reusable = """
        on: workflow_call
        jobs:
          inner:
            runs-on: ubuntu-latest
            timeout-minutes: 20
    """.trimIndent()

    private fun github(files: Map<String, String?> = mapOf("$path@$sha" to workflow, ".github/workflows/reuse.yml@$sha" to reusable)) =
        FakeGitHub(completed = CompletedRuns(files = files))

    private fun cancelled(name: String, minutes: Long?, conclusion: String? = "cancelled") =
        AttemptJob(1, name, conclusion, null, minutes?.let(Duration::ofMinutes))

    private fun read(github: FakeGitHub, vararg jobs: AttemptJob, at: String = sha) =
        JobTimeOuts(github, repo).read(path, at, jobs.toList())

    private fun cut(reading: JobTimeOuts.Reading) = reading.cut.map { it.job.name to it.minutes }

    @Test
    fun `a cancelled job that ran as long as its limit is cut, and one that stopped before is not`() {
        val github = github()
        val reading = read(github, cancelled("images", 35), cancelled("images", 30), cancelled("images", 29), cancelled("images", 2))
        assertEquals(listOf("images" to 35L, "images" to 30L), cut(reading))
        assertEquals(emptyList(), reading.unread)
        // The workflow, and the reusable workflow its job `call` stands for.
        assertEquals(listOf("file $path@$sha", "file .github/workflows/reuse.yml@$sha"), github.asked)
    }

    @Test
    fun `a job that declares no limit has GitHub's 360 minutes, and a matrix leg has its job's`() {
        val github = github()
        val reading = read(
            github, cancelled("build", 359), cancelled("build", 360), cancelled("matrix (a)", 9), cancelled("matrix (b)", 10),
            cancelled("matrix", 11),
        )
        assertEquals(listOf("build" to 360L, "matrix (b)" to 10L, "matrix" to 11L), cut(reading))
        assertEquals(emptyList(), reading.unread)
    }

    @Test
    fun `a job a reusable workflow stands for has the limit of the job it calls`() {
        val github = github()
        val reading = read(github, cancelled("call / inner", 19), cancelled("call / inner", 21))
        assertEquals(listOf("call / inner" to 21L), cut(reading))
        assertEquals(listOf("file $path@$sha", "file .github/workflows/reuse.yml@$sha"), github.asked)
    }

    @Test
    fun `a job that is not cancelled, never ran or has no times is not asked about`() {
        val github = github()
        val reading = read(
            github, cancelled("images", 90, "failure"), cancelled("images", 90, null), cancelled("images", 0), cancelled("images", null),
        )
        assertEquals(emptyList(), cut(reading))
        assertEquals(emptyList(), reading.unread)
        assertEquals(emptyList(), github.asked)
    }

    @Test
    fun `a limit that cannot be read is said so for each job, never guessed`() {
        val reading = read(github(), cancelled("dynamic", 90), cancelled("ghost", 90), cancelled("images", 5))
        assertEquals(emptyList(), cut(reading))
        assertEquals(
            listOf(
                "dynamic: timeout-minutes is not a positive number",
                "ghost: no job of $path has that name (a name made only of expressions cannot be matched)",
            ),
            reading.unread,
        )
    }

    @Test
    fun `a workflow that is not there, is no workflow or is too large leaves every limit unread`() {
        val missing = read(github(mapOf("$path@$sha" to null)), cancelled("images", 90))
        assertEquals(listOf("images: $path is not in the repo at abc1234"), missing.unread)
        val broken = read(github(mapOf("$path@$sha" to "jobs: [")), cancelled("images", 90))
        assertEquals(listOf("images: $path is not valid YAML"), broken.unread)
        val large = read(github(mapOf("$path@$sha" to "#".repeat(512 * 1024 + 1))), cancelled("images", 90))
        assertEquals(listOf("images: $path is over 524288 bytes"), large.unread)
        assertEquals(emptyList(), cut(large))
    }

    @Test
    fun `a workflow is read once for a commit, and the reads of a repo are bounded`() {
        val github = github()
        val timeOuts = JobTimeOuts(github, repo)
        repeat(3) { timeOuts.read(path, sha, listOf(cancelled("images", 35))) }
        assertEquals(listOf("file $path@$sha", "file .github/workflows/reuse.yml@$sha"), github.asked)
        // One workflow and no reusable one a commit: the reads run out at the 61st commit.
        val limited = "jobs:\n  images:\n    timeout-minutes: 30"
        val files = (0 until JobTimeOuts.MAX_READS + 1).associate { "$path@%040x".format(it) to limited }
        val bounded = FakeGitHub(completed = CompletedRuns(files = files))
        val spent = JobTimeOuts(bounded, repo)
        val readings = files.keys.map { spent.read(path, it.substringAfter('@'), listOf(cancelled("images", 35))) }
        assertEquals(List(JobTimeOuts.MAX_READS) { true } + false, readings.map { it.cut.isNotEmpty() })
        assertEquals(
            listOf("images: the 60 workflow files the check reads of a repo are read already"),
            readings.last().unread,
        )
        assertEquals(JobTimeOuts.MAX_READS, bounded.asked.size)
    }
}
