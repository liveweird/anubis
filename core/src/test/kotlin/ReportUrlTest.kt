package ch.nokillswit.anubis

import ch.nokillswit.anubis.engine.Evaluator
import ch.nokillswit.anubis.model.CheckId
import ch.nokillswit.anubis.model.CheckOutcome
import ch.nokillswit.anubis.model.CheckResult
import ch.nokillswit.anubis.model.PackId
import ch.nokillswit.anubis.model.RepoRef
import ch.nokillswit.anubis.model.RunId
import ch.nokillswit.anubis.model.Verdict
import ch.nokillswit.anubis.toadie.EntityRef
import ch.nokillswit.anubis.toadie.EvidenceLinks
import ch.nokillswit.anubis.toadie.ReportUrl
import ch.nokillswit.anubis.toadie.ResultRow
import ch.nokillswit.anubis.toadie.RowStatus
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import kotlin.io.path.writeBytes
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ReportUrlTest {
    private val tmp: Path = Files.createTempDirectory("anubis-report-url")

    @AfterTest
    fun `remove the temporary directory`() {
        tmp.toFile().deleteRecursively()
    }

    private val hint =
        "the report URL must be https://host.name[:port], a DNS name with a dot, without credentials, path, query or fragment"

    @Test
    fun `an https URL with a DNS host that has a dot and an optional port is the base, normalised`() {
        mapOf(
            "https://anubis.localhost:8091" to "https://anubis.localhost:8091",
            "https://anubis.localhost:8091/" to "https://anubis.localhost:8091",
            "  https://Anubis.Example.COM/\n" to "https://anubis.example.com",
            "HTTPS://report.example.com:0443" to "https://report.example.com:443",
            "https://a-b.c1.example.com:65535" to "https://a-b.c1.example.com:65535",
            "https://example.com1" to "https://example.com1",
        ).forEach { (raw, base) -> assertEquals(base, ReportUrl.parse(raw), raw) }
    }

    @Test
    fun `anything else is refused with a message that never repeats the value`() {
        listOf(
            "http://anubis.localhost:8091",
            "anubis.localhost:8091",
            "https://localhost:8091",
            "https://127.0.0.1:8091",
            "https://0x7f.1",
            "https://[::1]:8091",
            "https://user:secret@anubis.localhost",
            "https://@anubis.localhost",
            "https://anubis.localhost/report",
            "https://anubis.localhost//",
            "https://anubis.localhost?x=1",
            "https://anubis.localhost/?x=1",
            "https://anubis.localhost#top",
            "https://anubis.localhost:",
            "https://anubis.localhost:0",
            "https://anubis.localhost:65536",
            "https://anubis.localhost:123456",
            "https://anubis.localhost:80a",
            "https://anubis..localhost",
            "https://.anubis.localhost",
            "https://anubis.localhost.",
            "https://-anubis.localhost",
            "https://an_ubis.localhost",
            "https://${"a".repeat(64)}.localhost",
            "https://${"a.".repeat(130)}com",
            "https://an ubis.localhost",
            "https://anubis.localhost\nhttps://other.example.com",
            "https://anubis.löcalhost",
            "https://anubis.Kom",
            "https://anubis.localhost‮",
            "",
            "   ",
        ).forEach { raw ->
            val refusal = assertFailsWith<IllegalArgumentException>(raw) { ReportUrl.parse(raw) }
            assertEquals(hint, refusal.message, raw)
        }
        val secret = assertFailsWith<IllegalArgumentException> { ReportUrl.parse("https://user:hunter2@anubis.localhost") }
        assertTrue("hunter2" !in secret.message.orEmpty())
    }

    private val repo = RepoRef.of("https://github.com/liveweird/hammurabi")
    private val result = Evaluator.evaluate(
        repo,
        pack("buildtime.v0", atMost("ci-durations", "jobs_over_alarm", 0.0)),
        listOf(CheckResult(CheckId("ci-durations"), CheckOutcome(listOf(measurement("jobs_over_alarm", 0.0))), 1)),
    )

    @Test
    fun `the link is the run's page and the card of the repo and pack on it`() {
        val links = EvidenceLinks("https://anubis.localhost:8091/")
        assertEquals(
            "https://anubis.localhost:8091/runs/anubis-20261207T100000Z-ab12cd#hammurabi/buildtime.v0",
            links.of(RunId("anubis-20261207T100000Z-ab12cd"), result),
        )
    }

    @Test
    fun `an odd run id is a path segment and an odd repo name a URI component, so nothing breaks out of its place`() {
        val links = EvidenceLinks("https://anubis.localhost:8091")
        assertEquals(
            "https://anubis.localhost:8091/runs/a%2Fb%3Fc%23d%25e%5Cf%22%3Cg%3E.~_-#hammurabi/buildtime.v0",
            links.of(RunId("a/b?c#d%e\\f\"<g>.~_-"), result),
        )
        val odd = result.copy(repo = RepoRef("my repo#?\u00fc&=+", "/src/x"))
        assertEquals(
            "https://anubis.localhost:8091/runs/r#my%20repo%23%3F%C3%BC%26%3D%2B/buildtime.v0",
            links.of(RunId("r"), odd),
        )
    }

    /** The vector the report app's `cardIdFromHash` is pinned to as well (`web/src/pages/report.test.ts`). */
    @Test
    fun `the shared vector, an odd repo name and a run id with a slash, is this exact link`() {
        val odd = result.copy(repo = RepoRef("my repo#?\u00fc&=+", "/src/x"))
        assertEquals(
            "https://anubis.localhost:8091/runs/a%2Fb#my%20repo%23%3F%C3%BC%26%3D%2B/buildtime.v0",
            EvidenceLinks("https://anubis.localhost:8091").of(RunId("a/b"), odd),
        )
    }

    @Test
    fun `a base that is accepted never makes Toadie find a row INVALID, whatever the names in the link`() {
        val toadie = FakeToadie(
            boundCheckIds = setOf("buildtime.v0"),
            entities = listOf(FakeToadie.Entity(23, "service", "hammurabi", "https://github.com/liveweird/hammurabi")),
            rules = mapOf("ADR-1" to FakeToadie.Rule("buildtime.v0", scope = setOf(23))),
        )
        val bases = listOf(
            "https://anubis.localhost:8091",
            "https://Anubis.Example.COM/",
            "https://a.b",
            "https://a-b.c1.example.com:65535",
            "https://example.com1",
            "https://anubis.localhost1.x-1",
            "https://${"a".repeat(63)}.${"b".repeat(63)}.com:443",
            "https://anubis.8091",
            "https://a.1b",
            "https://anubis.localhost.8091",
            "https://1.2.3.4",
            "https://0x7f.1",
        )
        val names = listOf("hammurabi", "my repo#?\u00fc&=+", "a b", "x".repeat(300), "\u4e2d\u6587")
        var accepted = 0
        var count = 0
        for (raw in bases) {
            val links = runCatching { EvidenceLinks(raw) }.getOrNull() ?: continue
            accepted++
            for (name in names) {
                val url = links.of(RunId("a/b"), result.copy(repo = RepoRef(name, "/src/x"))) ?: continue
                val row = ResultRow(
                    "ADR-1", PackId("buildtime.v0"), EntityRef.ByRepository("https://github.com/liveweird/hammurabi"),
                    Verdict.PASS, Instant.ofEpochMilli(1_795_900_000_000L), url, null,
                )
                val status = toadie.client().report(RunId("run-${count++}"), listOf(row)).single().status
                assertEquals(RowStatus.ACCEPTED, status, url)
            }
        }
        assertEquals(7, accepted)
        assertEquals(accepted * names.size, count)
    }

    @Test
    fun `a result that does not apply has no link, and neither has one longer than Toadie accepts`() {
        val links = EvidenceLinks("https://anubis.localhost:8091")
        val none = result.copy(verdict = Verdict.NOT_APPLICABLE)
        assertNull(links.of(RunId("r"), none))
        assertNotNull(links.of(RunId("r"), result.copy(verdict = Verdict.ERROR)))
        assertNull(links.of(RunId("r"), result.copy(repo = RepoRef("n".repeat(ReportUrl.MAX_LENGTH), "/src/x"))))
    }

    @Test
    fun `a base that is not valid is no EvidenceLinks`() {
        assertFailsWith<IllegalArgumentException> { EvidenceLinks("http://anubis.localhost:8091") }
    }

    @Test
    fun `no file means links are off, a good file gives the links`() {
        assertNull(ReportUrl.read(tmp.resolve("absent.url")))
        val file = tmp.resolve("report.url").also { it.writeText("https://anubis.localhost:8091\n") }
        val links = assertNotNull(ReportUrl.read(file))
        assertEquals("https://anubis.localhost:8091/runs/r#hammurabi/buildtime.v0", links.of(RunId("r"), result))
    }

    @Test
    fun `a wrong file is refused naming the file, and never quoting what it holds`() {
        val file = tmp.resolve("report.url")
        file.writeText("https://user:hunter2@anubis.localhost\n")
        val wrong = assertFailsWith<IllegalArgumentException> { ReportUrl.read(file) }
        assertEquals("the report URL file $file: $hint", wrong.message)

        file.writeText("x".repeat(2000))
        val large = assertFailsWith<IllegalArgumentException> { ReportUrl.read(file) }
        assertEquals("the report URL file $file is larger than 1024 bytes: it is not one URL", large.message)

        file.writeBytes(byteArrayOf(0x68, 0x74, 0xC3.toByte(), 0x28))
        val binary = assertFailsWith<IllegalArgumentException> { ReportUrl.read(file) }
        assertEquals("the report URL file $file cannot be read (MalformedInputException)", binary.message)

        file.writeText("")
        assertEquals(hint, assertFailsWith<IllegalArgumentException> { ReportUrl.read(file) }.message?.substringAfter("$file: "))
    }
}
