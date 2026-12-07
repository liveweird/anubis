package ch.nokillswit.anubis

import ch.nokillswit.anubis.registry.MavenVersion
import ch.nokillswit.anubis.registry.SemVer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class VersionsTest {
    private fun maven(raw: String): MavenVersion = checkNotNull(MavenVersion.parse(raw)) { "'$raw' should parse" }

    @Test
    fun `the versions the family declares parse, with their numbers and their kind`() {
        // Real shapes from the sibling catalogs: Netty .Final, Guava -jre, OpenTelemetry -alpha, a BOM train, a short one.
        assertEquals(listOf(4L, 2L, 20L), maven("4.2.20.Final").numbers)
        assertEquals(listOf(2025L, 0L, 8L), maven("2025.0.8").numbers)
        assertEquals(listOf(3L, 4L), maven("3.4").numbers)
        assertEquals(4L, maven("4.2.20.Final").major)
        assertEquals("33.8.0-jre", maven("33.8.0-jre").toString())
        listOf("2.33.1-alpha", "1.6.0-RC1", "2.0.0-M1", "1.0-SNAPSHOT", "3.0.0-beta.2", "1.0-milestone-3", "1.0.0-cr2", "1.0-ea").forEach {
            assertTrue(maven(it).isPreRelease, it)
        }
        listOf("4.2.20.Final", "1.1.3.RELEASE", "1.0.0.GA", "2025.0.8", "3.4", "33.8.0-jre", "1.0.0-foo1", "5.0-jdk8").forEach {
            assertFalse(maven(it).isPreRelease, it)
        }
    }

    @Test
    fun `what is no Maven version is refused`() {
        val refused = listOf("", "v1.2", "1.2+", "[1.0,2.0)", "latest.release", "1..2", "1.2.", "-1.2", "1.2 ", "1.2-", "1.2--x")
        (refused + listOf("1.2+build", "1.2-rc.", "1.2-1")).forEach {
            assertNull(MavenVersion.parse(it), "'$it' should not parse")
        }
        assertNull(MavenVersion.parse("1." + "1.".repeat(40) + "1"), "too long")
        assertNull(MavenVersion.parse("1.99999999999999999999"), "a number that does not fit")
    }

    @Test
    fun `versions order by number, then stage, then the pre-release number`() {
        val ascending = listOf(
            "1.0-alpha", "1.0-alpha2", "1.0-beta", "1.0-beta.2", "1.0-m1", "1.0-m2", "1.0-rc", "1.0-RC1", "1.0-rc2", "1.0-SNAPSHOT",
            "1.0", "1.0.1", "1.1", "1.10", "2.0", "10.0",
        ).map(::maven)
        ascending.zipWithNext().forEach { (lower, higher) ->
            assertTrue(lower < higher, "$lower < $higher")
            assertTrue(higher > lower, "$higher > $lower")
        }
        assertEquals(0, maven("3.4").compareTo(maven("3.4.0")))
        assertEquals(0, maven("4.2.20.Final").compareTo(maven("4.2.20")))
        assertEquals(0, maven("1.0-RC1").compareTo(maven("1.0-rc.1")))
    }

    @Test
    fun `the newest is the highest of the used version's kind, never below it`() {
        val available = listOf("4.2.19.Final", "4.2.20.Final", "4.2.21.Final", "4.3.0.Beta1", "4.3.0.Alpha2", "4.1.99.Final")
        // A release competes with releases only: the beta of the next line is not an update.
        assertEquals("4.2.21.Final", MavenVersion.newest(maven("4.2.20.Final"), available).raw)
        // A pre-release competes with everything: the beta of the next line is a step up from an alpha.
        assertEquals("4.3.0.Beta1", MavenVersion.newest(maven("4.3.0.Alpha2"), available).raw)
        assertEquals("1.0.0", MavenVersion.newest(maven("1.0.0-rc1"), listOf("1.0.0-rc2", "1.0.0", "0.9.0")).raw)
        assertEquals("2.34.0", MavenVersion.newest(maven("2.33.1-alpha"), listOf("2.33.1", "2.34.0-alpha", "2.34.0")).raw)
        // The flavour must match.
        assertEquals("33.8.0-jre", MavenVersion.newest(maven("33.7.0-jre"), listOf("33.8.0-android", "33.8.0-jre", "33.9.0-android")).raw)
        assertEquals("33.9.0-jre", MavenVersion.newest(maven("33.7.0-jre"), listOf("33.8.0-android", "33.9.0-jre", "33.8.0")).raw)
        // The used version when nothing is above it, an older one is never newer, and an unparseable entry is ignored.
        assertEquals("2.0", MavenVersion.newest(maven("2.0"), listOf("1.9", "[1.0,2.0)", "latest")).raw)
        assertEquals("2.0", MavenVersion.newest(maven("2.0"), emptyList()).raw)
    }

    @Test
    fun `a date-style number never competes with a release-numbered version, in either direction`() {
        assertEquals("2.11.0", MavenVersion.newest(maven("2.10.0"), listOf("20030203.000129", "2.11.0")).raw)
        assertEquals("20030203.000129", MavenVersion.newest(maven("20030203.000129"), listOf("2.11.0", "1.0")).raw)
        assertEquals("2026.0.1", MavenVersion.newest(maven("2025.0.8"), listOf("2026.0.1", "3.0")).raw)
        assertEquals("999.0", MavenVersion.newest(maven("2.0"), listOf("999.0", "1000.0")).raw)
    }

    @Test
    fun `a year-numbered version competes with years only, not with a full date nor a release number`() {
        // (used, available, newest)
        val table = listOf(
            Triple("2025.0.8", listOf("20040616", "2025.0.9"), "2025.0.9"),
            Triple("2025.0.8", listOf("20040616", "2.0"), "2025.0.8"),
            Triple("2025.0.8", listOf("9999.1.0", "1000.0", "2026.0.1"), "9999.1.0"),
            Triple("20030203.000129", listOf("2025.0.9", "20040616", "20031231"), "20040616"),
            Triple("20030203", listOf("2025.0.9", "999.0"), "20030203"),
            Triple("3.4", listOf("2025.0.9", "20040616", "3.5"), "3.5"),
            Triple("9999.0", listOf("10000.0", "10001"), "9999.0"),
        )
        table.forEach { (used, available, newest) ->
            assertEquals(newest, MavenVersion.newest(maven(used), available).raw, "$used among $available")
        }
    }

    @Test
    fun `of equal versions the one that sorts first is taken, whatever the order of the list`() {
        val forwards = MavenVersion.newest(maven("3.4"), listOf("3.5", "3.5.0")).raw
        val backwards = MavenVersion.newest(maven("3.4"), listOf("3.5.0", "3.5")).raw
        assertEquals("3.5", forwards)
        assertEquals(forwards, backwards)
        // The used version wins a tie with a later spelling of itself.
        assertEquals("3.4", MavenVersion.newest(maven("3.4"), listOf("3.4.0")).raw)
    }

    @Test
    fun `semver parses the spec grammar and refuses the rest`() {
        assertEquals(SemVer(1, 2, 3), SemVer.parseOrNull("1.2.3"))
        assertEquals(SemVer(1, 2, 3, "rc.1", "build.5"), SemVer.parseOrNull("1.2.3-rc.1+build.5"))
        assertEquals("1.2.3-rc.1+build.5", SemVer.parseOrNull("1.2.3-rc.1+build.5").toString())
        assertEquals("1.2.3", SemVer.parseOrNull("1.2.3").toString())
        assertEquals("1.2.3+b", SemVer.parseOrNull("1.2.3+b").toString())
        assertEquals(19, SemVer.parseOrNull("19.0.0")?.major)
        listOf("", "1.2", "01.2.3", "1.2.3.4", "v1.2.3", "1.2.3-", "1.2.3-01", "1.2.3+", "^1.2.3", "1.2.3 ", "latest").forEach {
            assertNull(SemVer.parseOrNull(it), "'$it' should not parse")
        }
        assertNull(SemVer.parseOrNull("99999999999.0.0"), "major overflows")
        assertNull(SemVer.parseOrNull("0.99999999999.0"), "minor overflows")
        assertNull(SemVer.parseOrNull("0.0.99999999999"), "patch overflows")
        assertNull(SemVer.parseOrNull("1.2.3-" + "a".repeat(64)), "too long")
    }

    @Test
    fun `semver precedence is the spec's, build metadata ignored`() {
        // The spec's own ordering example, section 11.
        val ascending = listOf(
            "1.0.0-alpha", "1.0.0-alpha.1", "1.0.0-alpha.beta", "1.0.0-beta", "1.0.0-beta.2", "1.0.0-beta.11",
            "1.0.0-rc.1", "1.0.0-rc.2", "1.0.0",
            "1.0.1", "1.1.0", "2.0.0", "10.0.0",
        ).map { checkNotNull(SemVer.parseOrNull(it)) }
        ascending.zipWithNext().forEach { (lower, higher) ->
            assertTrue(lower < higher, "$lower < $higher")
            assertTrue(higher > lower, "$higher > $lower")
        }
        assertEquals(0, checkNotNull(SemVer.parseOrNull("1.0.0+a")).compareTo(checkNotNull(SemVer.parseOrNull("1.0.0+b"))))
        assertEquals(0, checkNotNull(SemVer.parseOrNull("1.0.0-x")).compareTo(checkNotNull(SemVer.parseOrNull("1.0.0-x+b"))))
    }
}
