package ch.nokillswit.anubis.ci

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantLock

/**
 * The artifacts `anubis-reports` of a CI, read once a run (DESIGN.md M2-4b): the checks that read them ask [CiReports] instead of
 * the [CiArtifacts], and an artifact is downloaded and read at most once whoever asks and however many checks do.
 *
 * What is shared is not the bytes (up to 32 MiB an artifact, three artifacts a repo, held for the whole run) but their position: per
 * repo address a look keeps what each artifact read so far gave ([ArtifactReports]: the run and a few numbers) and the place in the
 * CI's sequence. A reader that gets further than the others downloads the next artifact; the others, when they get there, are
 * handed what it gave. At most [MAX_DOWNLOADS] artifacts a repo, the newest first.
 *
 * One instance is one run, as `MemoGitHub` is: it keeps for its whole life, and a fresh run makes a fresh one. It asks the CI
 * nothing when it is built (the catalogue builds its checks over clients that refuse every call), and nothing under the lock of the
 * map that keeps the looks. Each look has its own lock, which is taken first and only by the checks that read reports; the memo
 * of GitHub's answers has locks of its own, which are leaves, so the two cannot wait for each other in a cycle.
 *
 * A reader waiting for another's download waits in an interruptible way: a check that timed out is cancelled with its thread
 * interrupted, and such a reader leaves at once (an [InterruptedException], nothing touched), so it never takes a step of its own
 * with a flag that would cut the step short for the check that is still in time. The wait of a reader that is not interrupted is
 * the whole step of the reader that downloads: the time-outs of its HTTP requests (30 s the API's, 120 s the storage's) AND the
 * read of the artifact inside the lock (the zip, the Kover report, the summary and every JUnit file; about 5 s at most, measured in
 * the review of 0.39.0), not the HTTP time alone.
 *
 * What ends a look, and what a reader is told. A [CiArtifactsException] at a position (the CI refused, an artifact over a bound,
 * an unreadable zip, a digest that differs, GitHub's `GitHubException` mapped by `GitHubArtifacts`, and the storage's own failures,
 * which `ArtifactStorage` makes a `GitHubException` too) ends the look there for every reader, for the life of the instance (the
 * sequence that threw cannot be resumed, and starting again would download twice): each reader that gets there is thrown that same
 * exception, so the check that downloaded and the one that waited both report the CI's real error; what was read before it
 * stays readable. Anything else that leaves a step is NOT kept as the CI's error: the downloading check gets its own exception
 * (an interruption and a cancellation too), and the next reader that needs that position is told [CUT_SHORT], never a dead iterator
 * and never a second download. That is what happens to a check that timed out and was cancelled inside the download (the
 * [InterruptedException] of the blocked request: `ArtifactStorage` rethrows it as what it is), to an `Error`, and to a failure of
 * the API's request that is no `GitHubException`, such as a time-out (`HttpRequestTimeoutException`): the downloading check's `ERROR`
 * names it, and the other check is told [CUT_SHORT] (stated, not mapped: the API's requests are not retried, so the other check
 * cannot do better than say that the read it needed did not complete). That departs on purpose from the memo of GitHub's answers,
 * which does not keep an interruption: a lazy download there can be asked again, a sequence cannot.
 */
class CiReports internal constructor(private val artifacts: CiArtifacts, private val newLock: () -> ReentrantLock) {
    constructor(artifacts: CiArtifacts) : this(artifacts, { ReentrantLock() })

    private val looks = ConcurrentHashMap<String, Look>()

    /** What this CI is called in a provenance. */
    val ci: String get() = artifacts.ci

    /** Whether the repo at [address] is one this CI serves. */
    fun serves(address: String): Boolean = artifacts.serves(address)

    /**
     * The artifacts of the repo at [address], newest first, at most [MAX_DOWNLOADS]: lazy, one download when the reader gets to an
     * artifact no reader has been to. A failure of the CI is thrown by the read that meets it, to every reader that gets there.
     */
    fun recent(address: String): Sequence<ArtifactReports> {
        val look = looks.computeIfAbsent(address) { Look(artifacts, address, newLock()) }
        return sequence {
            var index = 0
            while (true) yield(look.at(index++) ?: break)
        }
    }

