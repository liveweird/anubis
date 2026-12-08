package ch.nokillswit.anubis

import ch.nokillswit.anubis.engine.Catalog
import ch.nokillswit.anubis.engine.Planner
import ch.nokillswit.anubis.model.KnownPair
import ch.nokillswit.anubis.model.PackId
import ch.nokillswit.anubis.model.PairKey
import ch.nokillswit.anubis.toadie.DueWork
import ch.nokillswit.anubis.toadie.KtorToadie
import ch.nokillswit.anubis.toadie.Target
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
        assertEquals(listOf(PackId("buildtime.v0")), skipping.answered)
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
        assertEquals(emptyList(), unauthorised.answered)
        assertEquals(2, unauthorised.notes.size)
    }

    private val hammurabi = "https://github.com/liveweird/hammurabi"
    private val flow = "https://github.com/liveweird/flow"
    private val buildtime = PackId("buildtime.v0")
    private val tests = PackId("tests.v1")

    private fun known(rule: String, entity: Long, repo: String, pack: PackId = buildtime) = KnownPair(PairKey(rule, pack, entity), repo)

    private fun dueHammurabi(vararg boundTo: String) = DueWork.poll(
        FakeToadie(
            boundCheckIds = boundTo.toSet(),
            entities = listOf(shared),
            rules = mapOf("ADR-1" to FakeToadie.Rule("buildtime.v0", scope = setOf(23))),
        ).client(),
        Planner(catalog),
        listOf(buildtime, tests),
        skipUnbound = true,
    )

    @Test
    fun `what 6_8 returned is what a run remembers`() {
        val work = dueHammurabi("buildtime.v0", "tests.v1")
        assertEquals(listOf(known("ADR-1", 23, hammurabi)), work.pairs())
        assertEquals(listOf(buildtime, tests), work.answered)
    }

    @Test
    fun `known pairs of the answered packs join the plan beside the due ones, each pair once`() {
        val work = dueHammurabi("buildtime.v0", "tests.v1")
        val added = work.withKnown(
            Planner(catalog),
            listOf(
                // Due already, under its repository or under another: one record, so not added again.
                known("ADR-1", 23, hammurabi),
                known("ADR-1", 23, "https://github.com/liveweird/moved"),
                // Another rule on the repo that is due, another repo with another pack, and a second pack on the repo that is due.
                known("ADR-2", 23, hammurabi),
                known("ADR-3", 27, flow, tests),
                known("ADR-3", 23, hammurabi, tests),
                // A pack nobody asked about is left alone.
                known("ADR-4", 40, flow, PackId("missing.v1")),
            ),
        )
        assertEquals(3, added.added)
        assertEquals(emptyList(), added.notes)
        assertEquals(
            listOf("hammurabi" to listOf("buildtime.v0", "tests.v1"), "flow" to listOf("tests.v1")),
            added.work.plan.repos.map { it.repo.name to it.packs.map { p -> p.id.value } },
        )
        assertEquals(
            mapOf(
                (hammurabi to buildtime) to listOf(Target("ADR-1", 23), Target("ADR-2", 23)),
                (hammurabi to tests) to listOf(Target("ADR-3", 23)),
                (flow to tests) to listOf(Target("ADR-3", 27)),
            ),
            added.work.targets,
        )
        assertEquals(work.answered, added.work.answered)
        assertEquals(work.notes, added.work.notes)
        // The work it grew from is as it was.
        assertEquals(mapOf((hammurabi to buildtime) to listOf(Target("ADR-1", 23))), work.targets)
        assertEquals(1, work.plan.repos.size)
    }

    @Test
    fun `the known pairs of a pack nobody got an answer for are left alone`() {
        // The key is bound to buildtime.v0 only: tests.v1 is skipped, so its pairs are neither assessed nor reported.
        val work = dueHammurabi("buildtime.v0")
        assertEquals(listOf(tests), work.unbound)
        val added = work.withKnown(Planner(catalog), listOf(known("ADR-3", 27, flow, tests), known("ADR-2", 30, flow)))
        assertEquals(1, added.added)
        assertEquals(listOf("hammurabi", "flow"), added.work.plan.repos.map { it.repo.name })
        assertEquals(listOf(tests), added.work.unbound)
        assertEquals(listOf(Target("ADR-2", 30)), added.work.targets[flow to buildtime])
    }

    @Test
    fun `no more than the most repos a run takes get their known pairs, the first met, the rest held back`() {
        val one = "https://github.com/liveweird/one"
        val two = "https://github.com/liveweird/two"
        val added = dueHammurabi("buildtime.v0", "tests.v1").withKnown(
            Planner(catalog),
            listOf(
                known("ADR-2", 30, flow),
                known("ADR-2", 31, one),
                // A repo that is in already takes more pairs, and one that cannot be assessed is a note, never held back.
                known("ADR-3", 32, flow),
                known("ADR-2", 33, "http://insecure.example.com/x/y"),
                known("ADR-2", 34, two),
                known("ADR-2", 35, two),
                // The due repo counts like any other: the most is the repos of the pairs added.
                known("ADR-2", 36, hammurabi),
            ),
            maxRepos = 2,
        )
        assertEquals(3, added.added)
        assertEquals(3, added.heldBack)
        assertEquals(1, added.notes.size)
        assertEquals(listOf("hammurabi", "flow", "one"), added.work.plan.repos.map { it.repo.name })
        assertEquals(listOf(Target("ADR-1", 23)), added.work.targets[hammurabi to buildtime])
        assertEquals(listOf(Target("ADR-2", 30), Target("ADR-3", 32)), added.work.targets[flow to buildtime])
        assertEquals(listOf(Target("ADR-2", 31)), added.work.targets[one to buildtime])
        // Left to itself the work takes 16 repos, the constant with its reason.
        assertEquals(16, DueWork.MAX_KNOWN_REPOS)
        assertEquals(0, dueHammurabi("buildtime.v0").withKnown(Planner(catalog), emptyList()).heldBack)
    }

    @Test
    fun `a known pair whose repository cannot be assessed is a note, and the others still join`() {
        val added = dueHammurabi("buildtime.v0", "tests.v1").withKnown(
            Planner(catalog),
            listOf(
                known("ADR-5", 51, "http://insecure.example.com/x/y"),
                known("ADR-6", 52, "https://github.com/someone/hammurabi"),
                known("ADR-7", 53, "https://github.com/liveweird/flow"),
                // A namesake of a repo that joined only a moment ago is refused too.
                known("ADR-8", 54, "https://github.com/other/flow"),
            ),
        )
        assertEquals(1, added.added)
        assertEquals(
            listOf(
                "ADR-5 buildtime.v0 entity 51, a known pair, has the repository 'http://insecure.example.com/x/y', which is not an " +
                    "https address of a repo, so it cannot be assessed",
                "ADR-6 buildtime.v0 entity 52, a known pair, has the repository https://github.com/someone/hammurabi, named hammurabi " +
                    "like $hammurabi, which this run assesses already, so it cannot be assessed",
                "ADR-8 buildtime.v0 entity 54, a known pair, has the repository https://github.com/other/flow, named flow " +
                    "like $flow, which this run assesses already, so it cannot be assessed",
            ),
            added.notes,
        )
        assertEquals(listOf("hammurabi", "flow"), added.work.plan.repos.map { it.repo.name })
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
