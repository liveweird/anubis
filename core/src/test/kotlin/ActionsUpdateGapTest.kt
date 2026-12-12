package ch.nokillswit.anubis

import ch.nokillswit.anubis.checks.ActionsUpdateGap
import ch.nokillswit.anubis.engine.LazyRepoSource
import ch.nokillswit.anubis.github.MemoGitHub
import ch.nokillswit.anubis.github.Release
import ch.nokillswit.anubis.model.CheckContext
import ch.nokillswit.anubis.model.CheckOutcome
import ch.nokillswit.anubis.model.Provenance
import ch.nokillswit.anubis.model.ReadsRepo
import ch.nokillswit.anubis.model.RepoRef
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** What the GitHub Actions check measures, over repos held in memory and the actions' releases held in a map. */
class ActionsUpdateGapTest {
    private val repo = RepoRef.of("https://github.com/liveweird/flow")
    private val day = 86_400L
    private val start = Instant.parse("2026-01-01T00:00:00Z")
    private val sha = "0123456789abcdef0123456789abcdef01234567"
    private val ci = ".github/workflows/ci.yml"

    private fun release(tag: String, days: Long, prerelease: Boolean = false) = Release(tag, prerelease, start.plusSeconds(days * day))

    /** The API's order: a backport of an old line (v2.8.0) is published after the new major, and a release candidate is flagged. */
    private fun github() = FakeGitHub(
        releases = mapOf(
            "actions/checkout" to listOf(
                release("v8.0.0-rc.1", 320, prerelease = true), release("v2.8.0", 301), release("v7.0.1", 300),
                release("v6.0.1", 200), release("v6.0.0", 190),
            ),
            "actions/setup-java" to listOf(release("v6.3.0", 250), release("v5.0.0", 100)),
            "actions/cache" to listOf(release("v4.2.0", 220), release("v3.1.0", 100)),
        ),
    )

    private fun context(files: Map<String, String>): CheckContext =
        CheckContext(repo, LazyRepoSource(FakeWorkspace(mapOf(repo.name to MemoryTree(files))), repo))

    /** A workflow whose steps use [uses], one per line from line 4. */
    private fun workflow(vararg uses: String): String =
        "jobs:\n  build:\n    steps:\n" + uses.joinToString("") { "      - uses: $it\n" }

    private fun measured(outcome: CheckOutcome): Map<String, Double> = outcome.measurements.associate { it.name to it.value }

    private fun lines(outcome: CheckOutcome): List<String> = outcome.findings.map { it.toString() }

    @Test
    fun `the actions a repo uses are measured by the newest release by version, once each, local ones left out`() {
        val gh = github()
        val check = ActionsUpdateGap(gh)
        assertIs<ReadsRepo>(check)
        val outcome = check.run(
            context(
                mapOf(
                    ci to workflow(
                        "actions/checkout@v6", "actions/setup-java@$sha # v6.3.0", "actions/cache@v3", "./.github/actions/local",
                    ),
                    ".github/workflows/release.yaml" to workflow("actions/checkout@v6", "actions/checkout@v7.0.1"),
                ),
            ),
        )

        val libyears = (100 + 120) * day / 31_557_600.0
        assertEquals(
            mapOf("libyears" to libyears, "majors_behind" to 2.0, "outdated" to 2.0, "dependencies" to 4.0, "unresolved" to 0.0),
            measured(outcome),
        )
        assertTrue(outcome.measurements.map { it.name }.containsAll(check.measures))
        assertEquals(
            listOf(
                "$ci:6: actions/cache v3 -> v4.2.0: 120 day(s) behind, a new major version",
                "$ci:4: actions/checkout v6 -> v7.0.1: 100 day(s) behind, a new major version",
            ),
            lines(outcome),
        )
        assertEquals(Provenance("github-releases-api", "2022-11-28"), outcome.provenance)
        assertEquals(ActionsUpdateGap.ID, check.id)
        assertEquals("actions-update-gap", check.id.value)
        val repos = listOf("actions/checkout", "actions/setup-java", "actions/cache")
        assertEquals(repos.map { "releases $it limit 100" }.toSet(), gh.asked.toSet())
    }

    @Test
    fun `what cannot be looked up is unresolved with a finding where it is used, and the rest is measured`() {
        val outcome = ActionsUpdateGap(github()).run(
            context(
                mapOf(
                    ci to workflow(
                        "actions/checkout@v7.0.1", "docker://alpine:3.20", "actions/setup-java@main", "actions/cache@\${{ inputs.cache }}",
                        "actions/setup-java@$sha", "actions/..@v1", "ghost/missing@v1", "actions/cache@v9.9.9",
                    ),
                ),
            ),
        )
        assertEquals(
            mapOf("libyears" to 0.0, "majors_behind" to 0.0, "outdated" to 0.0, "dependencies" to 8.0, "unresolved" to 7.0),
            measured(outcome),
        )
        assertEquals(
            listOf(
                "$ci:5: docker://alpine:3.20: a Docker image is not measured",
                "$ci:6: actions/setup-java@main: main is a branch or a tag that is no version",
                "$ci:7: actions/cache@\${{ inputs.cache }}: the reference is an expression",
                "$ci:8: actions/setup-java@$sha: a commit SHA with no version comment",
                "$ci:9: actions/.. v1: actions/.. is not a GitHub repository name",
                "$ci:10: ghost/missing v1: GitHub has no repository ghost/missing, or it is private",
                "$ci:11: actions/cache v9.9.9: actions/cache has no release for v9.9.9",
            ),
            lines(outcome),
        )
    }

