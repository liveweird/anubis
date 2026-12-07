package ch.nokillswit.anubis.engine

import ch.nokillswit.anubis.model.Baselines
import ch.nokillswit.anubis.model.CheckContext
import ch.nokillswit.anubis.model.CheckOutcome
import ch.nokillswit.anubis.model.CheckResult
import ch.nokillswit.anubis.model.PackResult
import ch.nokillswit.anubis.model.ReadsRepo
import ch.nokillswit.anubis.model.RepoSource
import ch.nokillswit.anubis.model.Run
import ch.nokillswit.anubis.model.RunId
import ch.nokillswit.anubis.model.Trait
import ch.nokillswit.anubis.model.oneLine
import ch.nokillswit.anubis.workspace.Workspace
import java.security.SecureRandom
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/**
 * Executes a [Plan] into a [Run] (DESIGN.md §4.2): per repo, every check the plan's packs need runs once, then each pack is
 * evaluated over those results. Repos run one after another; checks within a repo run in parallel ([CheckRuntime]).
 *
 * Applicability (M2-1): a pack may say a check applies only to repos with certain traits (`Pack.appliesTo`). The repo's files
 * come from [workspace] and its traits from the facts, once per repo and only when some pack of the repo says so, or a check of
 * the repo reads its files (`ReadsRepo`): a run whose packs have no `appliesTo` and whose checks read nothing never opens
 * the workspace. Each result names the commit the repo was read at, when the workspace was opened. A check runs once per repo, if
 * it applies in at least one pack; in a pack where it does not, its thresholds are not applicable. When the repo cannot be
 * read, a check with an `appliesTo` has failed in that pack (an `ERROR`), and the checks without one still run.
 */
class Assessor(
    private val runtime: CheckRuntime,
    private val anubisVersion: String,
    private val clock: Clock = Clock.systemUTC(),
    private val workspace: Workspace,
    private val newRunId: (Instant) -> RunId = ::randomRunId,
) {
    /** The run of [plan]; its ratchet thresholds are judged against [baselines] (M2-2), which the caller read for `plan.ratchets`. */
    fun run(plan: Plan, baselines: Baselines = Baselines.NONE): Run {
        val startedAt = clock.instant()
        val results = plan.repos.flatMap { assess(it, baselines) }
        return Run(newRunId(startedAt), anubisVersion, startedAt, clock.instant(), results)
    }

    /** Whether one check applies to the repo in one pack. */
    private sealed interface Gate {
        data object Open : Gate

        /** The check does not apply: the traits the repo lacks, as the reason. */
        data class Closed(val reason: String) : Gate

        /** The repo could not be read, so it is not known whether the check applies. */
        data class Unknown(val reason: String) : Gate
    }

    private fun assess(repoPlan: RepoPlan, baselines: Baselines): List<PackResult> {
        val repo = repoPlan.repo
        val reads = repoPlan.packs.any { it.appliesTo.isNotEmpty() } || repoPlan.checks.any { it is ReadsRepo }
        val lazySource = if (reads) LazyRepoSource(workspace, repo) else null
        val source: RepoSource = lazySource ?: RepoSource.None
        // Lazy, so a run without any appliesTo or any check that reads the repo never opens it.
        val traits by lazy { runCatching { source.facts.traits } }
        val gates = repoPlan.packs.associateWith { pack -> pack.checks.associateWith { gate(pack.appliesTo[it], traits) } }
        val toRun = repoPlan.checks.filter { check -> gates.values.any { it[check.id] == Gate.Open } }
        val measured = runtime.runAll(CheckContext(repo, source), toRun).associateBy { it.check }
        // After the checks ran, and only asked of a workspace that was opened: naming the commit never opens one.
        val commit = lazySource?.openedCommit
        return repoPlan.packs.map { pack ->
            val packGates = gates.getValue(pack)
            val results = pack.checks.mapNotNull { id ->
                when (val gate = packGates.getValue(id)) {
                    is Gate.Unknown -> CheckResult(id, CheckOutcome.failed(gate.reason), 0)
                    is Gate.Closed -> null
                    else -> measured.getValue(id)
                }
            }
            val closed = packGates.filterValues { it is Gate.Closed }.mapValues { (it.value as Gate.Closed).reason }
            Evaluator.evaluate(repo, pack, results, closed, baselines).copy(commit = commit)
        }
    }

    private fun gate(required: Set<Trait>?, traits: Result<Set<Trait>>): Gate = if (required == null) {
        Gate.Open
    } else {
        traits.fold(
            onSuccess = { have ->
                val missing = required.filterNot { it in have }
                if (missing.isEmpty()) Gate.Open else Gate.Closed("needs ${missing.map { it.id }.sorted().joinToString()}")
            },
            onFailure = { Gate.Unknown("the repo cannot be read: ${it.oneLine()}") },
        )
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
