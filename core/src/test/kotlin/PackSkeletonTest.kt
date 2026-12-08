package ch.nokillswit.anubis

import ch.nokillswit.anubis.manifest.ManifestException
import ch.nokillswit.anubis.manifest.PackManifests
import ch.nokillswit.anubis.manifest.PackSkeleton
import ch.nokillswit.anubis.model.Bound
import ch.nokillswit.anubis.model.CheckId
import ch.nokillswit.anubis.model.CheckOutcome
import ch.nokillswit.anubis.model.MeasurementRef
import ch.nokillswit.anubis.model.Pack
import ch.nokillswit.anubis.model.PackId
import ch.nokillswit.anubis.model.PackStatus
import ch.nokillswit.anubis.model.Threshold
import ch.nokillswit.anubis.model.Trait
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** `anubis new pack`'s text (M2-10, DESIGN.md §6.1): a new name's empty skeleton and a next version rendered from its parent. */
class PackSkeletonTest {
    private val checks = listOf(
        FakeCheck("b-check", setOf("y", "x")) { CheckOutcome(emptyList()) },
        FakeCheck("a-check") { CheckOutcome(emptyList()) },
    )

    private fun skeleton(id: String, vararg packs: Pack) = PackSkeleton.of(PackId(id), packs.toList(), checks)

    private fun refusal(id: String, vararg packs: Pack) =
        assertFailsWith<IllegalArgumentException> { skeleton(id, *packs) }.message

    private fun path(id: String) = checkNotNull(PackManifests.pathOf(PackId(id)))

    @Test
    fun `a new name gets a skeleton with no checks, which the manifest reader refuses by saying what it lacks`() {
        val fresh = skeleton("tests.v1")
        assertNull(fresh.from)
        assertEquals(
            """
            # tests.v1: say in a sentence or two what this pack decides, and why these bars (DESIGN.md §5.3, §6.1).
            # It starts incubating: it may change freely, and no ADR can adopt it yet (§5.5).
            id: tests.v1
            dimension: tests   # the quality dimension it belongs to: edit it when that is not the pack's name
            status: incubating
            # List the checks the pack runs. It needs at least one threshold, each on a measurement its check declares:
            #   - id: <check>
            #     appliesTo: [<trait>]          # optional: the traits a repo must all have (anubis facts shows them)
            #     thresholds:
            #       - { measurement: <name>, max: <number> }   # exactly one of min, max, ratchet: true
            # The checks Anubis has, and the measurements each declares:
            #   a-check: (none)
            #   b-check: x, y
            checks: []
            changelog:
              - "v1: initial (material)"
            """.trimIndent() + "\n",
            fresh.text,
        )
        val refused = assertFailsWith<ManifestException> { PackManifests.parse(fresh.text, path("tests.v1")) }
        assertEquals("tests/v1/pack.yaml: pack tests.v1 needs at least one check", refused.message)
    }

    @Test
    fun `a new name starts at any number, and its changelog says so`() {
        assertNull(skeleton("tests.v0").from)
        val seven = skeleton("tests.v7", pack("other.v1", atMost("c", "m", 1.0)))
        assertNull(seven.from)
        assertTrue(seven.text.endsWith("changelog:\n  - \"v7: initial (material)\"\n"))
    }

    @Test
    fun `a name that needs quotes is written quoted`() {
        assertTrue(skeleton("null.v1").text.contains("\nid: null.v1\ndimension: \"null\"   # the quality dimension"))
    }

    private val mixed = Pack(
        PackId("mix.v1"),
        "two words",
        PackStatus.AVAILABLE,
        listOf(CheckId("a"), CheckId("b"), CheckId("null"), CheckId("c")),
        listOf(
            Threshold(MeasurementRef(CheckId("a"), "m1"), Bound.AtLeast(90.0)),
            Threshold(MeasurementRef(CheckId("a"), "m2"), Bound.AtMost(12.5)),
            Threshold(MeasurementRef(CheckId("b"), "n"), Bound.Ratchet),
            Threshold(MeasurementRef(CheckId("c"), "k"), Bound.AtMost(0.0)),
        ),
        mapOf(CheckId("a") to setOf(Trait.GRADLE, Trait.NPM)),
    )

