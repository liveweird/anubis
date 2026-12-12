package ch.nokillswit.anubis

import ch.nokillswit.anubis.ci.ArtifactZip
import ch.nokillswit.anubis.ci.CiArtifactsException
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class ArtifactZipTest {
    private fun zip(vararg files: Pair<String, String>) = FakeArtifacts.zip(linkedMapOf(*files))

    private fun refused(bytes: ByteArray) = assertFailsWith<CiArtifactsException> { ArtifactZip.read(bytes) }.message

    @Test
    fun `the Kover report, the coverage summary and the suites are found by file name wherever they sit`() {
        val files = ArtifactZip.read(
            zip(
                "reports/kover/report.xml" to "<a/>",
                "test-results/test/TEST-a.MainTest.xml" to "<t/>",
                "test-results/planTest/TEST-b.PlanTest.xml" to "<t/>",
                "coverage-summary.json" to "{}",
                "anubis-reports-frontend/coverage/coverage-summary.json" to "{ }",
                "README.md" to "not wanted",
                "kover/report.xml" to "<b/>",
            ),
        )
        assertEquals(listOf("<a/>", "<b/>"), files.kover.map { it.decodeToString() })
        assertEquals(listOf("{}", "{ }"), files.coverageSummaries.map { it.decodeToString() })
        assertEquals(2, files.junitSuites)
    }

    @Test
    fun `only a file of exactly those names counts, in any directory`() {
        val files = ArtifactZip.read(
            zip(
                "mykover/report.xml" to "x", "kover/report.xml.bak" to "x", "kover/Report.xml" to "x", "report.xml" to "x",
                "coverage-summary.json.gz" to "x", "my-coverage-summary.json" to "x", "TEST-a.xml.txt" to "x", "TEST-.json" to "x",
                "xTEST-a.xml" to "x", "kover/" to "",
            ),
        )
        assertEquals(0, files.kover.size + files.coverageSummaries.size + files.junitSuites)
    }

    @Test
    fun `a name is compared, never made a path, and a backslash reads as a slash`() {
        val files = ArtifactZip.read(
            zip(
                "..\\..\\evil\\kover\\report.xml" to "<a/>", "/abs/kover/report.xml" to "<b/>", "a/../kover/report.xml" to "<c/>",
                "C:\\x\\coverage-summary.json" to "{}", "..\\TEST-x.xml" to "<t/>",
            ),
        )
        assertEquals(3, files.kover.size)
        assertEquals(1, files.coverageSummaries.size)
        assertEquals(1, files.junitSuites)
    }

    @Test
    fun `an empty zip has nothing, and a directory entry is ignored`() {
        val empty = ArtifactZip.read(ByteArrayOutputStream().also { ZipOutputStream(it).close() }.toByteArray())
        assertEquals(0, empty.kover.size + empty.coverageSummaries.size + empty.junitSuites)
    }

    @Test
    fun `bytes that are no zip, a cut zip and a name that is not UTF-8 are one constant refusal`() {
        val refusal = "the artifact is not a readable zip"
        assertEquals(refusal, refused(ByteArray(0)))
        assertEquals(refusal, refused("not a zip at all, long enough to look like something".toByteArray()))
        val whole = zip("kover/report.xml" to "x".repeat(10_000))
        assertEquals(refusal, refused(whole.copyOf(whole.size / 2)))
        val latin = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out, StandardCharsets.ISO_8859_1).use {
                it.putNextEntry(ZipEntry("caf\u00e9/kover/report.xml"))
                it.write("<a/>".toByteArray())
                it.closeEntry()
            }
        }.toByteArray()
        assertEquals(refusal, refused(latin))
    }

    @Test
    fun `more than 5000 entries are refused, 5000 are read`() {
        val many = { count: Int -> FakeArtifacts.zipBytes((1..count).associate { "d/f$it.txt" to ByteArray(0) }) }
        assertEquals(0, ArtifactZip.read(many(ArtifactZip.MAX_ENTRIES)).kover.size)
        assertEquals("the artifact holds more than 5000 entries", refused(many(ArtifactZip.MAX_ENTRIES + 1)))
    }

    @Test
    fun `a file that inflates past 16 MiB is refused, kept or skipped, and one at the bound is read`() {
        val atBound = ByteArray(ArtifactZip.MAX_ENTRY_BYTES)
        val kept = ArtifactZip.read(FakeArtifacts.zipBytes(mapOf("kover/report.xml" to atBound)))
        assertEquals(ArtifactZip.MAX_ENTRY_BYTES, kept.kover.single().size)
        val over = ByteArray(ArtifactZip.MAX_ENTRY_BYTES + 1)
        val message = "a file in the artifact inflates to more than 16 MiB"
        assertEquals(message, refused(FakeArtifacts.zipBytes(mapOf("kover/report.xml" to over))))
        assertEquals(message, refused(FakeArtifacts.zipBytes(mapOf("logs/huge.txt" to over))))
    }

    @Test
    fun `an artifact that inflates past 128 MiB in all is refused, the files it skips counted`() {
        val chunk = ByteArray(ArtifactZip.MAX_ENTRY_BYTES - 1)
        val bomb = FakeArtifacts.zipBytes((1..9).associate { "logs/part$it.txt" to chunk })
        assertTrue(bomb.size < 1024 * 1024, "the bomb itself is small: ${bomb.size}")
        assertEquals("the artifact inflates to more than 128 MiB", refused(bomb))
        val fits = FakeArtifacts.zipBytes((1..8).associate { "logs/part$it.txt" to chunk })
        assertEquals(0, ArtifactZip.read(fits).kover.size)
    }
}
