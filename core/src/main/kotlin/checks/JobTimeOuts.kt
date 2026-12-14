package ch.nokillswit.anubis.checks

import ch.nokillswit.anubis.github.AttemptJob
import ch.nokillswit.anubis.github.GitHub
import ch.nokillswit.anubis.github.GitHubRepo
import java.time.Duration

/**
 * Whether a job GitHub concluded `cancelled` was cut by its own `timeout-minutes` (DESIGN.md M2-5b, `flake-rate-v2`). The API
 * says `cancelled` for both a cut time-out and a run a newer push cancelled; the two differ in how long the job ran: a time-out
 * is a job that ran for as long as its limit (the job's `timeout-minutes`, or GitHub's [WorkflowJobs.DEFAULT_MINUTES] when it
 * declares none), a cancellation almost never is. The limit is read from the workflow file at the commit the run built
 * ([WorkflowJobs], as `ci-job-times` reads it from a snapshot), never from the default branch's, whose limits may have moved.
 *
 * The reads are one request each and counted: a workflow once for each commit, and the reusable workflows it calls; at most
 * [MAX_READS] in all. A limit that cannot be read (the file is not there, is not a workflow, declares no such job, has an
 * expression or a merge key for its time-out, or the reads are spent) is [Reading.unread], never a guess.
 */
internal class JobTimeOuts(private val github: GitHub, private val repo: GitHubRepo) {
    /** A job a time-out cut: the job and the whole minutes it ran. */
    data class Cut(val job: AttemptJob, val minutes: Long)

    /** What was read of the jobs of one run: those a time-out [cut], and why for each cancelled job that ran whose limit is not known. */
    class Reading(val cut: List<Cut>, val unread: List<String>)

    private sealed interface Declared {
        class Found(val jobs: WorkflowJobs) : Declared

        class Unread(val reason: String) : Declared
    }

    private class ReadsSpent : RuntimeException()

    private val workflows = HashMap<Pair<String, String>, Declared>()
    private var reads = 0

    /**
     * Of [jobs], the cancelled ones that ran (a job that was queued and cancelled before a step started has no `ran`, and could
     * not time out), as the jobs of the workflow at [path] in the commit [sha] declare them.
     */
    fun read(path: String, sha: String, jobs: List<AttemptJob>): Reading {
        val ran = jobs.mapNotNull { job -> job.ran?.takeIf { job.conclusion == CANCELLED && !it.isZero }?.let { job to it } }
        if (ran.isEmpty()) return Reading(emptyList(), emptyList())
        val declared = workflow(path, sha)
        val cut = mutableListOf<Cut>()
        val unread = mutableListOf<String>()
        ran.forEach { (job, took) ->
            when (val limit = limit(declared, path, job.name)) {
                is Limit.Unknown -> unread += "${job.name}: ${limit.reason}"
                is Limit.Known -> if (took >= limit.limit) cut += Cut(job, took.toMinutes())
            }
        }
        return Reading(cut, unread)
    }

    private sealed interface Limit {
        class Known(val limit: Duration) : Limit

        class Unknown(val reason: String) : Limit
    }

    private fun limit(declared: Declared, path: String, name: String): Limit = when (declared) {
        is Declared.Unread -> Limit.Unknown(declared.reason)
        is Declared.Found -> when (val timeout = declared.jobs.find(name)?.timeout) {
            null -> Limit.Unknown("no job of $path has that name (a name made only of expressions cannot be matched)")
            is TimeOut.Minutes -> Limit.Known(minutes(timeout.value))
            is TimeOut.Missing -> Limit.Known(minutes(WorkflowJobs.DEFAULT_MINUTES))
            is TimeOut.Unknown -> Limit.Unknown(timeout.reason)
        }
    }

    private fun minutes(value: Double): Duration = Duration.ofMillis((value * MILLIS_A_MINUTE).toLong())

    private fun workflow(path: String, sha: String): Declared = workflows.getOrPut(path to sha) {
        try {
            val text = file(path, sha)
            when {
                text == null -> Declared.Unread("$path is not in the repo at ${sha.take(SHA_SHOWN)}")
                text.length > ManifestFiles.MAX_WORKFLOW_BYTES -> Declared.Unread("$path is over $MAX_WORKFLOW_BYTES bytes")
                else -> Declared.Found(WorkflowJobs.parse(path, text) { callee -> file(callee, sha) })
            }
        } catch (e: InvalidWorkflow) {
            Declared.Unread(e.reason)
        } catch (expected: ReadsSpent) {
            Declared.Unread("the $MAX_READS workflow files the check reads of a repo are read already")
        }
    }

    private fun file(path: String, sha: String): String? {
        if (reads >= MAX_READS) throw ReadsSpent()
        reads++
        return github.file(repo, path, sha)
    }

    companion object {
        /** The most workflow files read of one repo in a run: a workflow and its reusable workflows for each commit looked at. */
        const val MAX_READS = 60

        private const val MAX_WORKFLOW_BYTES = ManifestFiles.MAX_WORKFLOW_BYTES
        private const val CANCELLED = "cancelled"
        private const val SHA_SHOWN = 7
        private const val MILLIS_A_MINUTE = 60_000.0
    }
}
