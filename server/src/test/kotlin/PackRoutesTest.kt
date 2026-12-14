package ch.nokillswit.anubis.server

import ch.nokillswit.anubis.engine.PackCatalogue
import ch.nokillswit.anubis.manifest.PackManifests
import ch.nokillswit.anubis.model.CheckId
import ch.nokillswit.anubis.model.PackId
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.request.get
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PackRoutesTest {
    private val history = FakeHistory().apply {
        adopted = mapOf(
            PackId("buildtime.v0") to listOf("ADR-0002"),
            PackId("docs.v1") to listOf("ADR-0007", "ADR-0031"),
            PackId("ghost.v9") to listOf("ADR-0099"), // a pack this release does not ship: its page does not exist
        )
    }

    private suspend fun problem(response: HttpResponse): ProblemDetail {
        assertEquals("application/problem+json", response.contentType()?.withoutParameters().toString())
        return Json.decodeFromString(ProblemDetail.serializer(), response.bodyAsText())
    }

    private suspend fun ApplicationTestBuilder.client(catalogue: PackCatalogue = PackCatalogue.builtIn()): HttpClient {
        appOver(history, sources = ReportSources(catalogue))
        return signedInClient()
    }

    /** Three versions of a name in the three states a pack is in, over two checks. */
    private fun lifeCycle(): PackCatalogue {
        fun manifest(version: String, status: String, comment: String) = PackManifests.parseManifest(
            "$comment\nid: life.$version\ndimension: life\nstatus: $status\nchecks:\n  - id: alive\n    thresholds:\n" +
                "      - { measurement: beats, min: 50 }\nchangelog:\n  - \"$version: it lives (material)\"\n",
            "life/$version/pack.yaml",
        )
        return PackCatalogue(
            listOf(
                manifest("v1", "deprecated", "# Replaced by v2."),
                manifest("v2", "available", "# Stable.\n#\n# Adoptable."),
                manifest("v3", "incubating", ""),
            ),
            mapOf(CheckId("alive") to setOf("beats", "pulse")),
        )
    }

    @Test
    fun `the list is every pack version this release ships, newest first, each with the rules that adopted it`() = testApplication {
        val response = client().get("/api/v1/packs")

        assertEquals(HttpStatusCode.OK, response.status)
        val packs = response.body<PackListDto>().items
        assertEquals(
            listOf(
                "buildtime.v2", "buildtime.v1", "buildtime.v0", "complexity.v1", "conventions.v1", "deps.v2", "deps.v1", "docs.v3",
                "docs.v2", "docs.v1", "tests.v2", "tests.v1",
            ),
            packs.map { it.id },
        )
        assertEquals(
            PackSummaryDto("docs.v1", "docs", "v1", "docs", "AVAILABLE", false, listOf("ADR-0007", "ADR-0031")),
            packs.single { it.id == "docs.v1" },
        )
        assertEquals(listOf(true, false, false, true, true, true, false, true, false, false, true, false), packs.map { it.newest })
        assertEquals(
            listOf(
                emptyList(), emptyList(), listOf("ADR-0002"), emptyList(), emptyList(), emptyList(), emptyList(), emptyList(),
                emptyList(), listOf("ADR-0007", "ADR-0031"), emptyList(), emptyList(),
            ),
            packs.map { it.adoptedBy },
        )
        assertEquals(listOf("adoptions"), history.calls)
    }

    @Test
    fun `incubating, available and deprecated packs are all listed, with their statuses and which is the newest`() = testApplication {
        val packs = client(lifeCycle()).get("/api/v1/packs").body<PackListDto>().items

        assertEquals(listOf("life.v3", "life.v2", "life.v1"), packs.map { it.id })
        assertEquals(listOf("INCUBATING", "AVAILABLE", "DEPRECATED"), packs.map { it.status })
        assertEquals(listOf(true, false, false), packs.map { it.newest })
    }

    @Test
    fun `a pack page has its description, its checks with measurements, applicability and bounds, its changelog and other versions`() =
        testApplication {
            val pack = client().get("/api/v1/packs/deps.v1").body<PackDetailDto>()

            assertEquals(listOf("deps.v1"), listOf(pack.id))
            assertEquals("deps", pack.name)
            assertEquals("v1", pack.version)
            assertEquals("AVAILABLE", pack.status)
            assertFalse(pack.newest)
            assertTrue(pack.description.startsWith("deps.v1 ("), pack.description)
            assertFalse(pack.description.startsWith("#"))
            assertTrue(pack.changelog.isNotEmpty() && pack.changelog.all { it.endsWith("(material)") || it.endsWith("(non-material)") })
            assertEquals(emptyList(), pack.adoptedBy)
            assertEquals(listOf("deps.v2"), pack.versions.map { it.id })
            val gradle = pack.checks.single { it.appliesTo == listOf("gradle") }
            assertTrue(gradle.measures.isNotEmpty() && gradle.measures == gradle.measures.sorted())
            assertTrue(gradle.thresholds.all { it.measurement in gradle.measures })
            assertEquals(listOf("AT_MOST"), gradle.thresholds.map { it.kind }.distinct())
        }

    @Test
    fun `a check carries its how-to-comply text, and null when there is none`() = testApplication {
        val http = client()
        val times = http.get("/api/v1/packs/buildtime.v1").body<PackDetailDto>().checks.single { it.id == "ci-job-times" }
        val guidance = checkNotNull(times.guidance)
        assertTrue(guidance.startsWith("### What Anubis reads"), guidance)
        assertTrue("scripts/timings/budgets.json" in guidance, guidance)
        assertTrue(http.get("/api/v1/packs/docs.v2").body<PackDetailDto>().checks.all { it.guidance != null })
    }

    @Test
    fun `a check Anubis ships no text for has guidance null, which is on the wire`() = testApplication {
        val page = client(lifeCycle()).get("/api/v1/packs/life.v2")
        assertEquals(null, page.body<PackDetailDto>().checks.single().guidance)
        assertTrue(""""guidance":null""" in page.bodyAsText())
    }

    @Test
    fun `a ratchet's limit is null and a fixed bound's is the pack's`() = testApplication {
        val http = client()
        val conventions = http.get("/api/v1/packs/conventions.v1").body<PackDetailDto>()
        val docs = http.get("/api/v1/packs/docs.v1").body<PackDetailDto>()

        val ratchet = conventions.checks.flatMap { it.thresholds }.single { it.kind == "RATCHET" }
        assertEquals(PackThresholdDto(ratchet.measurement, "RATCHET", null), ratchet)
        assertEquals(
            listOf(PackThresholdDto("broken_refs", "AT_MOST", 0.0)),
            docs.checks.first { it.id == "doc-references" }.thresholds,
        )
        assertEquals(
            listOf(PackThresholdDto("always_loaded_bytes", "AT_MOST", 36000.0), PackThresholdDto("missing_imports", "AT_MOST", 0.0)),
            docs.checks.first { it.id == "always-loaded-docs" }.thresholds,
        )
        assertEquals(listOf("ADR-0007", "ADR-0031"), docs.adoptedBy)
    }

    @Test
    fun `an old version's page names the newer one, and a deprecated pack still has its page`() = testApplication {
        val http = client(lifeCycle())

        val old = http.get("/api/v1/packs/life.v1").body<PackDetailDto>()
        assertEquals("DEPRECATED", old.status)
        assertFalse(old.newest)
        assertEquals("Replaced by v2.", old.description)
        assertEquals(listOf("life.v3", "life.v2"), old.versions.map { it.id })
        assertEquals(listOf("INCUBATING", "AVAILABLE"), old.versions.map { it.status })
        assertEquals(listOf("v3", "v2"), old.versions.map { it.version })
        assertEquals(listOf("v1: it lives (material)"), old.changelog)
        assertEquals(listOf("beats", "pulse"), old.checks.single().measures)

        val newest = http.get("/api/v1/packs/life.v3").body<PackDetailDto>()
        assertEquals("INCUBATING", newest.status)
        assertTrue(newest.newest)
        assertEquals("", newest.description)
        assertEquals(emptyList(), newest.adoptedBy)

        assertEquals("Stable.\n\nAdoptable.", http.get("/api/v1/packs/life.v2").body<PackDetailDto>().description)
    }

    @Test
    fun `an id this release does not ship is a 404 problem, whatever it looks like, and the store is not asked`() = testApplication {
        val http = client()

        for (id in listOf("docs.v9", "docs", "ghost.v9", "NOPE!", "docs.v1%2F..", "%20")) {
            val response = http.get("/api/v1/packs/$id")
            assertEquals(HttpStatusCode.NotFound, response.status, id)
            assertEquals("Resource not found", problem(response).detail, id)
        }
        assertEquals(emptyList(), history.calls)
    }

    @Test
    fun `a store that cannot answer does not take the catalogue away, the pages are served with adoptedBy null`() = testApplication {
        history.failure = "the store at $FAKE_STORE_ADDRESS could not read the adoptions: password authentication failed"
        val http = client()

        val list = http.get("/api/v1/packs")
        assertEquals(HttpStatusCode.OK, list.status)
        assertFalse("jdbc" in list.bodyAsText() || "password" in list.bodyAsText())
        val packs = list.body<PackListDto>().items
        assertEquals(12, packs.size)
        assertTrue(packs.all { it.adoptedBy == null })
        assertTrue(""""adoptedBy":null""" in list.bodyAsText())

        val page = http.get("/api/v1/packs/docs.v1")
        assertEquals(HttpStatusCode.OK, page.status)
        val docs = page.body<PackDetailDto>()
        assertEquals(null, docs.adoptedBy)
        assertTrue(docs.checks.isNotEmpty() && docs.description.isNotEmpty())
        assertEquals(HttpStatusCode.NotFound, http.get("/api/v1/packs/docs.v9").status)
    }

    @Test
    fun `a store whose schema is older, which has no known pairs, is served the same way`() = testApplication {
        history.readFailure = "the store at $FAKE_STORE_ADDRESS could not read the adoptions: relation \"known_pairs\" does not exist"
        history.schema = 3
        val http = client()

        assertEquals(null, http.get("/api/v1/packs/docs.v1").body<PackDetailDto>().adoptedBy)
        assertTrue(http.get("/api/v1/packs").body<PackListDto>().items.all { it.adoptedBy == null })
    }
}
