package ch.nokillswit.anubis.checks

import ch.nokillswit.anubis.github.AttemptJob

/** A job that broke, as a finding [name]s it, and whether the step it broke at runs tests ([TestSteps]; a step not known does not). */
internal class BrokenJob private constructor(val name: String, step: String?) {
    val inTests = step != null && TestSteps.runsTests(step)

    companion object {
        /** A job that failed, at its first step that did. */
        fun failed(job: AttemptJob) =
            BrokenJob(if (job.failedStep == null) job.name else "${job.name} (${job.failedStep})", job.failedStep)

        /** A job its time-out cut, at the step that was running. */
        fun timedOut(cut: JobTimeOuts.Cut): BrokenJob {
            val step = cut.job.cancelledStep
            val at = if (step == null) "" else "$step, "
            return BrokenJob("${cut.job.name} (${at}timed out after ${cut.minutes} min)", step)
        }

        fun names(broke: List<BrokenJob>) = broke.map { it.name }.distinct().joinToString().ifEmpty { "no job is listed" }
    }
}
