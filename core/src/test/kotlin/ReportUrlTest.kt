package ch.nokillswit.anubis

import ch.nokillswit.anubis.engine.Evaluator
import ch.nokillswit.anubis.model.CheckId
import ch.nokillswit.anubis.model.CheckOutcome
import ch.nokillswit.anubis.model.CheckResult
import ch.nokillswit.anubis.model.RepoRef
import ch.nokillswit.anubis.model.RunId
import ch.nokillswit.anubis.model.Verdict
import ch.nokillswit.anubis.toadie.EvidenceLinks
import ch.nokillswit.anubis.toadie.ReportUrl
import java.nio.file.Files
import java.nio.file.Path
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
