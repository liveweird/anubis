package ch.nokillswit.anubis

import ch.nokillswit.anubis.checks.Lookup
import ch.nokillswit.anubis.checks.Pin
import ch.nokillswit.anubis.checks.ReleaseGap
import ch.nokillswit.anubis.checks.UnreadableManifest
import ch.nokillswit.anubis.github.Release
import ch.nokillswit.anubis.registry.MavenVersion
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** How far behind the newest release of a GitHub repository a pinned version is, over releases held in a map. */
class ReleaseGapTest {
    private val day = 86_400L
    private val start = Instant.parse("2026-06-01T00:00:00Z")

    private fun at(days: Long): Instant = start.plusSeconds(days * day)

    private fun release(tag: String, days: Long, prerelease: Boolean = false) = Release(tag, prerelease, at(days))

    private fun pin(text: String, exact: Boolean = text.removePrefix("v").split('.').size >= 3): Pin =
        Pin(checkNotNull(MavenVersion.parse(text.removePrefix("v"))), exact, text)

    private fun lookup(github: FakeGitHub, text: String, owner: String = "actions", name: String = "checkout", exact: Boolean? = null) =
        ReleaseGap(github).lookup(owner, name, if (exact == null) pin(text) else pin(text, exact))

    /** The API's order: newest first by date, so the backport of an old line sits above the new major published the day before. */
    private val checkout = mapOf(
        "actions/checkout" to listOf(
            release("v8.0.0-rc.1", 40, prerelease = true),
            release("v2.8.0", 31),
            release("v7.0.1", 30),
            release("v6.3.0", 20),
            release("v6.0.0", 10),
            release("nightly", 9),
            release("v1", 1),
        ),
    )

    @Test
    fun `the newest release is the highest version, never the latest date, and a prerelease never competes`() {
        val github = FakeGitHub(releases = checkout)
        assertEquals(Lookup.Behind("v7.0.1", 10 * day, major = true), lookup(github, "v6.3.0"))
        assertEquals(Lookup.Behind("v7.0.1", 20 * day, major = true), lookup(github, "v6.0.0"))
        assertEquals(Lookup.Current, lookup(github, "v7.0.1"))
        assertEquals(listOf("releases actions/checkout limit 100"), github.asked.distinct())
    }

    @Test
    fun `a release a minor or a patch behind is not a new major`() {
        val github = FakeGitHub(releases = mapOf("actions/cache" to listOf(release("v4.2.1", 30), release("v4.0.0", 10))))
        assertEquals(Lookup.Behind("v4.2.1", 20 * day, major = false), lookup(github, "v4.0.0", "actions", "cache"))
    }

    @Test
    fun `a major or a minor alone means the newest release that starts with it`() {
        val github = FakeGitHub(releases = checkout)
        assertEquals(Lookup.Behind("v7.0.1", 10 * day, major = true), lookup(github, "v6"))
        assertEquals(Lookup.Current, lookup(github, "v7"))
        assertEquals(Lookup.Behind("v7.0.1", 20 * day, major = true), lookup(github, "v6.0", exact = false))
        // A line the listing does not hold, below the newest release, is behind and must be dated: no tag does here, so it is an error.
        assertEquals(
            "v5 of actions/checkout is behind v7.0.1, but no release of its line gives a date",
            assertFailsWith<UnreadableManifest> { lookup(github, "v5") }.reason,
        )
        assertEquals(Lookup.Unresolved("actions/checkout has no release for v9"), lookup(github, "v9"))
    }

    @Test
    fun `the only release being a prerelease leaves nothing newer, and a pin that is no release is unresolved`() {
        assertEquals(Lookup.Unresolved("actions/checkout has no release for v9.0.0"), lookup(FakeGitHub(releases = checkout), "v9.0.0"))
        val onlyPre = FakeGitHub(releases = mapOf("actions/checkout" to listOf(release("v2.0.0", 5, prerelease = true))))
        assertEquals(Lookup.Current, lookup(onlyPre, "v2.0.0"))
    }

