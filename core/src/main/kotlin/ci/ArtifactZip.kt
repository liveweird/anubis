package ch.nokillswit.anubis.ci

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream

/**
 * What an artifact holds that Anubis reads, by file name wherever it sits in the zip: the Kover report(s) (`kover/report.xml`), the
 * vitest coverage summary(ies) (`coverage-summary.json`), and how many JUnit suites (`TEST-*.xml`) there are (counted, never read: the
 * next release reads them). A contract has one report and one summary; how many there are is the caller's to refuse.
 */
class ArtifactFiles(val kover: List<ByteArray>, val coverageSummaries: List<ByteArray>, val junitSuites: Int)

/**
 * A zip's files, read in memory (never on disk) with `java.util.zip` and nothing else, and bounded: a zip is data from a CI run
 * somebody pushed to, so it is not trusted to be small. At most [MAX_ENTRIES] entries, [MAX_ENTRY_BYTES] inflated in any one and
 * [MAX_TOTAL_BYTES] inflated in all (the entries that are skipped are inflated as they are counted: a bomb hides in them); more is
 * refused. An entry's name is only compared, never made a path: `\` is read as `/`, and a directory is ignored.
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

    /** The files of [zip]; [CiArtifactsException] when it is not a readable zip or is over a bound. */
    fun read(zip: ByteArray): ArtifactFiles {
        // The zip reader answers "no entries" to bytes that are no zip at all.
        if (zip.size < SIGNATURE.size || !SIGNATURE.indices.all { zip[it] == SIGNATURE[it] }) unreadable(null)
        val scan = Scan()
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
        return ArtifactFiles(scan.kover, scan.summaries, scan.suites)
    }

    private fun unreadable(cause: Exception?): Nothing = throw CiArtifactsException("the artifact is not a readable zip", cause)

    private fun refuse(why: String): Nothing = throw CiArtifactsException(why)

    /** The entries seen so far: how many, how much they inflated to, and the files kept. */
    private class Scan {
        val kover = mutableListOf<ByteArray>()
        val summaries = mutableListOf<ByteArray>()
        var suites = 0
        private var entries = 0
        private var total = 0L

        fun take(stream: ZipInputStream, entry: ZipEntry) {
            if (++entries > MAX_ENTRIES) refuse("the artifact holds more than $MAX_ENTRIES entries")
            if (entry.isDirectory) return
            val path = entry.name.replace('\\', '/')
            val name = path.substringAfterLast('/')
            val kept = when {
                path == KOVER || path.endsWith("/$KOVER") -> kover
                name == SUMMARY -> summaries
                else -> null
            }
            if (kept == null) {
                total += inflate(stream, null, MAX_TOTAL_BYTES - total)
                if (name.startsWith(SUITE_PREFIX) && name.endsWith(SUITE_SUFFIX)) suites++
            } else {
                val bytes = ByteArrayOutputStream()
                total += inflate(stream, bytes, MAX_TOTAL_BYTES - total)
                kept += bytes.toByteArray()
            }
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
