package ch.nokillswit.anubis

import ch.nokillswit.anubis.engine.Catalog
import ch.nokillswit.anubis.engine.PlanException
import ch.nokillswit.anubis.engine.Planner
import ch.nokillswit.anubis.model.CheckId
import ch.nokillswit.anubis.model.PackId
import ch.nokillswit.anubis.model.RepoRef
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class PlannerTest {
    private val coverage = FakeCheck.measuring("coverage", "line_pct" to 95.0)
    private val flakes = FakeCheck.measuring("flakes", "flake_pct" to 1.0)
    private val tests = pack("tests.v1", atLeast("coverage", "line_pct", 90.0), atMost("flakes", "flake_pct", 2.0))
    private val strict = pack("strict.v1", atLeast("coverage", "line_pct", 99.0))
    private val catalog = Catalog(listOf(tests, strict), listOf(coverage, flakes))
    private val planner = Planner(catalog)
    private val a = RepoRef.of("/src/a")
    private val b = RepoRef.of("/src/b")

    private fun refused(block: () -> Unit): String = assertFailsWith<PlanException> { block() }.message.orEmpty()

    @Test
    fun `every repo gets every pack, and each check runs once even when two packs share it`() {
        val plan = planner.plan(listOf(a, b), listOf(PackId("tests.v1"), PackId("strict.v1")))
        assertEquals(listOf(a, b), plan.repos.map { it.repo })
        plan.repos.forEach { repoPlan ->
            assertEquals(listOf(tests, strict), repoPlan.packs)
            assertEquals(listOf(CheckId("coverage"), CheckId("flakes")), repoPlan.checks.map { it.id })
        }
    }

    @Test
    fun `a plan needs repos and packs, each named once`() {
        assertEquals("name at least one repo", refused { planner.plan(emptyList(), listOf(PackId("tests.v1"))) })
        assertEquals("name at least one pack", refused { planner.plan(listOf(a), emptyList()) })
        assertEquals("repo /src/a is named twice", refused { planner.plan(listOf(a, RepoRef.of("/src/a/")), listOf(PackId("tests.v1"))) })
        assertEquals(
            "two repos are both called a; reports could not tell them apart",
            refused { planner.plan(listOf(a, RepoRef.of("https://github.com/x/a")), listOf(PackId("tests.v1"))) },
        )
        assertEquals("pack tests.v1 is named twice", refused { planner.plan(listOf(a), listOf(PackId("tests.v1"), PackId("tests.v1"))) })
    }

    @Test
    fun `an unknown pack is refused with the list of known ones`() {
        assertEquals("unknown pack docs.v1; known: strict.v1, tests.v1", refused { planner.plan(listOf(a), listOf(PackId("docs.v1"))) })
        assertEquals("unknown pack docs.v1; known: none", refused { Planner(Catalog.BUILT_IN).plan(listOf(a), listOf(PackId("docs.v1"))) })
    }

    @Test
    fun `the catalog refuses duplicates and packs whose checks it does not have`() {
        val refusedCatalog = { block: () -> Unit -> assertFailsWith<IllegalArgumentException> { block() }.message.orEmpty() }
        assertEquals("the catalog lists a pack id twice", refusedCatalog { Catalog(listOf(tests, tests), listOf(coverage, flakes)) })
        assertEquals("the catalog lists a check id twice", refusedCatalog { Catalog(emptyList(), listOf(coverage, coverage)) })
        assertEquals(
            "pack tests.v1 lists checks the catalog does not have: flakes",
            refusedCatalog { Catalog(listOf(tests), listOf(coverage)) },
        )
        assertTrue(Catalog.BUILT_IN.packs.isEmpty())
    }
}
