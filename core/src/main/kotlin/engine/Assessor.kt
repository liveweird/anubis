package ch.nokillswit.anubis.engine

import ch.nokillswit.anubis.model.CheckContext
import ch.nokillswit.anubis.model.Run
import ch.nokillswit.anubis.model.RunId
import java.security.SecureRandom
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/**
 * Executes a [Plan] into a [Run] (DESIGN.md §4.2): per repo, every check the plan's packs need runs once, then each pack is
 * evaluated over those results. Repos run one after another; checks within a repo run in parallel ([CheckRuntime]).
 */
class Assessor(
    private val runtime: CheckRuntime,
    private val anubisVersion: String,
    private val clock: Clock = Clock.systemUTC(),
    private val newRunId: (Instant) -> RunId = ::randomRunId,
) {
    fun run(plan: Plan): Run {
        val startedAt = clock.instant()
        val results = plan.repos.flatMap { repoPlan ->
            val checkResults = runtime.runAll(CheckContext(repoPlan.repo), repoPlan.checks)
            repoPlan.packs.map { pack -> Evaluator.evaluate(repoPlan.repo, pack, checkResults) }
        }
        return Run(newRunId(startedAt), anubisVersion, startedAt, clock.instant(), results)
    }

    companion object {
        private const val SUFFIX_BYTES = 3
        private val STAMP = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC)
        private val random = SecureRandom()

        /** `anubis-<UTC start, to the second>-<6 hex digits>`: sortable by time, unique across runs started the same second. */
        fun randomRunId(startedAt: Instant): RunId {
            val suffix = ByteArray(SUFFIX_BYTES).also(random::nextBytes).joinToString("") { "%02x".format(it) }
            return RunId("anubis-${STAMP.format(startedAt)}-$suffix")
        }
    }
}
