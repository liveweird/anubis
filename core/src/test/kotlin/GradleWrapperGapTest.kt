package ch.nokillswit.anubis

import ch.nokillswit.anubis.checks.GradleWrapperGap
import ch.nokillswit.anubis.engine.LazyRepoSource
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

/** What the Gradle wrapper check measures, over repos held in memory and Gradle's releases held in a map. */
class GradleWrapperGapTest {
    private val repo = RepoRef.of("https://github.com/liveweird/flow")
    private val day = 86_400L
    private val start = Instant.parse("2026-01-01T00:00:00Z")

    private fun release(tag: String, days: Long, prerelease: Boolean = false) = Release(tag, prerelease, start.plusSeconds(days * day))

    private val gradle = FakeGitHub(
        releases = mapOf(
            "gradle/gradle" to listOf(
                release("v10.0.0-rc-1", 400, prerelease = true),
                release("v9.9.3", 300),
                release("v8.14.4", 301),
                release("v9.9.0", 280),
                release("v8.5.0", 100),
            ),
        ),
    )

    private fun context(files: Map<String, String>): CheckContext =
        CheckContext(repo, LazyRepoSource(FakeWorkspace(mapOf(repo.name to MemoryTree(files))), repo))

    private fun wrapper(properties: String) = context(mapOf(GradleWrapperGap.PATH to properties))

    private fun distribution(url: String) = "distributionBase=GRADLE_USER_HOME\ndistributionUrl=$url\nzipStoreBase=GRADLE_USER_HOME\n"

    private fun measured(outcome: CheckOutcome): Map<String, Double> = outcome.measurements.associate { it.name to it.value }

    @Test
    fun `a wrapper is measured by the years between its release and the newest one, and a major behind is counted`() {
        val check = GradleWrapperGap(gradle)
        assertIs<ReadsRepo>(check)
        val outcome = check.run(wrapper(distribution("https\\://services.gradle.org/distributions/gradle-8.5-bin.zip")))

        val libyears = 200.0 * day / 31_557_600
        assertEquals(
            mapOf("libyears" to libyears, "majors_behind" to 1.0, "outdated" to 1.0, "dependencies" to 1.0, "unresolved" to 0.0),
            measured(outcome),
        )
        assertTrue(outcome.measurements.map { it.name }.containsAll(check.measures))
        assertEquals(
            listOf("gradle/wrapper/gradle-wrapper.properties:2: gradle 8.5 -> v9.9.3: 200 day(s) behind, a new major version"),
            outcome.findings.map { it.toString() },
        )
        assertEquals(Provenance("github-releases-api", "2022-11-28"), outcome.provenance)
        assertEquals(GradleWrapperGap.ID, check.id)
        assertEquals("gradle-wrapper-gap", check.id.value)
        assertEquals(listOf("releases gradle/gradle limit 100"), gradle.asked.distinct())
    }

    @Test
    fun `a wrapper at the newest release is current, and the all distribution and a spaced property are read`() {
        val current = GradleWrapperGap(gradle).run(wrapper("distributionUrl = https://x.example/d/gradle-9.9.3-all.zip\n"))
        assertEquals(0.0, measured(current).getValue("libyears"))
        assertEquals(0.0, measured(current).getValue("outdated"))
        assertEquals(emptyList(), current.findings)
        val minor = GradleWrapperGap(gradle).run(wrapper("distributionUrl:https\\://x.example/d/gradle-9.9.0-bin.zip"))
        assertEquals(1.0, measured(minor).getValue("outdated"))
        assertEquals(0.0, measured(minor).getValue("majors_behind"))
    }

    @Test
    fun `a wrapper whose release is not in the newest hundred is asked by tag, and one GitHub does not know is an error`() {
        // A full page of releases: the listing may not hold them all, so the one it lacks is asked by its tag.
        val page = FakeGitHub(releases = mapOf("gradle/gradle" to (1..100).map { release("v9.9.${100 - it}", 400L - it) }))
        val unknown = GradleWrapperGap(page).run(wrapper(distribution("https://x.example/gradle-7.0-bin.zip")))
        assertEquals("gradle/wrapper/gradle-wrapper.properties:2: gradle/gradle has no release for 7.0", unknown.error)
        assertEquals(emptyList(), unknown.measurements)
        assertEquals("release gradle/gradle v7.0.0", page.asked.last())
        // Fewer than a page: the listing holds every release, so nothing is asked by tag.
        val short = GradleWrapperGap(gradle).run(wrapper(distribution("https://x.example/gradle-7.0-bin.zip")))
        assertEquals("gradle/wrapper/gradle-wrapper.properties:2: gradle/gradle has no release for 7.0", short.error)
        assertEquals(listOf("releases gradle/gradle limit 100"), gradle.asked)
        val none = GradleWrapperGap(FakeGitHub()).run(wrapper(distribution("https://x.example/gradle-8.5-bin.zip")))
        assertEquals("gradle/wrapper/gradle-wrapper.properties:2: GitHub has no repository gradle/gradle, or it is private", none.error)
        assertEquals(emptyList(), none.measurements)
    }

    @Test
    fun `a distributionUrl set twice is an error, since the properties take the last and not the first`() {
        val twice = "distributionUrl=https://x.example/gradle-9.9.3-bin.zip\ndistributionUrl=https://x.example/gradle-8.5-bin.zip\n"
        val outcome = GradleWrapperGap(gradle).run(wrapper(twice))
        assertEquals("gradle/wrapper/gradle-wrapper.properties:2: the distributionUrl is set twice (also on line 1)", outcome.error)
        assertEquals(emptyList(), outcome.measurements)
    }

    @Test
    fun `a repo with no wrapper, or one that names no version the check can order, is an error and measures nothing`() {
        val check = GradleWrapperGap(gradle)
        listOf(
            context(mapOf("build.gradle.kts" to "")) to "gradle/wrapper/gradle-wrapper.properties is not in the repo",
            wrapper("zipStoreBase=GRADLE_USER_HOME\n") to "gradle/wrapper/gradle-wrapper.properties has no distributionUrl",
            wrapper(distribution("https://x.example/dist/gradle-latest-bin.zip")) to
                "gradle/wrapper/gradle-wrapper.properties:2: the distributionUrl names no Gradle version",
            wrapper(distribution("https://x.example/dist/custom.zip")) to
                "gradle/wrapper/gradle-wrapper.properties:2: the distributionUrl names no Gradle version",
            wrapper(distribution("https://x.example/dist/gradle-8.5+x-bin.zip")) to
                "gradle/wrapper/gradle-wrapper.properties:2: the distributionUrl names no Gradle version",
        ).forEach { (given, reason) ->
            val outcome = check.run(given)
            assertEquals(reason, outcome.error)
            assertEquals(emptyList(), outcome.measurements)
        }
    }
}
