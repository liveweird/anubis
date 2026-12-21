package ch.nokillswit.anubis

import ch.nokillswit.anubis.engine.Catalog
import ch.nokillswit.anubis.engine.Evaluator
import ch.nokillswit.anubis.engine.Planner
import ch.nokillswit.anubis.model.CheckId
import ch.nokillswit.anubis.model.CheckOutcome
import ch.nokillswit.anubis.model.CheckResult
import ch.nokillswit.anubis.model.PackId
import ch.nokillswit.anubis.model.PairKey
import ch.nokillswit.anubis.model.RepoRef
import ch.nokillswit.anubis.model.Run
import ch.nokillswit.anubis.model.RunId
import ch.nokillswit.anubis.model.Trait
import ch.nokillswit.anubis.model.Verdict
import ch.nokillswit.anubis.toadie.DueEntity
import ch.nokillswit.anubis.toadie.DueItem
import ch.nokillswit.anubis.toadie.DueWork
import ch.nokillswit.anubis.toadie.EntityRef
import ch.nokillswit.anubis.toadie.EvidenceLinks
import ch.nokillswit.anubis.toadie.KtorToadie
import ch.nokillswit.anubis.toadie.ReportSummary
import ch.nokillswit.anubis.toadie.ResultRow
import ch.nokillswit.anubis.toadie.RowOutcome
import ch.nokillswit.anubis.toadie.RowStatus
import ch.nokillswit.anubis.toadie.Target
import ch.nokillswit.anubis.toadie.Toadie
import ch.nokillswit.anubis.toadie.ToadieException
import ch.nokillswit.anubis.toadie.ToadieReport
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.okhttp.OkHttpConfig
import io.ktor.client.plugins.HttpRedirect
import io.ktor.client.plugins.pluginOrNull
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import java.io.IOException
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ToadieTest {
    private val payments = FakeToadie.Entity(311, "service", "payments-api", "https://github.com/acme/payments-api")
    private val fixtureToadie = FakeToadie(
        boundCheckIds = setOf("archunit-constructor-injection"),
        entities = listOf(payments),
        rules = mapOf("ADR-0042" to FakeToadie.Rule("archunit-constructor-injection", scope = setOf(311))),
    )
    private val fixtureRow = ResultRow(
        rule = "ADR-0042",
        checkId = PackId("archunit-constructor-injection"),
        entity = EntityRef.ByRepository("https://github.com/acme/payments-api"),
        verdict = Verdict.FAIL,
        checkedAt = Instant.ofEpochMilli(1_795_900_000_000L),
        evidenceUrl = "https://ci.example.com/runs/991",
        message = "3 classes use field injection",
    )

    private fun json(text: String) = Json.parseToJsonElement(text)

    @Test
    fun `the client produces the results-request fixture and reads the results-response fixture`() {
        val outcomes = fixtureToadie.client().report(RunId("gha-acme-payments-api-991"), listOf(fixtureRow))
        assertEquals(json(fixture("results-request.json")), json(fixtureToadie.bodies.single()))
        assertEquals(listOf(RowOutcome(0, RowStatus.ACCEPTED, null)), outcomes)
        // The fake's own answer has the fixture's shape, so the rest of these tests talk to a faithful Toadie.
        val raw = runBlocking {
            HttpClient(fixtureToadie.engine).post("${FakeToadie.BASE}/integration/conformance/v1/results") {
                headers.append("Authorization", "Bearer report-key")
                setBody(fixture("results-request.json").replace("gha-acme-payments-api-991", "another-run"))
            }.bodyAsText()
        }
        assertEquals(json(fixture("results-response.json")), json(raw))
    }

    @Test
    fun `the client reads the due fixture and asks with the key, the check id and the limit`() {
        fixtureToadie.dueAnswers["archunit-constructor-injection"] = fixture("due.json")
        val items = fixtureToadie.client().due(PackId("archunit-constructor-injection"), 50)
        assertEquals(
            listOf(DueItem("ADR-0042", DueEntity(311, "service", "payments-api", "https://github.com/acme/payments-api"), "STALE")),
            items,
        )
        val request = fixtureToadie.engine.requestHistory.single()
        assertEquals("checkId=archunit-constructor-injection&limit=50", request.url.encodedQuery)
        assertEquals("Bearer report-key", request.headers["Authorization"])
        assertEquals("application/json", request.headers["Accept"])
    }

    @Test
    fun `every row status of 6-9 comes back, and is handled as the runner must`() {
        val toadie = FakeToadie(
            // Unbound: only such a key is told UNKNOWN_RULE (T-CR-13).
            boundCheckIds = null,
            entities = listOf(
                FakeToadie.Entity(1, "service", "a", "https://github.com/x/a"),
                FakeToadie.Entity(2, "service", "b", "https://github.com/x/shared"),
                FakeToadie.Entity(3, "library", "b-lib", "https://github.com/x/shared"),
                FakeToadie.Entity(4, "service", "outside", null),
                FakeToadie.Entity(5, "service", "manual", null),
            ),
            rules = mapOf(
                "ADR-1" to FakeToadie.Rule("buildtime.v0", scope = setOf(1, 2, 3, 5), manual = setOf(5)),
                "ADR-2" to FakeToadie.Rule("buildtime.v0", scope = setOf(1), active = false),
            ),
        )
        val at = Instant.ofEpochMilli(1_795_900_000_000L)
        fun row(rule: String, entity: EntityRef, verdict: Verdict = Verdict.PASS, message: String? = null, checkedAt: Instant = at) =
            ResultRow(rule, PackId("buildtime.v0"), entity, verdict, checkedAt, message = message)
        val rows = listOf(
            row("ADR-1", EntityRef.ById(1)),
            row("ADR-9", EntityRef.ById(1)),
            row("ADR-2", EntityRef.ById(1)),
            row("ADR-1", EntityRef.ById(99)),
            row("ADR-1", EntityRef.ByRepository("https://github.com/x/shared")),
            row("ADR-1", EntityRef.ById(4)),
            row("ADR-1", EntityRef.ById(5)),
            row("ADR-1", EntityRef.ById(2), message = "two\nlines"),
            row("ADR-1", EntityRef.ById(2), checkedAt = at.minusSeconds(31L * 24 * 3600)),
        )
        val outcomes = toadie.client().report(RunId("run-1"), rows)
        assertEquals(
            listOf(
                RowStatus.ACCEPTED, RowStatus.UNKNOWN_RULE, RowStatus.RULE_NOT_ACTIVE, RowStatus.UNKNOWN_ENTITY,
                RowStatus.AMBIGUOUS_ENTITY, RowStatus.NOT_IN_SCOPE, RowStatus.MODE_MISMATCH, RowStatus.INVALID, RowStatus.INVALID,
            ),
            outcomes.map { it.status },
        )
        assertNull(outcomes[0].detail)
        assertEquals("No rule with that key has been pushed.", outcomes[1].detail)
        assertEquals(RowStatus.DUPLICATE, toadie.client().report(RunId("run-1"), rows.take(1)).single().status)
        assertEquals(RowStatus.ACCEPTED, toadie.client().report(RunId("run-2"), rows.take(1)).single().status)
        assertEquals(
            listOf(RowStatus.Handling.STORED, RowStatus.Handling.SKIPPED, RowStatus.Handling.REFUSED),
            listOf(RowStatus.DUPLICATE, RowStatus.MODE_MISMATCH, RowStatus.INVALID).map { it.handling },
        )
        assertEquals(RowStatus.UNRECOGNISED, RowStatus.of("A_NEWER_STATUS"))
        assertEquals(RowStatus.UNRECOGNISED, RowStatus.of("UNRECOGNISED"))
        assertEquals(RowStatus.Handling.REFUSED, RowStatus.UNRECOGNISED.handling)
    }

    @Test
    fun `a foreign check id is a 403 before the row-count 400, and an unreadable body is a 400`() {
        fun post(body: String): HttpResponse = runBlocking {
            HttpClient(fixtureToadie.engine).post("${FakeToadie.BASE}/integration/conformance/v1/results") {
                headers.append("Authorization", "Bearer report-key")
                setBody(body)
            }
        }
        fun rows(n: Int, checkId: String) = (1..n).joinToString(",") { """{"rule":"ADR-0042","checkId":"$checkId"}""" }
        val tooMany = rows(201, "archunit-constructor-injection")
        assertEquals(403, post("""{"runId":"r","results":[$tooMany,${rows(1, "other")}]}""").status.value)
        assertEquals(400, post("""{"runId":"r","results":[${rows(201, "archunit-constructor-injection")}]}""").status.value)
        assertEquals(400, post("""{"runId":"r","results":[]}""").status.value)
        assertEquals(400, post("{").status.value)
        assertEquals(400, post("""{"results":[]}""").status.value)
        val noCheckId = runBlocking {
            HttpClient(fixtureToadie.engine).get("${FakeToadie.BASE}/integration/conformance/v1/due") {
                headers.append("Authorization", "Bearer report-key")
            }
        }
        assertEquals(400, noCheckId.status.value)
    }

    @Test
    fun `refusals read like Toadie's reference runner, and never echo the key`() {
        fun refusal(status: HttpStatusCode, body: String = "", headers: Map<String, String> = emptyMap()): String {
            val engine = MockEngine { respond(body, status, headersOf(*headers.map { (k, v) -> k to listOf(v) }.toTypedArray())) }
            val toadie = KtorToadie(HttpClient(engine), "secret-key", FakeToadie.BASE)
            return assertFailsWith<ToadieException> { toadie.due(PackId("buildtime.v0")) }.message.orEmpty()
        }
        val due = "/integration/conformance/v1/due"
        assertEquals(
            "Toadie answered 401 for $due (the key is missing, unknown or revoked): The key is unknown.",
            refusal(HttpStatusCode.Unauthorized, """{"title":"Unauthorized","detail":"The key is unknown."}"""),
        )
        assertEquals(
            "Toadie answered 403 for $due (the key is not a report key, or not bound to this check id)",
            refusal(HttpStatusCode.Forbidden, "not json"),
        )
        assertEquals(
            "Toadie answered 404 for $due (the URL is wrong, or conformance is not enabled)",
            refusal(HttpStatusCode.NotFound, """{"detail":42}"""),
        )
        assertEquals(
            "Toadie answered 400 for $due (the request was malformed)",
            refusal(HttpStatusCode.BadRequest, """{"detail":" \u0007 "}"""),
        )
        assertEquals("Toadie answered 413 for $due (the request is too large)", refusal(HttpStatusCode.PayloadTooLarge, "[]"))
        assertEquals(
            "Toadie answered 429 for $due (Retry-After: 30 seconds)",
            refusal(HttpStatusCode.TooManyRequests, headers = mapOf("Retry-After" to "30")),
        )
        assertEquals("Toadie answered 503 for $due", refusal(HttpStatusCode.ServiceUnavailable, headers = mapOf("Retry-After" to "soon")))
        assertEquals("Toadie answered 500 for $due: Boom.", refusal(HttpStatusCode.InternalServerError, """{"detail":"Boom.\u0000"}"""))
        assertEquals("x".repeat(300), KtorToadie.problemDetail("""{"detail":"${"x".repeat(400)}"}"""))
        assertNull(KtorToadie.problemDetail("""{"detail":{"text":"nested"}}"""))
        assertNull(KtorToadie.problemDetail("""{"detail":null}"""))
        assertEquals("Caf  at 5", KtorToadie.problemDetail("""{"detail":"Café … at 5"}"""))
        assertNull(KtorToadie.problemDetail(""))
        assertNull(KtorToadie.problemDetail("""{"title":"Bad Request"}"""))
    }

    @Test
    fun `an answer off the contract, or no answer at all, is a ToadieException`() {
        fun toadie(body: String) = KtorToadie(HttpClient(MockEngine { respond(body, HttpStatusCode.OK) }), "k", FakeToadie.BASE)
        val row = fixtureRow
        assertEquals(
            "Toadie's answer to /integration/conformance/v1/due could not be read (JsonDecodingException)",
            assertFailsWith<ToadieException> { toadie("""{"items":[{"rule":1}]}""").due(PackId("buildtime.v0")) }.message,
        )
        val mismatch = "Toadie's answer does not match the request (2 outcome(s) for 2 row(s), or out of order); " +
            "the rows may be stored all the same"
        assertEquals(
            mismatch.replace("2 outcome(s) for 2", "2 outcome(s) for 1"),
            assertFailsWith<ToadieException> {
                toadie("""{"results":[{"index":0,"status":"ACCEPTED"},{"index":1,"status":"ACCEPTED"}]}""").report(RunId("r"), listOf(row))
            }.message,
        )
        assertEquals(
            mismatch,
            assertFailsWith<ToadieException> {
                val swapped = toadie("""{"results":[{"index":1,"status":"ACCEPTED"},{"index":0,"status":"ACCEPTED"}]}""")
                swapped.report(RunId("r"), listOf(row, row))
            }.message,
        )
        val unreachable = KtorToadie(HttpClient(MockEngine { throw IOException("refused") }), "k", "http://localhost:1")
        assertEquals(
            "Toadie at http://localhost:1 could not be reached (IOException)",
            assertFailsWith<ToadieException> { unreachable.report(RunId("r"), listOf(row)) }.message,
        )
        assertFailsWith<IllegalArgumentException> { toadie("{}").due(PackId("buildtime.v0"), 0) }
        assertFailsWith<IllegalArgumentException> { toadie("{}").due(PackId("buildtime.v0"), 201) }
        assertFailsWith<IllegalArgumentException> { toadie("{}").report(RunId("r"), emptyList()) }
        assertFailsWith<IllegalArgumentException> { toadie("{}").report(RunId("r"), List(201) { row }) }
    }

    @Test
    fun `an answer one byte over the bound is a ToadieException naming the host and the bound, never the body, one at it is read`() {
        fun toadie(body: String, status: HttpStatusCode = HttpStatusCode.OK) = KtorToadie(
            HttpClient(MockEngine { respond(body, status) }), "secret-key", FakeToadie.BASE, maxAnswerBytes = 64, maxProblemBytes = 32,
        )
        val due = """{"items":[]}"""
        assertEquals(emptyList(), toadie(due + " ".repeat(64 - due.length)).due(PackId("buildtime.v0")))
        val tooLong = due + " ".repeat(64 - due.length + 1) + "SECRET"
        assertEquals(
            "Toadie at toadie.test sent an answer over the 64 bytes bound",
            assertFailsWith<ToadieException> { toadie(tooLong).due(PackId("buildtime.v0")) }.message,
        )
        assertEquals(
            "Toadie at toadie.test sent an answer over the 64 bytes bound; the rows may be stored all the same",
            assertFailsWith<ToadieException> { toadie(tooLong).report(RunId("r"), listOf(fixtureRow)) }.message,
        )
    }

    @Test
    fun `an error body over its bound keeps the status and says so, without the detail`() {
        fun refusal(body: String) = assertFailsWith<ToadieException> {
            KtorToadie(
                HttpClient(MockEngine { respond(body, HttpStatusCode.Unauthorized) }), "secret-key", FakeToadie.BASE,
                maxAnswerBytes = 1024, maxProblemBytes = 64,
            ).due(PackId("buildtime.v0"))
        }.message
        val due = "/integration/conformance/v1/due"
        val problem = """{"detail":"Nope."}"""
        assertEquals(
            "Toadie answered 401 for $due (the key is missing, unknown or revoked): Nope.",
            refusal(problem + " ".repeat(64 - problem.length)),
        )
        assertEquals(
            "Toadie answered 401 for $due (the key is missing, unknown or revoked); " +
                "Toadie at toadie.test sent an answer over the 64 bytes bound",
            refusal(problem + " ".repeat(64 - problem.length + 1)),
        )
    }

    @Test
    fun `the production client follows no redirect, so the key never leaves the Toadie URL`() {
        assertNotNull(KtorToadie.connect("http://localhost:8081", "k"))
        assertNotNull(KtorToadie.connect("http://toadie-app:8081", "k"))
        assertFailsWith<IllegalArgumentException> { KtorToadie.connect("http://toadie.example.com", "k") }
        val client = KtorToadie.httpClient()
        assertNull(client.pluginOrNull(HttpRedirect))
        val okHttp = assertNotNull((client.engine.config as OkHttpConfig).preconfigured)
        assertFalse(okHttp.followRedirects)
        assertFalse(okHttp.retryOnConnectionFailure)
        client.close()
    }

    private val shared = FakeToadie.Entity(23, "service", "hammurabi", "https://github.com/liveweird/hammurabi")
    private val pack = pack("buildtime.v0", atMost("ci-durations", "jobs_over_alarm", 0.0))
    private val other = pack("tests.v1", atLeast("coverage", "line_pct", 90.0))
    private val catalog = Catalog(listOf(pack, other), listOf(FakeCheck.measuring("ci-durations"), FakeCheck.measuring("coverage")))

    @Test
    fun `due work becomes a plan per repo, with every rule a result is due to`() {
        val toadie = FakeToadie(
            boundCheckIds = setOf("buildtime.v0", "tests.v1"),
            entities = listOf(
                shared,
                FakeToadie.Entity(24, "library", "hammurabi-lib", "https://github.com/liveweird/hammurabi"),
                FakeToadie.Entity(25, "service", "no-repo", null),
                FakeToadie.Entity(26, "service", "odd-repo", "https://github.com/"),
                FakeToadie.Entity(27, "service", "flow", "https://github.com/liveweird/flow"),
                FakeToadie.Entity(28, "service", "local", "/Users/someone/.config"),
                FakeToadie.Entity(29, "service", "ssh", "git@github.com:liveweird/ssh.git"),
                FakeToadie.Entity(30, "service", "fork", "https://github.com/someone/hammurabi"),
            ),
            rules = mapOf(
                "ADR-1" to FakeToadie.Rule("buildtime.v0", scope = setOf(23, 24, 25, 26, 28, 29, 30)),
                "ADR-2" to FakeToadie.Rule("buildtime.v0", scope = setOf(23)),
                "ADR-3" to FakeToadie.Rule("tests.v1", scope = setOf(27)),
            ),
        )
        val work = DueWork.poll(toadie.client(), Planner(catalog), listOf(PackId("buildtime.v0"), PackId("tests.v1")))
        assertEquals(
            listOf("hammurabi" to listOf("buildtime.v0"), "flow" to listOf("tests.v1")),
            work.plan.repos.map { it.repo.name to it.packs.map { p -> p.id.value } },
        )
        assertEquals(
            mapOf(
                ("https://github.com/liveweird/hammurabi" to PackId("buildtime.v0")) to
                    listOf(Target("ADR-1", 23), Target("ADR-1", 24), Target("ADR-2", 23)),
                ("https://github.com/liveweird/flow" to PackId("tests.v1")) to listOf(Target("ADR-3", 27)),
            ),
            work.targets,
        )
        assertEquals(
            listOf(
                "ADR-1: service:no-repo (id 25) has no repository, so it cannot be assessed",
                "ADR-1: service:odd-repo (id 26) has the repository 'https://github.com/', which is not an https address of a repo, " +
                    "so it cannot be assessed",
                "ADR-1: service:local (id 28) has the repository '/Users/someone/.config', which is not an https address of a repo, " +
                    "so it cannot be assessed",
                "ADR-1: service:ssh (id 29) has the repository 'git@github.com:liveweird/ssh.git', which is not an https address " +
                    "of a repo, so it cannot be assessed",
                "ADR-1: service:fork (id 30) has the repository https://github.com/someone/hammurabi, named hammurabi like " +
                    "https://github.com/liveweird/hammurabi, which is due too, so it cannot be assessed",
            ),
            work.notes,
        )
    }

    @Test
    fun `a pack Toadie refuses to answer for is a note, and the other packs still run`() {
        val toadie = FakeToadie(
            boundCheckIds = setOf("buildtime.v0"),
            entities = listOf(shared),
            rules = mapOf("ADR-1" to FakeToadie.Rule("buildtime.v0", scope = setOf(23))),
        )
        val work = DueWork.poll(toadie.client(), Planner(catalog), listOf(PackId("tests.v1"), PackId("buildtime.v0")), limit = 1)
        assertEquals(listOf("hammurabi"), work.plan.repos.map { it.repo.name })
        assertEquals(
            listOf(
                "tests.v1: Toadie answered 403 for /integration/conformance/v1/due (the key is not a report key, or not bound to " +
                    "this check id): The key is not bound to this check id.",
                "buildtime.v0: 1 items, the most one poll returns; the rest are due next time",
            ),
            work.notes,
        )
    }

    @Test
    fun `a duplicate due item is reported once, and nothing due is an empty plan`() {
        val toadie = FakeToadie(boundCheckIds = setOf("buildtime.v0"))
        val entity = """{"id":23,"blueprint":"service","identifier":"hammurabi","repository":"https://github.com/liveweird/hammurabi"}"""
        toadie.dueAnswers["buildtime.v0"] =
            """{"items":[{"rule":"ADR-1","entity":$entity,"reason":"STALE"},{"rule":"ADR-1","entity":$entity,"reason":"RECHECK"}]}"""
        val work = DueWork.poll(toadie.client(), Planner(catalog), listOf(PackId("buildtime.v0")))
        assertEquals(listOf(Target("ADR-1", 23)), work.targets.values.single())
        val empty = FakeToadie(boundCheckIds = setOf("buildtime.v0")).client()
        val nothing = DueWork.poll(empty, Planner(catalog), listOf(PackId("buildtime.v0")))
        assertTrue(nothing.plan.repos.isEmpty())
    }

    /** The summary without the pairs it tells (their own tests look at them): what the tests of the rows' content compare. */
    private fun ReportSummary.withoutPairs() = copy(tried = emptyList(), accepted = emptyList(), gone = emptyList())

    private fun runOf(vararg results: Pair<String, Verdict>): Run {
        val repo = RepoRef.of("https://github.com/liveweird/hammurabi")
        val packResults = results.map { (packId, verdict) ->
            val check = CheckResult(
                CheckId("ci-durations"),
                when (verdict) {
                    Verdict.PASS -> CheckOutcome(listOf(measurement("jobs_over_alarm", 0.0)))
                    Verdict.FAIL -> CheckOutcome(listOf(measurement("jobs_over_alarm", 2.0)))
                    Verdict.ERROR -> CheckOutcome.failed("GitHub answered 503\tfor /repos/x")
                    Verdict.NOT_APPLICABLE -> error("a result that does not apply has no check result")
                },
                1,
            )
            Evaluator.evaluate(repo, pack, listOf(check)).copy(pack = PackId(packId))
        }
        val at = Instant.ofEpochMilli(1_795_900_000_000L)
        return Run(RunId("anubis-run-1"), "0.4.0", at, at, packResults)
    }

    @Test
    fun `a run is reported as one row per rule and entity, under the run's id, and the summary says what went wrong`() {
        val toadie = FakeToadie(
            // Unbound: only such a key is told UNKNOWN_RULE (T-CR-13).
            boundCheckIds = null,
            entities = listOf(shared, FakeToadie.Entity(24, "library", "hammurabi-lib", "https://github.com/liveweird/hammurabi")),
            rules = mapOf(
                "ADR-1" to FakeToadie.Rule("buildtime.v0", scope = setOf(23)),
                "ADR-2" to FakeToadie.Rule("buildtime.v0", scope = setOf(23, 24), manual = setOf(24)),
            ),
        )
        val key = "https://github.com/liveweird/hammurabi" to PackId("buildtime.v0")
        val targets = mapOf(key to listOf(Target("ADR-1", 23), Target("ADR-2", 24), Target("ADR-9", 23)))
        val summary = ToadieReport.report(toadie.client(), runOf("buildtime.v0" to Verdict.FAIL), targets)
        assertEquals(1, summary.stored)
        assertEquals(
            listOf(
                "ADR-2 buildtime.v0 entity 24: skipped, MODE_MISMATCH (The entity's mode or check id differs.)",
                "ADR-9 buildtime.v0 entity 23: refused, UNKNOWN_RULE (No rule with that key has been pushed.)",
            ),
            summary.lines,
        )
        assertTrue(summary.failed)
        // Only the pair Toadie stored a row for is accepted; a mode mismatch is tried, and an unknown rule says the pair is gone.
        assertEquals(listOf(PairKey("ADR-1", PackId("buildtime.v0"), 23)), summary.accepted)
        assertEquals(listOf(PairKey("ADR-1", PackId("buildtime.v0"), 23), PairKey("ADR-2", PackId("buildtime.v0"), 24)), summary.tried)
        assertEquals(listOf(PairKey("ADR-9", PackId("buildtime.v0"), 23)), summary.gone)
        val sent = Json.parseToJsonElement(toadie.bodies.single()).toString()
        val first = """{"rule":"ADR-1","checkId":"buildtime.v0","entity":{"id":23},"verdict":"FAIL","checkedAt":1795900000000,""" +
            """"message":"score 0 · 1 of 1 thresholds break: ci-durations.jobs_over_alarm"}"""
        assertTrue(sent.startsWith("""{"runId":"anubis-run-1","results":[$first"""), sent)

        val clean = ToadieReport.report(toadie.client(), runOf("buildtime.v0" to Verdict.PASS), mapOf(key to listOf(Target("ADR-1", 23))))
        val pair = listOf(PairKey("ADR-1", PackId("buildtime.v0"), 23))
        assertEquals(ReportSummary(1, emptyList(), null, tried = pair, accepted = pair), clean)
        val unrelated = ToadieReport.report(toadie.client(), runOf("tests.v1" to Verdict.PASS), mapOf(key to listOf(Target("ADR-1", 23))))
        assertEquals(ReportSummary(0, emptyList(), null), unrelated)
    }

    @Test
    fun `rows go in batches of 200, and a refused request stops the reporting`() {
        val calls = mutableListOf<Int>()
        val toadie = object : Toadie {
            override fun due(checkId: PackId, limit: Int) = emptyList<DueItem>()

            override fun report(runId: RunId, rows: List<ResultRow>): List<RowOutcome> {
                calls += rows.size
                if (calls.size == 2) throw ToadieException("Toadie answered 403 for /results")
                return rows.indices.map { RowOutcome(it, RowStatus.DUPLICATE, null) }
            }
        }
        val key = "https://github.com/liveweird/hammurabi" to PackId("buildtime.v0")
        val targets = mapOf(key to List(450) { Target("ADR-$it", 23) })
        val summary = ToadieReport.report(toadie, runOf("buildtime.v0" to Verdict.PASS), targets)
        assertEquals(listOf(200, 200), calls)
        val accepted = List(200) { PairKey("ADR-$it", PackId("buildtime.v0"), 23) }
        assertEquals(
            // The 250 rows of the request that failed are neither tried nor accepted nor gone.
            ReportSummary(
                200,
                listOf("250 row(s) not reported: Toadie answered 403 for /results"),
                "250 row(s) not reported: Toadie answered 403 for /results",
                tried = accepted,
                accepted = accepted,
            ),
            summary,
        )
    }

    @Test
    fun `the message is the score and what decided the verdict, one line of at most 500 characters`() {
        val run = runOf("buildtime.v0" to Verdict.PASS, "buildtime.v0" to Verdict.ERROR)
        assertEquals("score 100 · all 1 thresholds hold", ToadieReport.message(run.results[0]))
        assertEquals(
            "score 0 · 1 of 1 thresholds not measured: ci-durations.jobs_over_alarm (GitHub answered 503 for /repos/x)",
            ToadieReport.message(run.results[1]),
        )
        val quietFirst = run.results[1].copy(checks = run.results[0].checks + run.results[1].checks)
        assertEquals(ToadieReport.message(run.results[1]), ToadieReport.message(quietFirst))
        val noError = run.results[1].copy(checks = emptyList())
        assertEquals("score 0 · 1 of 1 thresholds not measured: ci-durations.jobs_over_alarm", ToadieReport.message(noError))
        val longError = run.results[1].checks.single().copy(outcome = CheckOutcome.failed("x".repeat(600)))
        val long = run.results[1].copy(checks = listOf(longError))
        val message = ToadieReport.message(long)
        assertEquals(500, message.length)
        assertTrue(message.endsWith("x…"))
        // An error that was not made plain where it was built (one the store gives back) is made plain here, format characters too.
        val raw = CheckOutcome(emptyList(), error = "one\u2028two\u2029three\u202Efour\u200Bfive")
        val separated = run.results[1].copy(checks = listOf(longError.copy(outcome = raw)))
        assertTrue(ToadieReport.message(separated).endsWith("(one two three four five)"))
        // A cut never leaves half a surrogate pair.
        val head = ToadieReport.message(noError).length + 2
        val emoji = longError.copy(outcome = CheckOutcome.failed("x".repeat(498 - head) + "\uD83D\uDE00".repeat(10)))
        val cut = ToadieReport.message(run.results[1].copy(checks = listOf(emoji)))
        assertEquals(499, cut.length)
        assertTrue(cut.endsWith("x…"), cut)
    }

    @Test
    fun `the message tells the score's change since the last kept result, and says nothing without one`() {
        val passing = runOf("buildtime.v0" to Verdict.PASS).results.single()
        assertEquals(100, passing.score)
        assertEquals("score 100 (\u22123 since last) · all 1 thresholds hold", ToadieReport.message(passing, previous = 103))
        assertEquals("score 100 (+3 since last) · all 1 thresholds hold", ToadieReport.message(passing, previous = 97))
        assertEquals("score 100 (no change since last) · all 1 thresholds hold", ToadieReport.message(passing, previous = 100))
        assertEquals("score 100 · all 1 thresholds hold", ToadieReport.message(passing, previous = null))
        // No score, no change: a NOT_APPLICABLE result is told without one whatever the history says.
        val none = Evaluator.evaluate(hammurabi, e2ePack, emptyList(), noReact)
        assertEquals(null, none.score)
        assertEquals("no threshold applies · not applicable: e2e (needs react)", ToadieReport.message(none, previous = 80))
        // The 500-character cut still holds with the change in the message.
        val failed = runOf("buildtime.v0" to Verdict.ERROR).results.single()
        val longError = failed.checks.single().copy(outcome = CheckOutcome.failed("x".repeat(600)))
        val long = ToadieReport.message(failed.copy(checks = listOf(longError)), previous = 5)
        assertEquals(500, long.length)
        assertTrue(long.startsWith("score 0 (\u22125 since last) · "), long)
    }

    @Test
    fun `a report puts each result's change in its rows, by repo and pack, and a result without a predecessor has none`() {
        val toadie = FakeToadie(
            boundCheckIds = setOf("buildtime.v0", "tests.v1"),
            entities = listOf(shared),
            rules = mapOf(
                "ADR-1" to FakeToadie.Rule("buildtime.v0", scope = setOf(23)),
                "ADR-2" to FakeToadie.Rule("tests.v1", scope = setOf(23)),
            ),
        )
        val address = "https://github.com/liveweird/hammurabi"
        val targets = mapOf(
            address to PackId("buildtime.v0") to listOf(Target("ADR-1", 23)),
            address to PackId("tests.v1") to listOf(Target("ADR-2", 23)),
        )
        val run = runOf("buildtime.v0" to Verdict.PASS, "tests.v1" to Verdict.PASS)
        val previous = mapOf(
            address to PackId("buildtime.v0") to 90,
            "https://github.com/liveweird/other" to PackId("tests.v1") to 50,
        )
        assertEquals(ReportSummary(2, emptyList(), null), ToadieReport.report(toadie.client(), run, targets, previous).withoutPairs())
        val sent = Json.parseToJsonElement(toadie.bodies.single()).toString()
        assertTrue(""""message":"score 100 (+10 since last) · all 1 thresholds hold"""" in sent, sent)
        assertTrue(""""message":"score 100 · all 1 thresholds hold"""" in sent, sent)
    }

    private val hammurabi = RepoRef.of("https://github.com/liveweird/hammurabi")
    private val e2ePack = pack("web.v1", atLeast("e2e", "pass_pct", 100.0), appliesTo = mapOf("e2e" to setOf(Trait.REACT)))
    private val partlyPack = pack(
        "buildtime.v0",
        atMost("ci-durations", "jobs_over_alarm", 0.0),
        atLeast("e2e", "pass_pct", 100.0),
        appliesTo = mapOf("e2e" to setOf(Trait.REACT)),
    )
    private val noReact = mapOf(CheckId("e2e") to "needs react")
    private val noJobs = CheckResult(CheckId("ci-durations"), CheckOutcome(listOf(measurement("jobs_over_alarm", 0.0))), 1)

    @Test
    fun `a result that does not apply gets a NOT_APPLICABLE row with the reason, a partly applicable one keeps its verdict`() {
        val toadie = FakeToadie(
            boundCheckIds = setOf("buildtime.v0", "web.v1"),
            entities = listOf(shared),
            rules = mapOf(
                "ADR-1" to FakeToadie.Rule("buildtime.v0", scope = setOf(23)),
                "ADR-2" to FakeToadie.Rule("web.v1", scope = setOf(23)),
                "ADR-3" to FakeToadie.Rule("web.v1", scope = setOf(23)),
            ),
        )
        val results = listOf(
            Evaluator.evaluate(hammurabi, e2ePack, emptyList(), noReact),
            Evaluator.evaluate(hammurabi, partlyPack, listOf(noJobs), noReact),
        )
        val at = Instant.ofEpochMilli(1_795_900_000_000L)
        val run = Run(RunId("anubis-run-1"), "0.7.0", at, at, results)
        val targets = mapOf(
            hammurabi.address to PackId("web.v1") to listOf(Target("ADR-2", 23), Target("ADR-3", 23)),
            hammurabi.address to PackId("buildtime.v0") to listOf(Target("ADR-1", 23)),
        )
        val summary = ToadieReport.report(toadie.client(), run, targets)
        assertEquals(ReportSummary(3, emptyList(), null), summary.withoutPairs())
        val sent = Json.parseToJsonElement(toadie.bodies.single()).toString()
        val notApplicable = """"checkId":"web.v1","entity":{"id":23},"verdict":"NOT_APPLICABLE","checkedAt":1795900000000,""" +
            """"message":"no threshold applies · not applicable: e2e (needs react)"}"""
        assertEquals(2, Regex(Regex.escape(notApplicable)).findAll(sent).count(), sent)
        assertTrue("evidenceUrl" !in sent, sent)
        val partly = """"checkId":"buildtime.v0","entity":{"id":23},"verdict":"PASS","checkedAt":1795900000000,""" +
            """"message":"score 100 · all 1 thresholds hold · not applicable: e2e (needs react)"}"""
        assertTrue(partly in sent, sent)
        val unrelated = ToadieReport.report(toadie.client(), Run(RunId("r"), "0.7.0", at, at, results.take(1)), emptyMap())
        assertEquals(ReportSummary(0, emptyList(), null), unrelated)
    }

    @Test
    fun `with links a row carries the evidence link of its result, but never a result that does not apply`() {
        val toadie = FakeToadie(
            boundCheckIds = setOf("buildtime.v0", "web.v1"),
            entities = listOf(shared),
            rules = mapOf(
                "ADR-1" to FakeToadie.Rule("buildtime.v0", scope = setOf(23)),
                "ADR-2" to FakeToadie.Rule("web.v1", scope = setOf(23)),
            ),
        )
        val results = listOf(
            Evaluator.evaluate(hammurabi, e2ePack, emptyList(), noReact),
            Evaluator.evaluate(hammurabi, partlyPack, listOf(noJobs), noReact),
        )
        val at = Instant.ofEpochMilli(1_795_900_000_000L)
        val run = Run(RunId("anubis-20261207T100000Z-ab12cd"), "0.17.0", at, at, results)
        val targets = mapOf(
            hammurabi.address to PackId("web.v1") to listOf(Target("ADR-2", 23)),
            hammurabi.address to PackId("buildtime.v0") to listOf(Target("ADR-1", 23)),
        )
        val links = EvidenceLinks("https://anubis.localhost:8491")
        // FakeToadie judges the link as Toadie does: a row it would find INVALID would be refused here.
        assertEquals(ReportSummary(2, emptyList(), null), ToadieReport.report(toadie.client(), run, targets, links = links).withoutPairs())
        val sent = Json.parseToJsonElement(toadie.bodies.single()).toString()
        val link = "https://anubis.localhost:8491/runs/anubis-20261207T100000Z-ab12cd#hammurabi/buildtime.v0"
        assertEquals(1, Regex("evidenceUrl").findAll(sent).count(), sent)
        assertTrue(""""verdict":"PASS","checkedAt":1795900000000,"evidenceUrl":"$link","message":""" in sent, sent)

        val without = FakeToadie(
            boundCheckIds = setOf("buildtime.v0"),
            entities = listOf(shared),
            rules = mapOf("ADR-1" to FakeToadie.Rule("buildtime.v0", scope = setOf(23))),
        )
        ToadieReport.report(without.client(), run, targets)
        assertTrue("evidenceUrl" !in without.bodies.single(), without.bodies.single())
    }

    @Test
    fun `the fake judges an evidence link as Toadie does, so a link Toadie would refuse makes the row INVALID`() {
        val toadie = FakeToadie(
            boundCheckIds = setOf("archunit-constructor-injection"),
            entities = listOf(payments),
            rules = mapOf("ADR-0042" to FakeToadie.Rule("archunit-constructor-injection", scope = setOf(311))),
        )
        fun status(url: String?) =
            toadie.client().report(RunId("run-${url.hashCode()}"), listOf(fixtureRow.copy(evidenceUrl = url))).single().status
        assertEquals(RowStatus.ACCEPTED, status("https://anubis.localhost:8491/runs/r#a/b.v1"))
        assertEquals(RowStatus.ACCEPTED, status(null))
        listOf(
            "http://anubis.localhost/runs/r",
            "https://user@anubis.localhost/runs/r",
            "https://@anubis.localhost/runs/r",
            "https://anubis.localhost:65536/runs/r",
            "https://anubis.localhost/runs/r s",
            "https://anubis.l\u00f6calhost/runs/r",
            "https:///runs/r",
            "/runs/r",
            "https://anubis.localhost/${"r".repeat(2000)}",
        ).forEach { assertEquals(RowStatus.INVALID, status(it), it) }
    }

    @Test
    fun `the client produces the not-applicable fixture, and Toadie answers it with the results-response fixture`() {
        val row = fixtureRow.copy(verdict = Verdict.NOT_APPLICABLE, evidenceUrl = null, message = "The check does not apply: no web module")
        val outcomes = fixtureToadie.client().report(RunId("gha-acme-payments-api-991"), listOf(row))
        assertEquals(json(fixture("results-request-not-applicable.json")), json(fixtureToadie.bodies.single()))
        assertEquals(listOf(RowOutcome(0, RowStatus.ACCEPTED, null)), outcomes)
        val raw = runBlocking {
            HttpClient(fixtureToadie.engine).post("${FakeToadie.BASE}/integration/conformance/v1/results") {
                headers.append("Authorization", "Bearer report-key")
                setBody(fixture("results-request-not-applicable.json").replace("gha-acme-payments-api-991", "another-run"))
            }.bodyAsText()
        }
        assertEquals(json(fixture("results-response.json")), json(raw))
    }

    @Test
    fun `the message of a partly applicable pack names the checks that were skipped and counts only the thresholds that applied`() {
        val partly = Evaluator.evaluate(hammurabi, partlyPack, listOf(noJobs), noReact)
        assertEquals("score 100 · all 1 thresholds hold · not applicable: e2e (needs react)", ToadieReport.message(partly))
        val none = Evaluator.evaluate(hammurabi, e2ePack, emptyList(), noReact)
        assertEquals("no threshold applies · not applicable: e2e (needs react)", ToadieReport.message(none))
    }
}
