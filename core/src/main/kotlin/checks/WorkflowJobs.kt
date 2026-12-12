package ch.nokillswit.anubis.checks

import com.charleskorn.kaml.AnchorsAndAliases
import com.charleskorn.kaml.Yaml
import com.charleskorn.kaml.YamlConfiguration
import com.charleskorn.kaml.YamlMap
import com.charleskorn.kaml.YamlNode
import com.charleskorn.kaml.YamlPathSegment
import com.charleskorn.kaml.YamlScalar

private const val EXPRESSION_START = "\${{"
private val EXPRESSION = Regex("""\$\{\{.*?}}""")

/** A workflow file that cannot be read as GitHub Actions: not YAML, or without jobs. One line, with the file. */
class InvalidWorkflow(val reason: String, cause: Throwable? = null) : IllegalArgumentException(reason, cause)

/** What a job's `timeout-minutes` says. */
sealed interface TimeOut {
    /** A positive number of minutes. */
    data class Minutes(val value: Double) : TimeOut

    /** None declared: GitHub's default applies, [WorkflowJobs.DEFAULT_MINUTES]. */
    data object Missing : TimeOut

    /** Not known without running the workflow: an expression, a number not positive, a merge key, a workflow not in the repo. */
    data class Unknown(val reason: String) : TimeOut
}

/**
 * One job of a workflow as the GitHub jobs API will name it: [name] is that name as a template (an expression such as
 * `${{ matrix.os }}` stands for any text), [matrix] whether the job fans out into legs, which the API names `<name> (<values>)`.
 * Every leg of a matrix job has the job's own [timeout]. [path] and [line] point at the job's key (the callee's, for a job of a
 * reusable workflow).
 */
data class WorkflowJob(val name: String, val timeout: TimeOut, val matrix: Boolean, val path: String, val line: Int) {
    /** Whether the name has an expression in it, so only [pattern] can match it. */
    val dynamic: Boolean get() = name.contains(EXPRESSION_START)

    /** Whether the name has text besides expressions: a name made only of expressions (`${{ matrix.os }}`) could be any job's. */
    val literal: Boolean get() = name.replace(EXPRESSION, "").isNotBlank()

    /** The names the API gives this job: the template, and the legs of a matrix job (`<name> (<values>)`). */
    val pattern: Regex by lazy {
        val literal = name.split(EXPRESSION).joinToString(".+") { Regex.escape(it) }
        Regex(if (matrix) "$literal(?: \\(.+\\))?" else literal)
    }
}

/**
 * The jobs of one workflow file and their time-outs (DESIGN.md M2-4), read as YAML without running anything: `jobs.<id>` has
 * the display name (`name`, else the id; `<caller> / <callee job>` for a job that calls a local reusable workflow, read from the
 * repo too, one level deep) and `timeout-minutes`. [find] maps the name the API reports for a job of a run to its declaration.
 */
class WorkflowJobs(val path: String, val jobs: List<WorkflowJob>) {
    /**
     * The job the API's [name] belongs to: a job of exactly that name first, else the first whose template matches it. A
     * template with no literal text (only expressions, such as `${{ matrix.os }}`, which reads as `.+`) is never that fallback:
     * it would claim any name no job declares, so such a name is not declared (null).
     */
    fun find(name: String): WorkflowJob? = jobs.firstOrNull { !it.dynamic && !it.matrix && it.name == name }
        ?: jobs.firstOrNull { it.literal && it.pattern.matches(name) }

    /**
     * The workflows of one run of a check, read with the repo's files behind [local] (null when a file is not there). A reusable
     * workflow a job calls is read once, whichever jobs call it (a workflow of thousands of jobs each calling a workflow of
     * thousands would build millions of jobs), and the jobs built in all are capped at [MAX_JOBS]: over it the workflow that
     * reached it is [InvalidWorkflow].
     */
    class Reader internal constructor(private val local: (String) -> String?) {
        /** The jobs of each reusable workflow read so far, null for one that is not in the repo. */
        private val callees = HashMap<String, List<WorkflowJob>?>()
        private var built = 0

        /** The jobs of the workflow at [path] with the YAML [text]; a workflow that is not YAML or has no jobs: [InvalidWorkflow]. */
        fun parse(path: String, text: String): WorkflowJobs = WorkflowJobs(path, jobsOf(path, text, true))

        private fun jobsOf(path: String, text: String, follow: Boolean): List<WorkflowJob> {
            YamlGuard.refusal(text, LIMITS)?.let { refuse(YamlGuard.unreadable(path, it)) }
            val root = try {
                yaml.parseToYamlNode(text)
            } catch (expected: Exception) {
                // kaml's own exceptions and the engine's: one reason, whatever the parser calls it, and none of the text it quotes.
                refuse("$path is not valid YAML")
            }
            val jobs = (root as? YamlMap)?.member("jobs")?.value as? YamlMap ?: refuse("$path has no jobs")
            return jobs.entries.flatMap { (id, node) ->
                val job = node as? YamlMap ?: refuse("$path: a job is not a mapping")
                declared(path, id, job, follow)
            }
        }

        private fun declared(path: String, id: YamlScalar, job: YamlMap, follow: Boolean): List<WorkflowJob> {
            val name = job.text("name").takeUnless { it.isBlank() } ?: id.content
            val matrix = (job.member("strategy")?.value as? YamlMap)?.member("matrix") != null
            val uses = job.text("uses")
            return if (uses.isEmpty()) {
                count(path, 1)
                listOf(WorkflowJob(name, timeout(job), matrix, path, id.location.line))
            } else {
                called(path, id, name, uses, follow)
            }
        }

