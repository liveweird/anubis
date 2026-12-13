package ch.nokillswit.anubis.ci

import java.util.concurrent.ConcurrentHashMap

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
 * map that keeps the looks. Each look has its own monitor, which is taken first and only by the checks that read reports; the memo
 * of GitHub's answers has locks of its own, which are leaves, so the two cannot wait for each other in a cycle. A reader waiting
 * for another's download cannot be interrupted, and its wait is bounded by the HTTP time-outs of the reader that downloads.
 *
 * A [CiArtifactsException] at a position ends the look there for every reader, for the life of the instance (the sequence that threw
 * cannot be resumed, and starting again would download twice); what was read before it stays readable. So does anything else that
 * leaves a step (a check that timed out is cancelled and its thread interrupted inside the download, or an `Error`): the next reader
 * that needs that position is told [CUT_SHORT], never a dead iterator and never a second download. That departs on purpose from the
 * memo of GitHub's answers, which does not keep an interruption: a lazy download there can be asked again, a sequence cannot.
 */
class CiReports(private val artifacts: CiArtifacts) {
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
        val look = looks.computeIfAbsent(address) { Look(artifacts, address) }
        return sequence {
            var index = 0
            while (true) yield(look.at(index++) ?: break)
        }
    }

    companion object {
        /** The artifacts downloaded per repo at most: the newest, and two more to find what it lacks. */
        const val MAX_DOWNLOADS = 3

        /** What a reader is told when an earlier read of the artifacts was cut short. */
        const val CUT_SHORT = "an earlier read of the $REPORTS_ARTIFACT artifact was cut short, and an artifact is not read twice in a run"
    }
}

/** One repo's place in the CI's artifacts: the one iterator, what it gave, and how the look ended. */
private class Look(private val artifacts: CiArtifacts, private val address: String) {
    private val read = mutableListOf<ArtifactReports>()
    private var exhausted = false
    private var failure: CiArtifactsException? = null

    // Opened inside the first step, never while the map creates the look: a failure of the CI is kept like a failed download.
    private val source by lazy { artifacts.recent(address, REPORTS_ARTIFACT).take(CiReports.MAX_DOWNLOADS).iterator() }

    /** The artifact at [index], reading as far as it takes; null when the CI has no more; the CI's failure, when it met one. */
    @Synchronized
    fun at(index: Int): ArtifactReports? {
        while (index >= read.size && !exhausted) {
            failure?.let { throw it }
            // Stands when the step is left by anything but a CI failure.
            failure = CiArtifactsException(CiReports.CUT_SHORT)
            try {
                if (source.hasNext()) read += ArtifactReports.of(source.next()) else exhausted = true
                failure = null
            } catch (e: CiArtifactsException) {
                failure = e
            }
        }
        return read.getOrNull(index)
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
            val files = ArtifactZip.read(artifact.bytes, tally::add)
            return ArtifactReports(
                artifact.run,
                kept { files.kover?.let(KoverReport::parse) },
                kept { files.coverageSummary?.let(CoverageSummary::parse) },
                kept { if (files.junitSuites == 0) null else tally.result() },
            )
        }

        /** [read] now; what it answers, or the [CiArtifactsException] it throws, again every time the function is called. */
        private fun <T> kept(read: () -> T): () -> T {
            val value = try {
                Result.success(read())
            } catch (e: CiArtifactsException) {
                Result.failure(e)
            }
            return { value.getOrThrow() }
        }
    }
}