    @Test
    fun `a release outside the newest hundred is asked by its tag, rebuilt from the numbers`() {
        val recent = (1..100).map { release("v9.0.${100 - it}", 500L - it) }
        val github = FakeGitHub(releases = mapOf("actions/checkout" to recent + release("v6.3.0", 20) + release("v8.5.0", 15)))
        assertEquals(Lookup.Behind("v9.0.99", 479 * day, major = true), lookup(github, "v6.3.0"))
        assertEquals(listOf("releases actions/checkout limit 100", "release actions/checkout v6.3.0"), github.asked)
        assertEquals(Lookup.Behind("v9.0.99", 484 * day, major = true), lookup(github, "v8.5.0"))
        // A two-number pin is rebuilt with a patch of zero, and a release that is not there is unresolved, not an error.
        assertEquals(Lookup.Unresolved("actions/checkout has no release for 6.4"), lookup(github, "6.4", exact = true))
        assertEquals("release actions/checkout v6.4.0", github.asked.last())
    }

    @Test
    fun `a floating pin whose line is older than the newest hundred is behind, never current`() {
        val recent = (1..100).map { release("v9.0.${100 - it}", 500L - it) }
        val older = listOf(release("v6.3.0", 40), release("v6", 20), release("v8.1.0", 30), release("v8.0.0", 15))
        val github = FakeGitHub(releases = mapOf("actions/checkout" to recent + older))
        // `@v6`: dated by the release the tag `v6` gives, and a new major is a major.
        assertEquals(Lookup.Behind("v9.0.99", 479 * day, major = true), lookup(github, "v6"))
        assertEquals(listOf("releases actions/checkout limit 100", "release actions/checkout v6"), github.asked)
        // `@v8.0`: `v8.0` is no tag, `v8.0.0` is, and a newer major is above it.
        assertEquals(Lookup.Behind("v9.0.99", 484 * day, major = true), lookup(github, "v8.0", exact = false))
        assertEquals(listOf("release actions/checkout v8.0", "release actions/checkout v8.0.0"), github.asked.takeLast(2))
        // A line above the newest release is no gap: it is unresolved, as before.
        assertEquals(Lookup.Unresolved("actions/checkout has no release for v10"), lookup(github, "v10"))
    }

    @Test
    fun `a floating pin behind in minor only is not a new major, and one no tag can date is an error`() {
        val recent = (1..100).map { release("v9.1.${100 - it}", 500L - it) }
        val github = FakeGitHub(releases = mapOf("actions/checkout" to recent + release("v9.0", 100)))
        assertEquals(Lookup.Behind("v9.1.99", 399 * day, major = false), lookup(github, "v9.0", exact = false))
        val none = FakeGitHub(releases = mapOf("actions/checkout" to recent))
        val error = assertFailsWith<UnreadableManifest> { lookup(none, "v6") }
        assertEquals("v6 of actions/checkout is behind v9.1.99, but no release of its line gives a date", error.reason)
        assertEquals(
            listOf("releases actions/checkout limit 100", "release actions/checkout v6", "release actions/checkout v6.0.0"),
            none.asked,
        )
    }

    @Test
    fun `a listing shorter than a page holds every release, so a tag it lacks is never asked for`() {
        val github = FakeGitHub(releases = mapOf("actions/cache" to listOf(release("v4.2.1", 30), release("v4.0.0", 10))))
        // A floating pin whose line has no release at all, below a newer major: an error, with no by-tag request.
        val error = assertFailsWith<UnreadableManifest> { lookup(github, "v3", name = "cache") }
        assertEquals("v3 of actions/cache is behind v4.2.1, but no release of its line gives a date", error.reason)
        // An exact pin the complete listing lacks: unresolved, again with no by-tag request.
        assertEquals(Lookup.Unresolved("actions/cache has no release for v4.1.0"), lookup(github, "v4.1.0", name = "cache"))
        assertEquals(List(2) { "releases actions/cache limit 100" }, github.asked)
    }

