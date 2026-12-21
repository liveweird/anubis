package ch.nokillswit.anubis.checks

/**
 * Whether a step of a workflow runs tests, by its name (DESIGN.md M2-5b, `flake-rate-v2`). GitHub says which step of a job failed and
 * not why, and an unnamed step is named after its command (`Run ./gradlew check`), so the name is all there is without the job's log.
 *
 * A step runs tests when a word of its name is one of [TESTS], or when it calls Gradle with a task that does (`check`, `build`,
 * `test`, `:server:jvmTest`; not one it excludes with `-x`). A step whose first word says it prepares, cleans up, scans or reports
 * ([PREPARES]: "Pull the test PostgreSQL image", "Publish coverage report") does not, whatever it is for, and neither does one that
 * only builds an image or fetches a browser or images ([FETCHES]). Nor does any other: a download, an audit.
 *
 * The limits, both ways: a test step that broke on a download (Gradle resolves in the step that tests) reads as a test failure, and a
 * test step whose name says nothing of tests is not seen. The check names each step it left out, so neither is silent.
 */
internal object TestSteps {
    private val TESTS = setOf(
        "test", "tests", "testing", "unittest", "pytest", "vitest", "playwright", "e2e", "coverage", "journey", "journeys", "smoke",
        "gates", "baselines",
    )
    private val PREPARES = setOf(
        "pull", "pre", "prepull", "resolve", "install", "download", "restore", "cache", "save", "upload", "scan", "set", "setup",
        "start", "stop", "collect", "capture", "list", "remove", "post", "publish", "report", "comment", "generate", "deploy", "wait",
    )

    /** An image build ("Build the e2e image", nothing after it) and the commands that fetch or build what the tests run in. */
    private val FETCHES = Regex("^build (\\w+ ){0,3}images?( \\(.*)?$|playwright install|compose (pull|build)|docker (pull|build)")
    private val GRADLE_TASKS = setOf("check", "build")
    private val NOT_A_WORD = Regex("[^a-z0-9]+")
    private val SPACE = Regex("\\s+")

    /** GitHub's prefix of a step without a name. */
    private const val UNNAMED = "run "
    private val GRADLE = setOf("gradle", "gradlew")
    private val EXCLUDED_TASK = Regex("\\s-x\\s+\\S+")

    fun runsTests(step: String): Boolean {
        val name = step.lowercase().removePrefix(UNNAMED).replace(EXCLUDED_TASK, "")
        val words = name.split(NOT_A_WORD).filter { it.isNotEmpty() }
        val prepares = words.firstOrNull() in PREPARES || FETCHES.containsMatchIn(name)
        return !prepares && (words.any { it in TESTS } || callsGradleTests(name, words))
    }

    private fun callsGradleTests(name: String, words: List<String>): Boolean =
        words.any { it in GRADLE } && name.split(SPACE).filterNot { it.startsWith("-") }.map { it.substringAfterLast(':') }
            .any { it in GRADLE_TASKS || it.endsWith("test") }
}
