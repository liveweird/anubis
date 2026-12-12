package ch.nokillswit.anubis

import ch.nokillswit.anubis.ci.CiArtifact
import ch.nokillswit.anubis.ci.CiArtifacts
import ch.nokillswit.anubis.ci.CiArtifactsException
import ch.nokillswit.anubis.ci.CiRun
import java.io.ByteArrayOutputStream
import java.time.Instant
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * A CI's artifacts in memory: [artifact] is the newest every repo has (null: none) and [older] the ones before it, newest first;
 * a download is counted in [asked] only when the sequence is read that far. No repo is this CI's when [serving] is false, and
 * every read fails with [failure] when it is set. Every question asked is kept in [asked].
 */
internal class FakeArtifacts(
    private val artifact: CiArtifact? = null,
    private val older: List<CiArtifact> = emptyList(),
    private val serving: Boolean = true,
    private val failure: String? = null,
    override val ci: String = "fake-ci",
) : CiArtifacts {
    val asked = mutableListOf<String>()

    override fun serves(address: String): Boolean = serving

    override fun recent(address: String, name: String): Sequence<CiArtifact> {
        asked += "recent $address $name"
        return sequence {
            failure?.let { throw CiArtifactsException(it) }
            for (each in listOfNotNull(artifact) + older) {
                asked += "download run ${each.run.id}"
                yield(each)
            }
        }
    }

    companion object {
        /** A zip of [files] (entry name to text), in the order given. */
        fun zip(files: Map<String, String>): ByteArray = zipBytes(files.mapValues { it.value.toByteArray() })

        fun zipBytes(files: Map<String, ByteArray>): ByteArray {
            val out = ByteArrayOutputStream()
            ZipOutputStream(out).use { zip ->
                files.forEach { (name, bytes) ->
                    zip.putNextEntry(ZipEntry(name))
                    zip.write(bytes)
                    zip.closeEntry()
                }
            }
            return out.toByteArray()
        }

        /** The run of an artifact uploaded at [createdAt] by run 7. */
        fun run(createdAt: Instant, id: Long = 7) =
            CiRun(id, "0123456789abcdef0123456789abcdef01234567", createdAt, "https://github.com/liveweird/x/actions/runs/$id")
    }
}