    @Test
    fun `a repo with nothing to measure, or nothing it can place, is an error and measures nothing`() {
        val check = ActionsUpdateGap(github())
        listOf(
            mapOf("build.gradle.kts" to "") to "the repo has no workflow file",
            mapOf(ci to "jobs:\n  build:\n    steps:\n      - run: ./gradlew check\n") to "no workflow uses an action",
            mapOf(ci to workflow("./.github/actions/local")) to "no workflow uses an action",
            mapOf(ci to workflow("docker://alpine:3.20", "actions/checkout@main")) to "none of its 2 actions can be placed",
            mapOf(ci to workflow("ghost/missing@v1")) to "none of its 1 actions can be placed",
            mapOf(ci to "name: ci\n") to "$ci has no jobs",
        ).forEach { (files, reason) ->
            val outcome = check.run(context(files))
            assertEquals(reason, outcome.error)
            assertEquals(emptyList(), outcome.measurements)
        }
        val broken = check.run(context(mapOf(ci to "jobs: [a")))
        assertEquals("$ci is not valid YAML", broken.error)
    }

    /** [workflows] files, each using a release of one of [repos] repositories. */
    private fun many(workflows: Int, repos: Int): Map<String, String> =
        (1..workflows).associate { ".github/workflows/w$it.yml" to workflow("o/r${it % repos}@v1.0.0") }

    private fun manyReleases(repos: Int) = FakeGitHub(releases = (0 until repos).associate { "o/r$it" to listOf(release("v1.0.0", 1)) })

    @Test
    fun `a workflow file over its size, or with too many aliases, is an error that names it, and one at the limit is read`() {
        val check = ActionsUpdateGap(github())
        val head = "jobs:\n  build:\n    steps:\n      - uses: actions/checkout@v6\n"
        // Comment lines of 100 characters, for a line over 64 KiB is refused whatever it holds.
        val padding = 512 * 1024 - head.length
        val atTheLimit = head + "${"#".repeat(99)}\n".repeat(padding / 100) + "#".repeat(padding % 100)
        assertEquals(512 * 1024, atTheLimit.length)
        assertEquals(null, check.run(context(mapOf(ci to atTheLimit))).error)
        val over = check.run(context(mapOf(ci to atTheLimit + "#")))
        assertEquals("$ci is 524289 bytes, over the 524288 bytes read", over.error)
        assertEquals(emptyList(), over.measurements)
        val aliases = "x: &a 1\n" + head + (1..20).joinToString("") { "      - run: *a\n" }
        val many = check.run(context(mapOf(ci to aliases)))
        assertEquals("$ci cannot be read (it has more than 20 YAML anchors and aliases)", many.error)
        val twenty = "x: &a 1\n" + head + (1..19).joinToString("") { "      - run: *a\n" }
        assertEquals(null, check.run(context(mapOf(ci to twenty))).error)
    }

    @Test
    fun `a repository is one whatever its case, for the requests and for the fifty`() {
        val fake = FakeGitHub(releases = mapOf("actions/checkout" to listOf(release("v6.0.1", 200), release("v6.0.0", 190))))
        val outcome = ActionsUpdateGap(MemoGitHub(fake)).run(
            context(mapOf(ci to workflow("actions/checkout@v6.0.0", "Actions/Checkout@v6.0.0", "ACTIONS/checkout@v6.0.0"))),
        )
        assertEquals(null, outcome.error)
        assertEquals(3.0, measured(outcome).getValue("dependencies"))
        assertEquals(1, fake.asked.count { it.startsWith("releases ") }, fake.asked.toString())
        // Sixty spellings of one repository are one repository, not sixty over the fifty.
        val spellings = (0 until 60).map { i ->
            val owner = "owner".mapIndexed { j, c -> if ((i shr j) and 1 == 1) c.uppercaseChar() else c }.joinToString("")
            val name = "repo".mapIndexed { j, c -> if ((i shr (5 + j)) and 1 == 1) c.uppercaseChar() else c }.joinToString("")
            "$owner/$name@v1.0.0"
        }
        val many = FakeGitHub()
        val sixty = ActionsUpdateGap(MemoGitHub(many)).run(context(mapOf(ci to workflow(*spellings.toTypedArray()))))
        assertEquals("none of its 60 actions can be placed", sixty.error)
        assertEquals(1, many.asked.count { it.startsWith("releases ") }, many.asked.toString())
    }

    @Test
    fun `control characters in a reference are spaces in the finding that names it`() {
        val outcome = ActionsUpdateGap(github()).run(
            context(mapOf(ci to workflow("actions/checkout@v6", "\"ac\\0tions/chec\\ek@v6\""))),
        )
        assertEquals(null, outcome.error)
        assertEquals(
            listOf("$ci:5: ac tions/chec k v6: ac tions/chec k is not a GitHub repository name"),
            outcome.findings.map { it.toString() }.filter { "ac tions" in it },
        )
        assertTrue(outcome.findings.none { f -> f.message.any { it.isISOControl() } })
    }

    @Test
    fun `at most a hundred workflow files and fifty action repositories are read, and a repo over either is an error`() {
        val atTheLimit = ActionsUpdateGap(manyReleases(50)).run(context(many(workflows = 100, repos = 50)))
        assertEquals(null, atTheLimit.error)
        assertEquals(50.0, measured(atTheLimit).getValue("dependencies"))

        val files = ActionsUpdateGap(manyReleases(50)).run(context(many(workflows = 101, repos = 50)))
        assertEquals("the repo has 101 workflow files: over the 100 read", files.error)
        val repos = ActionsUpdateGap(manyReleases(51)).run(context(many(workflows = 51, repos = 51)))
        assertEquals("the workflows use actions of 51 repositories: over the 50 read", repos.error)
    }
}