    @Test
    fun `an exact pin matches a listed release of its own flavour only`() {
        val github = FakeGitHub(releases = mapOf("google/guava" to listOf(release("v33.8.0-jre", 20), release("v34.0.0-jre", 30))))
        // `33.8.0` has no flavour: the `-jre` build of the same numbers is another release (the listing is complete, so no tag is asked).
        assertEquals(Lookup.Unresolved("google/guava has no release for 33.8.0"), lookup(github, "33.8.0", "google", "guava"))
        assertEquals(listOf("releases google/guava limit 100"), github.asked)
        assertEquals(Lookup.Behind("v34.0.0-jre", 10 * day, major = true), lookup(github, "33.8.0-jre", "google", "guava"))
    }

    @Test
    fun `the numbers alone rebuild the tag of a plain release only, so a prerelease or a flavour is not asked for`() {
        assertEquals("v8.5.0", ReleaseGap.tagOf(MavenVersion.parse("8.5")!!))
        assertEquals("v1.2.3", ReleaseGap.tagOf(MavenVersion.parse("1.2.3")!!))
        assertEquals("v1.2.3.4", ReleaseGap.tagOf(MavenVersion.parse("1.2.3.4")!!))
        assertEquals("v6.0.0", ReleaseGap.tagOf(MavenVersion.parse("6")!!))
        assertNull(ReleaseGap.tagOf(MavenVersion.parse("9.0-rc-1")!!))
        assertNull(ReleaseGap.tagOf(MavenVersion.parse("33.8.0-jre")!!))
        val github = FakeGitHub(releases = mapOf("actions/checkout" to listOf(release("v7.0.1", 30))))
        assertEquals(Lookup.Unresolved("actions/checkout has no release for 9.0-rc-1"), lookup(github, "9.0-rc-1", exact = true))
        assertEquals(listOf("releases actions/checkout limit 100"), github.asked)
    }

    @Test
    fun `a tag reads as a version with or without its v, and a tag that is none is left out`() {
        assertEquals("6.3.0", ReleaseGap.versionOf("v6.3.0")?.raw)
        assertEquals("8.5.0", ReleaseGap.versionOf("8.5.0")?.raw)
        assertNull(ReleaseGap.versionOf("nightly"))
        assertNull(ReleaseGap.versionOf("release-2026"))
        assertNotNull(ReleaseGap.versionOf("v1"))
    }

    @Test
    fun `a repository GitHub does not know, or a name that is not one, is unresolved and asks nothing for the bad names`() {
        val github = FakeGitHub(releases = checkout)
        val unknown = Lookup.Unresolved("GitHub has no repository actions/nothing, or it is private")
        assertEquals(unknown, lookup(github, "v1.0.0", "actions", "nothing"))
        github.asked.clear()
        listOf(
            "." to ".",
            "actions" to "..",
            "actions" to ".",
            "actions" to "%2e%2e",
            "actions" to "%2F",
            "actions" to "a%2Fb",
            "actions" to "name#frag",
            "actions" to "name?x=1",
            "a/b" to "c",
            "-" to "x y",
            "" to "x",
            "a" to "",
        ).forEach { (owner, name) ->
            val refused = Lookup.Unresolved("$owner/$name is not a GitHub repository name")
            assertEquals(refused, lookup(github, "v1.0.0", owner, name), "$owner/$name")
        }
        assertEquals(emptyList(), github.asked)
    }

    @Test
    fun `a flavoured version competes only with its own flavour`() {
        val guava = listOf(release("v33.9.0-jre", 20), release("v34.0.0-android", 30), release("v33.8.0-jre", 10))
        val github = FakeGitHub(releases = mapOf("google/guava" to guava))
        assertEquals(Lookup.Behind("v33.9.0-jre", 10 * day, major = false), lookup(github, "33.8.0-jre", "google", "guava"))
    }
}
