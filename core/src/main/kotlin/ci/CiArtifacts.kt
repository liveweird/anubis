package ch.nokillswit.anubis.ci

import java.time.Instant
import kotlin.coroutines.cancellation.CancellationException

/** The name of the one artifact a repo's CI uploads for Anubis (DESIGN.md Q11): the contract told to each repo, nothing else. */
const val REPORTS_ARTIFACT = "anubis-reports"

/**
 * The most an artifact may be, compressed: the largest one seen is 1.44 MB, so 32 MiB is generous and cannot make a run hold more
 * than that in memory per repo.
 */
const val MAX_ARTIFACT_BYTES = 32 * 1024 * 1024

/** The CI run an artifact came from: its [id], the commit it built, when the artifact was uploaded, and a page for people. */
class CiRun(val id: Long, val sha: String, val createdAt: Instant, val url: String)

/** An artifact's compressed [bytes] and the [run] that uploaded them. */
class CiArtifact(val run: CiRun, val bytes: ByteArray)

/**
 * A CI refused, could not be reached or sent something unusable, or an artifact is not what the contract says (a zip over its
 * bounds, a report that is not valid): a check turns it into an `ERROR`. The message is constant text about the failure; it never
 * carries the token, a signed URL or a byte of the artifact.
 */
class CiArtifactsException(override val message: String, cause: Throwable? = null) : RuntimeException(message, cause)

/**
 * The seam between the checks that read what a repo's CI produced and the CI itself (DESIGN.md Q11): [GitHubArtifacts] is the
 * only implementation today, and everything that reads the bytes ([ArtifactZip], the report readers, the check) knows nothing of
 * it, so a self-hosted GitLab is one more class, and one more host the user approves.
 */
interface CiArtifacts {
    /** What this CI is called in a provenance, a lower-case word (`github-actions`). */
    val ci: String

    /** Whether the repo at the canonical [address] is one this CI serves; false: it is no repo of this CI (not an error). */
    fun serves(address: String): Boolean

    /**
     * The artifacts called [name] of the successful runs on the repo's default branch that were triggered by a push to it (never a
     * pull request's, a fork's or a tag's), newest first, looked at no further back than the CI's own bound (GitHub: the 20 newest
     * such runs listed, five of them asked for their artifact). The sequence is lazy: a run is looked up and its artifact downloaded
     * (whole, within [MAX_ARTIFACT_BYTES]) only when the reader gets to it, so a reader that stops early downloads no more. Empty
     * when there is none; [CiArtifactsException] when there was one and it has expired (with its date), and on any failure, thrown by
     * the read that meets it. Every read blocks.
     */
    fun recent(address: String, name: String): Sequence<CiArtifact>
}

/**
 * [call]; whatever it throws that is not a [CiArtifactsException] becomes a fresh one with [message] and NO cause. A parser's own
 * exception (the JDK's StAX reader throws `XMLStreamException`, but also a `MissingResourceException` or an `IllegalStateException`
 * for some inputs) is never kept: its location holds the reader, its tables and the input, and a kept failure lives for the whole run.
 * An `Error` propagates, and so do an interruption and a cancellation (they say nothing about the file, and the caller's thread
 * must see them).
 */
internal fun <T> refusingUnexpected(message: String, call: () -> T): T = try {
    call()
} catch (refused: CiArtifactsException) {
    throw refused
} catch (interrupted: InterruptedException) {
    throw interrupted
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (ignored: Exception) {
    throw CiArtifactsException(message)
}
