package ch.nokillswit.anubis

import ch.nokillswit.anubis.checks.ImageGap
import ch.nokillswit.anubis.checks.Lookup
import ch.nokillswit.anubis.registry.HubImage
import ch.nokillswit.anubis.registry.RegistryException
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** How far behind a repository's newest tag a used tag is, over a Docker Hub held in a map. */
class ImageGapTest {
    private val day = 86_400L
    private val start = Instant.parse("2026-06-01T00:00:00Z")
    private val node = HubImage("library", "node")
    private val temurin = HubImage("library", "eclipse-temurin")

    private fun pushed(vararg tags: Pair<String, Long?>): Map<String, Instant?> =
        tags.associate { (tag, days) -> tag to days?.let { start.plusSeconds(it * day) } }

    @Test
    fun `the gap is to the later-pushed of the newest tag overall and the newest of the line, a new major counted by the newest overall`() {
        val used = "24.22.3-alpine"
        val tags = pushed(
            used to 0, "24.24.0-alpine" to 30, "26.15.0-alpine" to 10, "24-alpine" to 31, "latest" to 40,
            "26.15.0" to 99, "24.22.3.1-alpine" to 99,
        )
        val registry = FakeImageRegistry(mapOf(node to tags))
        // The line was rebuilt after the higher line's newest: its push dates the gap, and a new major is still above.
        assertEquals(
            Lookup.Behind("24.24.0-alpine", 30 * day, major = true, newerMajor = "26.15.0-alpine"),
            ImageGap(registry).lookup(node, used),
        )
        val later = FakeImageRegistry(mapOf(node to tags + pushed("26.15.0-alpine" to 50)))
        assertEquals(Lookup.Behind("26.15.0-alpine", 50 * day, major = true), ImageGap(later).lookup(node, used))
        val sameLine = FakeImageRegistry(mapOf(node to pushed(used to 0, "24.24.0-alpine" to 30, "24.23.0-alpine" to 20)))
        assertEquals(Lookup.Behind("24.24.0-alpine", 30 * day, major = false), ImageGap(sameLine).lookup(node, used))
    }

    @Test
    fun `a Temurin line that is still rebuilt dates the gap, as the plan's example does`() {
        val registry = FakeImageRegistry(
            mapOf(
                temurin to pushed(
                    "21.0.13_9-jdk-noble" to 170, "21.0.13.1_2-jdk-noble" to 184, "26.0.2.1_1-jdk-noble" to 100,
                    "21.0.12_8-jdk-noble" to 90,
                ),
            ),
        )
        val gap = ImageGap(registry).lookup(temurin, "21.0.13_9-jdk-noble")
        assertEquals(Lookup.Behind("21.0.13.1_2-jdk-noble", 14 * day, major = true, newerMajor = "26.0.2.1_1-jdk-noble"), gap)
    }

    @Test
    fun `a tag that is the newest, or only has tags it stands for above it, is current, and a gap is never negative`() {
        val registry = FakeImageRegistry(
            mapOf(node to pushed("26.15.0-alpine" to 0, "24.24.0-alpine" to 5, "24-alpine" to 6, "26-alpine" to -3)),
        )
        assertEquals(Lookup.Current, ImageGap(registry).lookup(node, "26.15.0-alpine"))
        // 24-alpine stands for 24.24.0-alpine, so only the next line is above it, and it was pushed before: no days behind.
        assertEquals(Lookup.Behind("26.15.0-alpine", 0, major = true), ImageGap(registry).lookup(node, "24-alpine"))
    }

    @Test
    fun `what cannot be placed is unresolved, with the reason`() {
        val registry = FakeImageRegistry(
            mapOf(
                node to pushed("24.22.3-alpine" to 0, "26.15.0-alpine" to 9, "24.24.0-alpine" to null, "latest" to 1),
                HubImage("library", "paged") to pushed("1.0" to 0, "2.0" to 1),
            ),
            incomplete = setOf(HubImage("library", "paged")),
        )
        val gap = ImageGap(registry)
        assertEquals(Lookup.Unresolved("the tag latest names no version this check can order"), gap.lookup(node, "latest"))
        val ghost = gap.lookup(HubImage("library", "ghost"), "1.0")
        assertEquals(Lookup.Unresolved("Docker Hub has no public repository library/ghost"), ghost)
        assertEquals(
            Lookup.Unresolved("Docker Hub lists the tags of library/paged over more than one page"),
            gap.lookup(HubImage("library", "paged"), "1.0"),
        )
        assertEquals(Lookup.Unresolved("Docker Hub lists no tag 24.0.0-alpine of library/node"), gap.lookup(node, "24.0.0-alpine"))
        // The newest of the line is listed with no push date.
        assertEquals(Lookup.Unresolved("Docker Hub has no push date for library/node:24.24.0-alpine"), gap.lookup(node, "24.22.3-alpine"))
        // The used tag, and the newest overall, have none.
        val used = FakeImageRegistry(mapOf(node to pushed("1.0" to null, "2.0" to 1)))
        assertEquals(Lookup.Unresolved("Docker Hub has no push date for library/node:1.0"), ImageGap(used).lookup(node, "1.0"))
        val newest = FakeImageRegistry(mapOf(node to pushed("1.0" to 1, "3.0" to null, "1.1" to 2)))
        assertEquals(Lookup.Unresolved("Docker Hub has no push date for library/node:3.0"), ImageGap(newest).lookup(node, "1.0"))
    }

    @Test
    fun `a list over the bound is one image's loss, and a failing registry is the check's`() {
        val registry = FakeImageRegistry(mapOf(node to pushed("1.0" to 0)), overBound = setOf(node), failing = setOf(temurin))
        assertEquals(Lookup.Unresolved("the answer is over the 4 MiB bound"), ImageGap(registry).lookup(node, "1.0"))
        assertFailsWith<RegistryException> { ImageGap(registry).lookup(temurin, "21") }
    }

    @Test
    fun `once the used tag has no push date, no other date is asked for`() {
        val registry = FakeImageRegistry(mapOf(node to pushed("1.0" to null, "2.0" to 1, "1.1" to 2)))
        assertEquals(Lookup.Unresolved("Docker Hub has no push date for library/node:1.0"), ImageGap(registry).lookup(node, "1.0"))
        assertEquals(listOf("tags library/node", "pushedAt library/node:1.0"), registry.asked)
        // Nor after the newest tag has none: the one of the line is not asked.
        val newest = FakeImageRegistry(mapOf(node to pushed("1.0" to 0, "3.0" to null, "1.1" to 2)))
        ImageGap(newest).lookup(node, "1.0")
        assertEquals(listOf("tags library/node", "pushedAt library/node:1.0", "pushedAt library/node:3.0"), newest.asked)
    }
}