        /** The jobs a caller job stands for: `<caller> / <job>` for each job of the local workflow it calls. */
        private fun called(path: String, id: YamlScalar, caller: String, uses: String, follow: Boolean): List<WorkflowJob> {
            val file = uses.removePrefix(LOCAL).takeIf { uses.startsWith(LOCAL) }
            val callee = if (file == null || !follow) null else callee(file)
            return if (callee == null) {
                val reason = when {
                    !follow -> "a reusable workflow that calls another one is not followed"
                    file == null -> "the reusable workflow $uses is not in this repo"
                    else -> "the reusable workflow $file is not in the repo"
                }
                count(path, 1)
                listOf(WorkflowJob("$caller / $ANY", TimeOut.Unknown(reason), false, path, id.location.line))
            } else {
                count(path, callee.size)
                callee.map { it.copy(name = "$caller / ${it.name}") }
            }
        }

        /** The jobs of the reusable workflow at [file], read once; null when the repo has none. */
        private fun callee(file: String): List<WorkflowJob>? {
            if (!callees.containsKey(file)) callees[file] = local(file)?.let { jobsOf(file, it, false) }
            return callees[file]
        }

        private fun count(path: String, jobs: Int) {
            built += jobs
            if (built > MAX_JOBS) refuse("$path would have more than $MAX_JOBS jobs, counting those of the reusable workflows it calls")
        }
    }

    companion object {
        /** GitHub's time-out for a job that declares none. */
        const val DEFAULT_MINUTES = 360.0

        /**
         * The most jobs a run of the check builds, those a reusable workflow stands for counted at every job that calls it. The
         * family's workflows have 9 jobs at most and 41 jobs that call a workflow in all.
         */
        const val MAX_JOBS = 2_000

        private const val ANY = "\${{ any }}"
        private const val LOCAL = "./"
        private const val MERGED = "a merge key (<<) may bring in timeout-minutes, which is not followed"
        /** Anchors and aliases are YAML a workflow may use (`timeout-minutes: &t 9`, `*t`): kaml resolves an alias to its node. */
        private val yaml = Yaml(configuration = YamlConfiguration(anchorsAndAliases = AnchorsAndAliases.Permitted()))

        /**
         * What [YamlGuard] holds a workflow to here: `ci-job-times` is a released check and keeps its own alias limit (kaml's own
         * 100), so only what no real workflow has is refused: a directive, an explicit tag, more than 200 anchors and aliases
         * together (kaml counts the aliases, weighted, not the anchors, so a file of over 200 anchors and few aliases is refused
         * now, which kaml would read), more than 32 levels of nesting, a tree estimated over 64 MiB (what the nodes written and the
         * nodes the aliases and merges copy come to: the hourly run shares the runner's heap), a map of over 1,000 entries, maps
         * that cost over 20,000,000 units to build, a line over 64 KiB, and a text over 3 Mi code points. That last is kaml's
         * own limit for a document, so the 4 MiB bound of [ManifestFiles.MAX_BYTES] is, for a workflow, about 3 MiB.
         */
        private val LIMITS = YamlLimits(anchorsAndAliases = YamlGuard.MAX_ANCHORS_AND_ALIASES_OF_JOBS)

        /**
         * The jobs of the workflow at [path] with the YAML [text]; [local] gives the text of a repo file (null when it is not
         * there), for the reusable workflows a job calls. A workflow that is not YAML or has no jobs: [InvalidWorkflow]. A reader
         * of one workflow; the workflows of one run of a check share a [reader].
         */
        fun parse(path: String, text: String, local: (String) -> String?): WorkflowJobs = reader(local).parse(path, text)

        /**
         * A reader for the workflows of one run of a check: a reusable workflow is read once, whoever calls it, and the jobs built
         * are capped.
         */
        fun reader(local: (String) -> String?): Reader = Reader(local)

        /**
         * The job's `timeout-minutes`. kaml resolves a merge key (`<<: *base`) by adding the merged entries to the mapping, with
         * a merge step in the path of their keys, and the job's own entries win. GitHub does not take a merge key as a given, so
         * a job that merges is [TimeOut.Unknown] unless it sets `timeout-minutes` itself: never [TimeOut.Missing].
         */
        private fun timeout(job: YamlMap): TimeOut {
            val entry = job.member("timeout-minutes")
            return when {
                entry == null -> if (job.merges()) TimeOut.Unknown(MERGED) else TimeOut.Missing
                entry.key.merged() -> TimeOut.Unknown(MERGED)
                else -> {
                    val minutes = (entry.value as? YamlScalar)?.content.orEmpty().toDoubleOrNull()
                    if (minutes != null && minutes.isFinite() && minutes > 0) {
                        TimeOut.Minutes(minutes)
                    } else {
                        TimeOut.Unknown("timeout-minutes is not a positive number")
                    }
                }
            }
        }

        private fun YamlMap.merges(): Boolean = entries.keys.any { it.merged() }

        private fun YamlNode.merged(): Boolean = path.segments.any { it is YamlPathSegment.Merge }

        private fun refuse(reason: String, cause: Throwable? = null): Nothing = throw InvalidWorkflow(reason, cause)

        /** The scalar [name] of the map as text, empty when it has none. */
        private fun YamlMap.text(name: String): String = (member(name)?.value as? YamlScalar)?.content.orEmpty()

        private fun YamlMap.member(name: String): Map.Entry<YamlScalar, YamlNode>? = entries.entries.firstOrNull { it.key.content == name }
    }
}
