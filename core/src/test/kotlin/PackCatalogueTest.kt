package ch.nokillswit.anubis

import ch.nokillswit.anubis.engine.Catalog
import ch.nokillswit.anubis.engine.CheckGuidance
import ch.nokillswit.anubis.engine.PackCatalogue
import ch.nokillswit.anubis.engine.refusing
import ch.nokillswit.anubis.github.GitHub
import ch.nokillswit.anubis.github.GitHubRepo
import ch.nokillswit.anubis.manifest.PackManifest
import ch.nokillswit.anubis.manifest.PackManifests
import ch.nokillswit.anubis.manifest.nameAndVersion
import ch.nokillswit.anubis.model.Bound
import ch.nokillswit.anubis.model.CheckId
import ch.nokillswit.anubis.model.PackId
import ch.nokillswit.anubis.model.PackStatus
import ch.nokillswit.anubis.model.Trait
import java.time.Clock
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The catalogue pages' source (M2-9b): a manifest's description, the pack versions of a name and what each check measures. */
class PackCatalogueTest {
    private val measures = mapOf(
        CheckId("coverage") to setOf("line_pct", "branch_pct"),
        CheckId("flakes") to setOf("count"),
    )

    private val checks = "  - id: coverage\n    appliesTo: [gradle, kotlin]\n    thresholds:\n" +
        "      - { measurement: line_pct, min: 90 }\n      - { measurement: branch_pct, ratchet: true }\n" +
        "  - id: flakes\n    thresholds:\n      - { measurement: count, max: 0 }\n"

    private fun manifest(
        id: String,
        status: String = "available",
        comment: String = "# $id: a sentence.\n#\n# A second paragraph.\n",
    ): PackManifest {
        val text = "${comment}id: $id\ndimension: tests\nstatus: $status\nchecks:\n${checks}changelog:\n" +
            "  - \"first (material)\"\n  - \"second (non-material)\"\n"
        val (name, version) = id.split(".")
        return PackManifests.parseManifest(text, "$name/$version/pack.yaml")
    }

    private val catalogue = PackCatalogue(
        listOf(manifest("tests.v2", "incubating"), manifest("docs.v1"), manifest("tests.v1", "deprecated"), manifest("tests.v10")),
        measures,
    )

    @Test
    fun `a manifest's description is its leading comment block as written, and a file without one has none`() {
        assertEquals("tests.v1: a sentence.\n\nA second paragraph.", manifest("tests.v1").description)
        assertEquals("", manifest("tests.v1", comment = "").description)
        assertEquals("only this", manifest("tests.v1", comment = "#only this\n\n# not this\n").description)
        assertEquals(listOf("first (material)", "second (non-material)"), manifest("tests.v1").changelog)
    }

    @Test
    fun `a byte order mark before the comment block does not hide the description`() {
        val bom = manifest("tests.v1", comment = "\uFEFF# tests.v1: a sentence.\n#\n# A second paragraph.\n")
        assertEquals("tests.v1: a sentence.\n\nA second paragraph.", bom.description)
    }

    @Test
    fun `a pack id's name and version are read from where its manifest sits`() {
        assertEquals("docs" to 1, PackId("docs.v1").nameAndVersion())
        assertEquals("a-b" to 12, PackId("a-b.v12").nameAndVersion())
        assertNull(PackId("docs").nameAndVersion())
        assertNull(PackId("docs.v01").nameAndVersion())
    }

    @Test
    fun `the entries are by name, then the newest version first, numbers read as numbers`() {
        assertEquals(listOf("docs.v1", "tests.v10", "tests.v2", "tests.v1"), catalogue.entries.map { it.id.value })
        assertEquals(listOf(true, true, false, false), catalogue.entries.map { it.newest })
        assertEquals(listOf("v1", "v10", "v2", "v1"), catalogue.entries.map { it.version })
        assertEquals(listOf("docs", "tests", "tests", "tests"), catalogue.entries.map { it.name })
    }

    @Test
    fun `an entry names the other versions of its name, newest first, with their status`() {
        val v2 = checkNotNull(catalogue.entry("tests.v2"))
        assertEquals(listOf("tests.v10", "tests.v1"), v2.versions.map { it.id.value })
        assertEquals(listOf("v10", "v1"), v2.versions.map { it.version })
        assertEquals(listOf(PackStatus.AVAILABLE, PackStatus.DEPRECATED), v2.versions.map { it.status })
        assertEquals(emptyList(), checkNotNull(catalogue.entry("docs.v1")).versions)
        assertEquals(PackStatus.INCUBATING, v2.status)
        assertEquals(PackStatus.DEPRECATED, checkNotNull(catalogue.entry("tests.v1")).status)
        assertNull(catalogue.entry("tests.v3"))
        assertNull(catalogue.entry("nope"))
    }

