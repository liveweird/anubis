package ch.nokillswit.anubis.ci

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream

/**
 * What an artifact holds that Anubis reads, by file name wherever it sits in the zip: the Kover report (`kover/report.xml`), the
 * vitest coverage summary (`coverage-summary.json`) (each null when the zip has none), and how many JUnit suites (`TEST-*.xml`)
 * there are (counted here; each is handed to the reader as it is inflated, and none is kept). A contract has one report and one
 * summary: a zip with two of either is refused by [ArtifactZip.read], so these are never an aggregate and a part of it.
 */
class ArtifactFiles(val kover: ByteArray?, val coverageSummary: ByteArray?, val junitSuites: Int)

/**
 * A zip's files, read in memory (never on disk) with `java.util.zip` and nothing else, and bounded: a zip is data from a CI run
 * somebody pushed to, so it is not trusted to be small. At most [MAX_ENTRIES] entries, [MAX_ENTRY_BYTES] inflated in any one and
 * [MAX_TOTAL_BYTES] inflated in all (every entry, a directory's and a skipped one's too, is inflated as it is counted: a bomb
 * hides in them); more is refused, and so is a second Kover report or a second summary, at the entry that is the second (it is not
 * inflated). An entry's name is only compared, never made a path: `\` is read as `/`.
 *
 * What is held in memory at once: the zip itself (at most [MAX_ARTIFACT_BYTES]), the one Kover report and the one summary (each at
 * most [MAX_ENTRY_BYTES] each, and a few times that while the one being read grows and is copied out), one `TEST-*.xml` on top of
 * that (a `TEST-*.xml` of up to [MAX_ENTRY_BYTES] is held whole while it is inflated and handed over, then dropped; the reader
 * refuses one over its own, smaller bound), and one 8 KiB buffer; an entry that is skipped is
 * never kept. The parsers hold what they build on top.
 */
object ArtifactZip {
    private const val MIB = 1024 * 1024
    const val MAX_ENTRIES = 5_000
    const val MAX_ENTRY_BYTES = 16 * MIB
    const val MAX_TOTAL_BYTES = 128 * MIB
    private const val BUFFER = 8192
    private val SIGNATURE = "PK".toByteArray()
    private const val KOVER = "kover/report.xml"
    private const val SUMMARY = "coverage-summary.json"
    private const val SUITE_PREFIX = "TEST-"
    private const val SUITE_SUFFIX = ".xml"
    private const val SUITE_FAILED = "a TEST-*.xml in the artifact could not be read"

    /**
     * The files of [zip]; [CiArtifactsException] when it is not a readable zip or is over a bound. Each `TEST-*.xml` is handed to
     * [suite] with its directory (the entry's path without the file name, `/` as the separator, empty at the top of the zip) as it
     * is inflated, in the zip's order, and not kept, as long as [wanted] says so (asked before each file: the files
     * after it are still inflated and counted, against the bounds, and counted in [ArtifactFiles.junitSuites], but skipped, not
     * kept whole). [suite] is meant not to throw; whatever it throws that is not a [CiArtifactsException] (an `IOException`, an
     * `IllegalArgumentException`: the zip reader's own) is one constant [CiArtifactsException] that fails the artifact, never "not a
     * readable zip" and never an exception of another type.
     */
    fun read(zip: ByteArray, wanted: () -> Boolean = { true }, suite: (String, ByteArray) -> Unit): ArtifactFiles {
        // The zip reader answers "no entries" to bytes that are no zip at all.
        if (zip.size < SIGNATURE.size || !SIGNATURE.indices.all { zip[it] == SIGNATURE[it] }) unreadable(null)
        val scan = Scan(wanted, suite)
        try {
            ZipInputStream(ByteArrayInputStream(zip)).use { stream ->
                generateSequence { stream.nextEntry }.forEach { scan.take(stream, it) }
            }
        } catch (e: IOException) {
            // A ZipException is one: a truncated or corrupt zip.
            unreadable(e)
        } catch (e: IllegalArgumentException) {
            // An entry name that is not UTF-8 is "malformed input" to the zip reader.
            unreadable(e)
        }
        return ArtifactFiles(scan.kover, scan.summary, scan.suites)
    }

    private fun unreadable(cause: Exception?): Nothing = throw CiArtifactsException("the artifact is not a readable zip", cause)

    private fun refuse(why: String): Nothing = throw CiArtifactsException(why)

    /** The entries seen so far: how many, how much they inflated to, and the files kept; the JUnit files go to [suite]. */
    private class Scan(private val wanted: () -> Boolean, private val suite: (String, ByteArray) -> Unit) {
        var kover: ByteArray? = null
        var summary: ByteArray? = null
        var suites = 0
        private var entries = 0
        private var total = 0L

        fun take(stream: ZipInputStream, entry: ZipEntry) {
            if (++entries > MAX_ENTRIES) refuse("the artifact holds more than $MAX_ENTRIES entries")
            val path = entry.name.replace('\\', '/')
            val name = path.substringAfterLast('/')
            when {
                entry.isDirectory -> skip(stream)
                path == KOVER || path.endsWith("/$KOVER") -> {
                    if (kover != null) refuse("the artifact holds a second Kover report ($KOVER), the contract is one")
                    kover = keep(stream)
                }
                name == SUMMARY -> {
                    if (summary != null) refuse("the artifact holds a second coverage summary ($SUMMARY), the contract is one")
                    summary = keep(stream)
                }
                name.startsWith(SUITE_PREFIX) && name.endsWith(SUITE_SUFFIX) -> {
                    suites++
                    if (wanted()) {
                        val bytes = keep(stream)
                        refusingUnexpected(SUITE_FAILED) { suite(path.substringBeforeLast('/', ""), bytes) }
                    } else {
                        skip(stream)
                    }
                }
                else -> skip(stream)
            }
        }

        private fun skip(stream: ZipInputStream) {
            total += inflate(stream, null, MAX_TOTAL_BYTES - total)
        }

        private fun keep(stream: ZipInputStream): ByteArray {
            val bytes = ByteArrayOutputStream()
            total += inflate(stream, bytes, MAX_TOTAL_BYTES - total)
            return bytes.toByteArray()
        }
    }

    /**
     * Inflates the current entry, counting every byte, and keeps them in [keep] when there is one; its size. [room] is what is left
     * of the total bound.
     */
    private fun inflate(stream: ZipInputStream, keep: ByteArrayOutputStream?, room: Long): Long {
        val buffer = ByteArray(BUFFER)
        var count = 0L
        var read = stream.read(buffer)
        while (read >= 0) {
            count += read
            if (count > MAX_ENTRY_BYTES) refuse("a file in the artifact inflates to more than ${MAX_ENTRY_BYTES / MIB} MiB")
            if (count > room) refuse("the artifact inflates to more than ${MAX_TOTAL_BYTES / MIB} MiB")
            keep?.write(buffer, 0, read)
            read = stream.read(buffer)
        }
        return count
    }
}