    companion object {
        /**
         * The artifacts downloaded per repo at most: the newest, and two more, read to find what `coverage` lacks and for the
         * median of `test-times`.
         */
        const val MAX_DOWNLOADS = 3

        /** What a reader is told when an earlier read of the artifacts was cut short. */
        const val CUT_SHORT = "an earlier read of the $REPORTS_ARTIFACT artifact was cut short, and an artifact is not read twice in a run"
    }
}

/** One repo's place in the CI's artifacts: the one iterator, what it gave, and how the look ended. */
private class Look(private val artifacts: CiArtifacts, private val address: String, private val lock: ReentrantLock) {
    private val read = mutableListOf<ArtifactReports>()
    private var exhausted = false
    private var failure: CiArtifactsException? = null

    // Opened inside the first step, never while the map creates the look: a failure of the CI is kept like a failed download.
    private val source by lazy { artifacts.recent(address, REPORTS_ARTIFACT).take(CiReports.MAX_DOWNLOADS).iterator() }

    /**
     * The artifact at [index], reading as far as it takes; null when the CI has no more; the CI's failure, when it met one. An
     * interrupted thread, waiting or not, leaves with an [InterruptedException] before anything of the look is touched.
     */
    fun at(index: Int): ArtifactReports? {
        lock.lockInterruptibly()
        try {
            while (index >= read.size && !exhausted) step()
            return read.getOrNull(index)
        } finally {
            lock.unlock()
        }
    }

    /** One download and read, under the lock; the look's earlier failure is thrown instead of a second try. */
    private fun step() {
        failure?.let { throw it }
        // The lock can be won with the flag set (an interrupt that comes as the lock is handed over): not a step to take.
        if (Thread.currentThread().isInterrupted) throw InterruptedException()
        // Stands when the step is left by anything but a CI failure.
        failure = CiArtifactsException(CiReports.CUT_SHORT)
        try {
            if (source.hasNext()) read += ArtifactReports.of(source.next()) else exhausted = true
            failure = null
        } catch (e: CiArtifactsException) {
            failure = e
        }
    }
}

/**
 * What one artifact gave, read whole when it was downloaded and kept as a few numbers, never the bytes: its [run] and its three parts. A
 * part the artifact does not hold is null; a part that is not valid throws its [CiArtifactsException] when it is asked for, every
 * time, and only then, so a bad part never costs the check that does not read it. A zip over a bound, or with a second report or
 * summary, fails the artifact whole (at [CiReports.recent]'s position) instead.
 */
class ArtifactReports private constructor(
    val run: CiRun,
    private val kover: () -> CoverageReport?,
    private val summary: () -> CoverageReport?,
    private val times: () -> TestTimes?,
) {
    /** The JVM coverage of the Kover report; null: the artifact holds none; [CiArtifactsException]: it is not valid. */
    fun kover(): CoverageReport? = kover.invoke()

    /** The web coverage of vitest's summary; null: the artifact holds none; [CiArtifactsException]: it is not valid. */
    fun coverageSummary(): CoverageReport? = summary.invoke()

    /**
     * The times of the tests, summed over every `TEST-*.xml` of the artifact; null: it holds none; [CiArtifactsException]: one of
     * them is not valid, or they hold too many tests. The JUnit files are read when the artifact is, whoever asks: the bytes are
     * not kept.
     */
    fun testTimes(): TestTimes? = times.invoke()

    internal companion object {
        /** The parts of [artifact]; [CiArtifactsException] when it is not a readable zip or is over a bound. */
        fun of(artifact: CiArtifact): ArtifactReports {
            val tally = TestTimesTally()
            val files = ArtifactZip.read(artifact.bytes, tally::wants, tally::add)
            return ArtifactReports(
                artifact.run,
                kept { files.kover?.let(KoverReport::parse) },
                kept { files.coverageSummary?.let(CoverageSummary::parse) },
                kept { if (files.junitSuites == 0) null else tally.result() },
            )
        }

        /**
         * [read] now; what it answers, or the [CiArtifactsException] it throws, again every time the function is called. The
         * failure is kept as a fresh exception of the same message and NO cause: what is kept lives for the run, and a cause (a
         * parser's, a serializer's) can hold what the parser read.
         */
        private fun <T> kept(read: () -> T): () -> T {
            val value = try {
                Result.success(read())
            } catch (e: CiArtifactsException) {
                Result.failure(CiArtifactsException(e.message))
            }
            return { value.getOrThrow() }
        }
    }
}