    @Test
    fun `an entry's checks carry what they measure, where they apply and the pack's thresholds on them`() {
        val entry = checkNotNull(catalogue.entry("docs.v1"))
        assertEquals("tests", entry.dimension)
        assertEquals("docs.v1: a sentence.\n\nA second paragraph.", entry.description)
        assertEquals(listOf("first (material)", "second (non-material)"), entry.changelog)
        val (coverage, flakes) = entry.checks
        assertEquals(CheckId("coverage"), coverage.id)
        assertEquals(listOf("branch_pct", "line_pct"), coverage.measures)
        assertEquals(listOf(Trait.GRADLE, Trait.KOTLIN), coverage.appliesTo)
        assertEquals(listOf(Bound.AtLeast(90.0), Bound.Ratchet), coverage.thresholds.map { it.bound })
        assertEquals(listOf("line_pct", "branch_pct"), coverage.thresholds.map { it.measurement.name })
        assertEquals(emptyList(), flakes.appliesTo)
        assertEquals(listOf(Bound.AtMost(0.0)), flakes.thresholds.map { it.bound })
    }

    @Test
    fun `an entry's check carries the guidance its source gives, and none when the source has none`() {
        val guided = PackCatalogue(listOf(manifest("docs.v1")), measures) { check -> "Text for $check.".takeIf { check.value == "flakes" } }
        val (coverage, flakes) = checkNotNull(guided.entry("docs.v1")).checks
        assertNull(coverage.guidance)
        assertEquals("Text for flakes.", flakes.guidance)
        assertTrue(checkNotNull(catalogue.entry("docs.v1")).checks.all { it.guidance == null })
    }

    @Test
    fun `the catalogue Anubis ships gives every check of every pack its text`() {
        val shipped = PackCatalogue.builtIn()
        assertTrue(shipped.entries.flatMap { it.checks }.all { it.guidance == CheckGuidance.of(it.id) && it.guidance != null })
    }

    @Test
    fun `a catalogue that lists a pack twice, a pack without a plain version or a check nobody knows is refused`() {
        assertFailsWith<IllegalArgumentException> { PackCatalogue(listOf(manifest("tests.v1"), manifest("tests.v1")), measures) }
        assertFailsWith<IllegalArgumentException> { PackCatalogue(listOf(manifest("tests.v01")), measures) }
        val refused = assertFailsWith<IllegalArgumentException> { PackCatalogue(listOf(manifest("tests.v1")), emptyMap()) }
        assertEquals("pack tests.v1 lists a check the catalogue does not know: coverage", refused.message)
    }

    @Test
    fun `the catalogue Anubis ships has every built-in pack, deprecated ones too, and each check's measurements`() {
        val shipped = PackCatalogue.builtIn()
        assertEquals(PackManifests.builtIn().map { it.id }.toSet(), shipped.entries.map { it.id }.toSet())
        assertEquals(
            listOf("buildtime.v2", "buildtime.v1", "buildtime.v0"),
            shipped.entries.filter { it.name == "buildtime" }.map { it.id.value },
        )
        assertTrue(checkNotNull(shipped.entry("buildtime.v2")).newest)
        assertFalse(checkNotNull(shipped.entry("buildtime.v1")).newest)
        assertFalse(checkNotNull(shipped.entry("buildtime.v0")).newest)
        val docs = checkNotNull(shipped.entry("docs.v1"))
        assertTrue(docs.description.startsWith("docs.v1 (DESIGN.md M2-6a)"), docs.description)
        assertTrue(docs.checks.all { it.measures.isNotEmpty() && it.thresholds.isNotEmpty() })
        assertTrue(checkNotNull(shipped.entry("deps.v1")).checks.any { it.appliesTo == listOf(Trait.GRADLE) })
    }

    @Test
    fun `what the checks measure is what the checks declare, without a client that could reach anything`() {
        val built = Catalog.checks(testClients(), Clock.systemUTC(),
        )
        assertEquals(built.associate { it.id to it.measures }, Catalog.measures())
        val refused = assertFailsWith<UnsupportedOperationException> { refusing<GitHub>().defaultBranch(GitHubRepo("acme", "widgets")) }
        assertEquals("GitHub.defaultBranch is not available here", refused.message)
    }
}
