package ch.nokillswit.anubis

import ch.nokillswit.anubis.engine.Catalog
import ch.nokillswit.anubis.engine.Planner
import ch.nokillswit.anubis.model.PackId
import ch.nokillswit.anubis.toadie.DueWork
import ch.nokillswit.anubis.toadie.KtorToadie
import ch.nokillswit.anubis.toadie.ToadieException
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A report key that is not bound to a pack (Toadie's 403): what [DueWork] and [KtorToadie] make of it. */
class DueWorkTest {
    private val shared = FakeToadie.Entity(23, "service", "hammurabi", "https://github.com/liveweird/hammurabi")
    private val catalog = Catalog(
        listOf(
            pack("buildtime.v0", atMost("ci-durations", "jobs_over_alarm", 0.0)),
            pack("tests.v1", atLeast("coverage", "line_pct", 90.0)),
        ),
        listOf(FakeCheck.measuring("ci-durations"), FakeCheck.measuring("coverage")),
    )

    @Test
    fun `with skipUnbound a pack refused with 403 is skipped, no note, unless every pack is refused`() {
        val toadie = FakeToadie(
            boundCheckIds = setOf("buildtime.v0"),
            entities = listOf(shared),
            rules = mapOf("ADR-1" to FakeToadie.Rule("buildtime.v0", scope = setOf(23))),
        )
        val packIds = listOf(PackId("tests.v1"), PackId("buildtime.v0"))
        val skipping = DueWork.poll(toadie.client(), Planner(catalog), packIds, skipUnbound = true)
        assertEquals(listOf(PackId("tests.v1")), skipping.unbound)
        assertEquals(emptyList(), skipping.notes)
        assertEquals(listOf("hammurabi"), skipping.plan.repos.map { it.repo.name })

        // Without it the 403 is a note, as before, and nothing is skipped.
        val strict = DueWork.poll(toadie.client(), Planner(catalog), packIds)
        assertEquals(emptyList(), strict.unbound)
        assertEquals(1, strict.notes.size)
        assertTrue(strict.notes.single().startsWith("tests.v1: Toadie answered 403 for "), strict.notes.single())

        // Every pack refused: a wrong or revoked key, so each refusal stays a note.
        val none = FakeToadie(boundCheckIds = emptySet()).client()
        val all = DueWork.poll(none, Planner(catalog), packIds, skipUnbound = true)
        assertEquals(emptyList(), all.unbound)
        assertEquals(packIds.map { "$it: Toadie answered 403 for " }, all.notes.map { it.substringBefore("/integration") })

        // Only a 403 is skipped: a 401 is a note whatever the flag says.
        val wrongKey = KtorToadie(HttpClient(FakeToadie(key = "other", boundCheckIds = setOf("tests.v1")).engine), "k", FakeToadie.BASE)
        val unauthorised = DueWork.poll(wrongKey, Planner(catalog), packIds, skipUnbound = true)
        assertEquals(emptyList(), unauthorised.unbound)
        assertEquals(2, unauthorised.notes.size)
    }

    @Test
    fun `a refusal carries its HTTP status, and a failure with no answer carries none`() {
        fun status(code: HttpStatusCode) = assertFailsWith<ToadieException> {
            KtorToadie(HttpClient(MockEngine { respond("", code) }), "k", FakeToadie.BASE).due(PackId("buildtime.v0"))
        }.status
        assertEquals(403, status(HttpStatusCode.Forbidden))
        assertEquals(401, status(HttpStatusCode.Unauthorized))
        assertEquals(503, status(HttpStatusCode.ServiceUnavailable))
        val unreachable = KtorToadie(HttpClient(MockEngine { throw IOException("refused") }), "k", "http://localhost:1")
        assertNull(assertFailsWith<ToadieException> { unreachable.due(PackId("buildtime.v0")) }.status)
        val unreadable = KtorToadie(HttpClient(MockEngine { respond("[]", HttpStatusCode.OK) }), "k", FakeToadie.BASE)
        assertNull(assertFailsWith<ToadieException> { unreadable.due(PackId("buildtime.v0")) }.status)
    }
}