    @Test
    fun `a next version is rendered from the previous one and reads back as it, incubating`() {
        val next = skeleton("mix.v2", mixed)
        assertEquals(mixed.id, next.from)
        assertEquals(
            """
            # mix.v2: say in a sentence or two what this version decides, and what changed since mix.v1 (DESIGN.md §5.3).
            # It starts as mix.v1's checks, thresholds and appliesTo, incubating: it may change freely, and no ADR can adopt it yet (§5.5).
            id: mix.v2
            dimension: "two words"
            status: incubating
            checks:
              - id: a
                appliesTo: [gradle, npm]
                thresholds:
                  - { measurement: m1, min: 90 }
                  - { measurement: m2, max: 12.5 }
              - id: b
                thresholds:
                  - { measurement: n, ratchet: true }
              - id: "null"
                thresholds: []
              - id: c
                thresholds:
                  - { measurement: k, max: 0 }
            changelog:
              - "v2: <what changed since mix.v1> (material)"
            """.trimIndent() + "\n",
            next.text,
        )
        assertEquals(mixed.copy(id = PackId("mix.v2"), status = PackStatus.INCUBATING), PackManifests.parse(next.text, path("mix.v2")))
    }

    @Test
    fun `the next version of every pack Anubis ships reads back with the same checks, thresholds and appliesTo`() {
        val shipped = PackManifests.builtIn()
        val names = shipped.map { it.id.value.substringBeforeLast(".v") }.distinct()
        assertTrue(names.isNotEmpty())
        names.forEach { name ->
            val newest = shipped.filter { it.id.value.startsWith("$name.v") }.maxBy { it.id.value.substringAfterLast(".v").toInt() }
            val number = newest.id.value.substringAfterLast(".v").toInt() + 1
            val id = "$name.v$number"
            val next = skeleton(id, *shipped.toTypedArray())
            assertEquals(newest.id, next.from)
            val parsed = PackManifests.parse(next.text, path(id))
            assertEquals(
                newest.copy(id = PackId(id), status = PackStatus.INCUBATING),
                parsed,
                "the next version of $name",
            )
        }
    }

    @Test
    fun `only the next version of a name can be written, whatever order its packs come in`() {
        val packs = arrayOf(pack("p.v3", atMost("c", "m", 1.0)), pack("p.v1", atMost("c", "m", 1.0)), pack("p.v2", atMost("c", "m", 1.0)))
        assertEquals(PackId("p.v3"), skeleton("p.v4", *packs).from)
        assertEquals("pack p has v3 already: its next version is p.v4", refusal("p.v3", *packs))
        assertEquals("pack p has v3 already: its next version is p.v4", refusal("p.v5", *packs))
        assertEquals("pack p has v3 already: its next version is p.v4", refusal("p.v0", *packs))
    }

    @Test
    fun `a pack of another name or without a version does not count`() {
        val packs = arrayOf(pack("legacy", atMost("c", "m", 1.0)), pack("other.v4", atMost("c", "m", 1.0)))
        assertNull(skeleton("legacy.v1", *packs).from)
        assertNull(skeleton("tests.v1", *packs).from)
        assertEquals(PackId("other.v4"), skeleton("other.v5", *packs).from)
    }

    @Test
    fun `an id without a version, with a number that is no number or one with a leading zero, is refused`() {
        assertEquals(PackSkeleton.notVersioned("tests"), refusal("tests"))
        assertEquals(PackSkeleton.notVersioned("x.v99999999999"), refusal("x.v99999999999"))
        assertEquals(PackSkeleton.notVersioned("tests.v02"), refusal("tests.v02"), "a version is written without leading zeros")
        assertEquals(
            "'tests' is not a pack id with a version: a name, a dot, v and a number, like tests.v1",
            PackSkeleton.notVersioned("tests"),
        )
    }
}
