package ch.nokillswit.anubis

import ch.nokillswit.anubis.registry.ImageTag
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What a Docker tag says about its version, and which tags of a list are above a used one (DESIGN.md M2-3b). */
class ImageTagTest {
    private fun tag(raw: String): ImageTag = assertNotNull(ImageTag.parse(raw), raw)

    private fun newer(used: String, vararg available: String) = ImageTag.newerThan(tag(used), available.toList())

    @Test
    fun `a tag that names a version is orderable, one that names none is not`() {
        listOf(
            "24", "24-alpine", "24.22.3-alpine", "v1.2.3", "21.0.13_9-jdk-noble", "21.0.13.1_2", "18.4-alpine3.24", "3.13.2",
            "8.5-jdk17", "27.0.0-rc.1", "1.0.0-beta.2", "25-slim-trixie",
        ).forEach { assertNotNull(ImageTag.parse(it), it) }
        listOf(
            "latest", "lts-alpine", "alpine", "8u472-b08-jdk", "", "24.", ".24", "1..2", "1.2.3-", "24-", "1_", "1_a", "-1",
            "1.2.3+build", "1.2.3@sha256", "a".repeat(65), "1".repeat(65), "99999999999999999999.1", "1_99999999999999999999",
            "1.2.3-é", "1.2.3 alpine",
        ).forEach { assertNull(ImageTag.parse(it), it) }
        assertNotNull(ImageTag.parse("1.".repeat(31) + "1"))
    }

    @Test
    fun `tags are ordered by their numbers, then their stage, then their build, and a build comes after the numbers`() {
        assertTrue(tag("21.0.13.1_2") > tag("21.0.13_9"))
        assertTrue(tag("21.0.13_9") > tag("21.0.13_8"))
        assertTrue(tag("21.0.13_10") > tag("21.0.13_9"))
        assertTrue(tag("21.0.13_9") > tag("21.0.13"))
        assertTrue(tag("24.24.0-alpine") > tag("24.22.3-alpine"))
        assertTrue(tag("26") > tag("24.99"))
        assertTrue(tag("1.0.0") > tag("1.0.0-rc.1"))
        assertTrue(tag("1.0.0-rc.2") > tag("1.0.0-rc.1"))
        assertEquals(0, tag("19").compareTo(tag("19.0")))
        assertEquals(26, tag("26.15.0-alpine").major)
        assertEquals("21.0.13_9-jdk-noble", "${tag("21.0.13_9-jdk-noble")}")
    }

    @Test
    fun `only tags of the same flavour, prefix and numbering compete, and a pre-release competes with a pre-release only`() {
        val used = tag("24.22.3-alpine")
        assertTrue(tag("26.15.0-alpine").competesWith(used))
        assertTrue(tag("26.15.0-ALPINE").competesWith(used))
        assertFalse(tag("26.15.0-slim").competesWith(used))
        assertFalse(tag("26.15.0").competesWith(used))
        assertFalse(tag("v26.15.0-alpine").competesWith(used))
        assertFalse(tag("20040616-alpine").competesWith(used))
        assertFalse(tag("26.0.0-rc.1").competesWith(tag("24.22.3")))
        assertTrue(tag("26.0.0-rc.2").competesWith(tag("26.0.0-rc.1")))
    }

    @Test
    fun `the tags above a used one are the newest overall and the newest of its own line`() {
        val above = newer(
            "24.22.3-alpine",
            "24.22.3-alpine", "24.22.1-alpine", "24.24.0-alpine", "24.23.0-alpine", "26.15.0-alpine", "26.14.0-alpine",
            "26-alpine", "24-alpine", "latest", "lts-alpine", "26.15.0", "26.16.0-slim", "27.0.0-rc.1-alpine", "26.20.0-alpine3.24",
        )!!
        assertEquals("26.15.0-alpine", above.newest.raw)
        assertEquals("24.24.0-alpine", above.inLine?.raw)
    }

    @Test
    fun `a Temurin tag is compared by its build, and its line is its first number`() {
        val above = newer(
            "21.0.13_9-jdk-noble",
            "21.0.12_8-jdk-noble", "21.0.13_9-jdk-noble", "21.0.13.1_2-jdk-noble", "26.0.2.1_1-jdk-noble", "27.0.1.1_4-jdk",
            "21.0.13.1_2-jdk", "21-jdk-noble", "8u472-b08-jdk",
        )!!
        assertEquals("26.0.2.1_1-jdk-noble", above.newest.raw)
        assertEquals("21.0.13.1_2-jdk-noble", above.inLine?.raw)
    }

    @Test
    fun `a tag with no build stands for the longer tags that begin with its numbers, so they are not above it`() {
        assertNull(newer("24-alpine", "24-alpine", "24.24.0-alpine", "24.0-alpine", "24.1_3-alpine", "23-alpine", "latest"))
        assertNull(newer("24.22.3-alpine", "24.22.3.1-alpine", "24.22.3-alpine", "24.22.2-alpine"))
        assertNull(newer("24-alpine", "24_3-alpine"))
        // A tag with a build stands for nothing: the next build is above it.
        assertEquals("21.0.13_10", newer("21.0.13_9", "21.0.13_10")?.newest?.raw)
        // A floating tag is below the next line, and its own line's longer tags do not count.
        val above = newer("24-alpine", "24.24.0-alpine", "26-alpine", "26.15.0-alpine")!!
        assertEquals("26.15.0-alpine", above.newest.raw)
        assertNull(above.inLine)
    }

    @Test
    fun `of equal versions the more specific tag is taken, then the later by its text, whatever the order of the list`() {
        assertEquals("19.0-alpine", newer("18.6-alpine", "19-alpine", "19.0-alpine")?.newest?.raw)
        assertEquals("19.0-alpine", newer("18.6-alpine", "19.0-alpine", "19-alpine")?.newest?.raw)
        assertEquals("19.0.0-alpine", newer("18.6-alpine", "19.0-alpine", "19.0.0-alpine", "19-alpine")?.newest?.raw)
        assertEquals("19.0_1-alpine", newer("18.6-alpine", "19.0-alpine", "19.0_1-alpine")?.newest?.raw)
        assertEquals("19.0_0-alpine", newer("18.6-alpine", "19.0-alpine", "19.0_0-alpine")?.newest?.raw)
        assertEquals("19.0_0-alpine", newer("18.6-alpine", "19.0_0-alpine", "19.0-alpine")?.newest?.raw)
        assertEquals("19.0-alpine", newer("18.6-alpine", "19.0-ALPINE", "19.0-alpine")?.newest?.raw)
        assertEquals("19.0-alpine", newer("18.6-alpine", "19.0-alpine", "19.0-ALPINE")?.newest?.raw)
    }

    @Test
    fun `nothing above a used tag is null, and a pre-release is measured against pre-releases`() {
        assertNull(newer("26.15.0-alpine", "26.15.0-alpine", "24.24.0-alpine", "latest"))
        assertNull(newer("26.15.0-alpine"))
        assertEquals("27.0.0-rc.2", newer("27.0.0-rc.1", "27.0.0-rc.2", "26.99.0")?.newest?.raw)
        // Its own release is above it.
        assertEquals("27.0.0", newer("27.0.0-rc.1", "27.0.0-rc.2", "27.0.0")?.newest?.raw)
    }
}
