package ch.nokillswit.anubis

import ch.nokillswit.anubis.ci.ArtifactZip
import ch.nokillswit.anubis.ci.CiArtifactsException
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class ArtifactZipTest {
    private fun zip(vararg files: Pair<String, String>) = FakeArtifacts.zip(linkedMapOf(*files))

    private fun read(zip: ByteArray) = ArtifactZip.read(zip) { _, _ -> }

    private fun refused(bytes: ByteArray) = assertFailsWith<CiArtifactsException> { read(bytes) }.message

    @Test
    fun `the Kover report, the coverage summary and the suites are found by file name wherever they sit`() {
        val files = read(
            zip(
                "reports/kover/report.xml" to "<a/>",
                "test-results/test/TEST-a.MainTest.xml" to "<t/>",
                "test-results/planTest/TEST-b.PlanTest.xml" to "<t/>",
                "anubis-reports-frontend/coverage/coverage-summary.json" to "{ }",
                "README.md" to "not wanted",
            ),
        )
        assertEquals("<a/>", files.kover?.decodeToString())
        assertEquals("{ }", files.coverageSummary?.decodeToString())
        assertEquals(2, files.junitSuites)
        val bare = read(zip("kover/report.xml" to "<b/>", "coverage-summary.json" to "{}"))
        assertEquals("<b/>", bare.kover?.decodeToString())
        assertEquals("{}", bare.coverageSummary?.decodeToString())
    }

    @Test
    fun `only a file of exactly those names counts, in any directory`() {
        val files = read(
            zip(
                "mykover/report.xml" to "x", "kover/report.xml.bak" to "x", "kover/Report.xml" to "x", "report.xml" to "x",
                "coverage-summary.json.gz" to "x", "my-coverage-summary.json" to "x", "TEST-a.xml.txt" to "x", "TEST-.json" to "x",
                "xTEST-a.xml" to "x", "kover/" to "",
            ),
        )
        assertNull(files.kover)
        assertNull(files.coverageSummary)
        assertEquals(0, files.junitSuites)
    }

    @Test
    fun `a name is compared, never made a path, and a backslash reads as a slash`() {
        val files = read(
            zip(
                "..\\..\\evil\\kover\\report.xml" to "<a/>",
                "C:\\x\\coverage-summary.json" to "{}", "..\\TEST-x.xml" to "<t/>",
            ),
        )
        assertEquals("<a/>", files.kover?.decodeToString())
        assertEquals("{}", files.coverageSummary?.decodeToString())
        assertEquals(1, files.junitSuites)
        assertEquals("<b/>", read(zip("/abs/kover/report.xml" to "<b/>")).kover?.decodeToString())
        assertEquals("<c/>", read(zip("a/../kover/report.xml" to "<c/>")).kover?.decodeToString())
    }

    @Test
    fun `an empty zip has nothing, and a directory entry is ignored`() {
        val empty = read(ByteArrayOutputStream().also { ZipOutputStream(it).close() }.toByteArray())
        assertNull(empty.kover)
        assertNull(empty.coverageSummary)
        assertEquals(0, empty.junitSuites)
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
        assertNull(read(many(ArtifactZip.MAX_ENTRIES)).kover)
        assertEquals("the artifact holds more than 5000 entries", refused(many(ArtifactZip.MAX_ENTRIES + 1)))
    }

    @Test
    fun `a file that inflates past 16 MiB is refused, kept or skipped, and one at the bound is read`() {
        val atBound = ByteArray(ArtifactZip.MAX_ENTRY_BYTES)
        val kept = read(FakeArtifacts.zipBytes(mapOf("kover/report.xml" to atBound)))
        assertEquals(ArtifactZip.MAX_ENTRY_BYTES, kept.kover?.size)
        val over = ByteArray(ArtifactZip.MAX_ENTRY_BYTES + 1)
        val message = "a file in the artifact inflates to more than 16 MiB"
        assertEquals(message, refused(FakeArtifacts.zipBytes(mapOf("kover/report.xml" to over))))
        assertEquals(message, refused(FakeArtifacts.zipBytes(mapOf("logs/huge.txt" to over))))
        // A JUnit file over the bound is refused by the zip before anything is handed over.
        var handed = 0
        val junit = FakeArtifacts.zipBytes(mapOf("test-results/test/TEST-big.xml" to over))
        assertEquals(message, assertFailsWith<CiArtifactsException> { ArtifactZip.read(junit) { _, _ -> handed++ } }.message)
        assertEquals(0, handed)
    }

    @Test
    fun `each JUnit file is handed over in the zip's order with its directory, and no other file is`() {
        val handed = mutableListOf<String>()
        val directories = mutableListOf<String>()
        val files = ArtifactZip.read(
            zip(
                "test-results/test/TEST-a.AMain.xml" to "<a/>",
                "reports/kover/report.xml" to "<k/>",
                "test.xml" to "<x/>",
                "coverage-summary.json" to "{}",
                "test-results/planTest/TEST-b.BPlan.xml" to "<b/>",
                "TEST-c.json" to "<c/>",
                "test-results/TEST-d.xml/" to "",
            ),
        ) { directory, bytes ->
            directories += directory
            handed += bytes.decodeToString()
        }
        assertEquals(listOf("<a/>", "<b/>"), handed)
        assertEquals(listOf("test-results/test", "test-results/planTest"), directories)
        assertEquals(2, files.junitSuites)
        assertEquals("<k/>", files.kover?.decodeToString())
    }

    @Test
    fun `a JUnit file at the top of the zip has the empty directory, and a backslash is a slash in the directory`() {
        val directories = mutableListOf<String>()
        ArtifactZip.read(zip("TEST-a.xml" to "<a/>", "x\\y/TEST-b.xml" to "<b/>")) { directory, _ -> directories += directory }
        assertEquals(listOf("", "x/y"), directories)
    }

    @Test
    fun `an artifact that inflates past 128 MiB in all is refused, the files it skips counted`() {
        val chunk = ByteArray(ArtifactZip.MAX_ENTRY_BYTES - 1)
        val bomb = FakeArtifacts.zipBytes((1..9).associate { "logs/part$it.txt" to chunk })
        assertTrue(bomb.size < 1024 * 1024, "the bomb itself is small: ${bomb.size}")
        assertEquals("the artifact inflates to more than 128 MiB", refused(bomb))
        val fits = FakeArtifacts.zipBytes((1..8).associate { "logs/part$it.txt" to chunk })
        assertNull(read(fits).kover)
    }

    @Test
    fun `a directory entry that carries data is inflated and counted like any entry`() {
        val over = ByteArray(ArtifactZip.MAX_ENTRY_BYTES + 1)
        val message = "a file in the artifact inflates to more than 16 MiB"
        assertEquals(message, refused(FakeArtifacts.zipBytes(mapOf("logs/" to over))))
        // Nine directories of 16 MiB less one are over the 128 MiB in all, though none is a file.
        val chunk = ByteArray(ArtifactZip.MAX_ENTRY_BYTES - 1)
        val bomb = FakeArtifacts.zipBytes((1..9).associate { "d$it/" to chunk })
        assertEquals("the artifact inflates to more than 128 MiB", refused(bomb))
        assertNull(read(FakeArtifacts.zipBytes((1..8).associate { "d$it/" to chunk })).kover)
    }

    @Test
    fun `a second Kover report or summary is refused at its entry, without being inflated or kept`() {
        val second = "the artifact holds a second Kover report (kover/report.xml), the contract is one"
        assertEquals(second, refused(zip("a/kover/report.xml" to "<a/>", "b/kover/report.xml" to "<b/>")))
        assertEquals(
            "the artifact holds a second coverage summary (coverage-summary.json), the contract is one",
            refused(zip("a/coverage-summary.json" to "{}", "coverage-summary.json" to "{}", "c/coverage-summary.json" to "{}")),
        )
        // A second report that would be over the entry bound is refused for being a second, not for its size: it is never read.
        val huge = ByteArray(ArtifactZip.MAX_ENTRY_BYTES + 1)
        val first = "kover/report.xml" to "<a/>".toByteArray()
        assertEquals(second, refused(FakeArtifacts.zipBytes(linkedMapOf(first, "x/kover/report.xml" to huge))))
        // Eight of them, each at the bound: refused at the second, so one is ever held.
        val big = ByteArray(ArtifactZip.MAX_ENTRY_BYTES)
        val eight = FakeArtifacts.zipBytes((1..8).associate { "d$it/kover/report.xml" to big })
        assertEquals(second, refused(eight))
    }

    @Test
    fun `a JUnit file that is not wanted any more is skipped, counted and held to the bounds, never kept whole`() {
        val handed = mutableListOf<String>()
        var wanted = true
        val files = ArtifactZip.read(
            zip("a/TEST-a.xml" to "<a/>", "a/TEST-b.xml" to "<b/>", "a/TEST-c.xml" to "<c/>", "kover/report.xml" to "<k/>"),
            { wanted },
        ) { _, bytes ->
            handed += bytes.decodeToString()
            wanted = handed.size < 2 && bytes.decodeToString() != "<b/>"
        }
        assertEquals(listOf("<a/>", "<b/>"), handed)
        assertEquals(3, files.junitSuites)
        assertEquals("<k/>", files.kover?.decodeToString())
        // A skipped file is still inflated and counted: one over the bound is refused, skipped or not.
        val over = ByteArray(ArtifactZip.MAX_ENTRY_BYTES + 1)
        val bomb = FakeArtifacts.zipBytes(linkedMapOf("TEST-a.xml" to "<a/>".toByteArray(), "TEST-b.xml" to over))
        val message = assertFailsWith<CiArtifactsException> { ArtifactZip.read(bomb, { false }) { _, _ -> handed += "never" } }.message
        assertEquals("a file in the artifact inflates to more than 16 MiB", message)
        assertEquals(listOf("<a/>", "<b/>"), handed)
    }

    @Test
    fun `whatever the callback throws that is not the CI's is one constant refusal, never an unreadable zip or another type`() {
        val file = zip("TEST-a.xml" to "<a/>")
        val constant = "a TEST-*.xml in the artifact could not be read"
        val thrown = listOf(IOException("io"), IllegalArgumentException("arg"), IllegalStateException("state"), ZipException("zip"))
        thrown.forEach {
            val refused = assertFailsWith<CiArtifactsException> { readThrowing(file, it) }
            assertEquals(constant, refused.message)
            assertNull(refused.cause)
        }
        val own = CiArtifactsException("its own")
        assertSame(own, assertFailsWith<CiArtifactsException> { readThrowing(file, own) })
        assertFailsWith<InterruptedException> { readThrowing(file, InterruptedException()) }
    }

    private fun readThrowing(zip: ByteArray, thrown: Throwable) = ArtifactZip.read(zip) { _, _ -> throw thrown }
}
