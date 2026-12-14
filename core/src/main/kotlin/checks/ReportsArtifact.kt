package ch.nokillswit.anubis.checks

import ch.nokillswit.anubis.ci.CiRun
import ch.nokillswit.anubis.ci.REPORTS_ARTIFACT
import ch.nokillswit.anubis.model.Direction
import ch.nokillswit.anubis.model.Finding
import ch.nokillswit.anubis.model.Measurement
import ch.nokillswit.anubis.model.Provenance
import ch.nokillswit.anubis.model.Severity
import java.time.Clock
import java.time.Duration
import java.util.Locale

/**
 * What the checks that read the artifact `anubis-reports` ([CiCoverage], [CiTestTimes]) say alike: where a measurement comes from
 * (the provenance, the run, the age), and the sentences for an artifact that is not served, holds nothing or is not read to the end.
 */
internal object ReportsArtifact {
    /** The text of the `ERROR` of a repo whose successful default-branch runs have no such artifact. */
    const val NONE = "no successful default-branch run has an $REPORTS_ARTIFACT artifact"
    private const val MILLIS_PER_DAY = 86_400_000.0
    private const val SHORT_SHA = 12

    /** The provenance of what [ci] served. */
    fun provenance(ci: String): Provenance = Provenance("$ci-artifact", "$REPORTS_ARTIFACT-1")

    /** The text of the `ERROR` of a repo [address] that the CI does not serve. */
    fun notServed(address: String): String = "$address is not a repo of a CI Anubis reads artifacts from"

    /** How many days before [clock]'s now [run]'s artifact was uploaded; 0 for one from the future. */
    fun ageDays(run: CiRun, clock: Clock): Double = maxOf(Duration.between(run.createdAt, clock.instant()).toMillis() / MILLIS_PER_DAY, 0.0)

    /** The measurement of an artifact's age. */
    fun age(days: Double): Measurement = Measurement("artifact_age_days", days, "days", Direction.LOWER_IS_BETTER)

    /** The finding that names [run] and its [ageDays]; [what] is what was measured from it, with a trailing space, or empty. */
    fun measuredFrom(run: CiRun, ageDays: Double, what: String): Finding = Finding(
        REPORTS_ARTIFACT,
        null,
        Severity.LOW,
        "${what}measured from run ${run.id} (commit ${run.sha.take(SHORT_SHA)}, uploaded ${run.createdAt}, " +
            "${String.format(Locale.ROOT, "%.1f", ageDays)} days ago): ${run.url}",
    )

    /** Why the artifacts of [runs] (the newest first) do not hold [file]. */
    fun holdsNo(runs: List<CiRun>, file: String): String =
        if (runs.size == 1) {
            "the artifact of run ${runs.single().id} holds no $file"
        } else {
            "none of the ${runs.size} newest artifacts (runs ${runs.joinToString { it.id.toString() }}) holds $file"
        }

    /** The finding that the look through older artifacts ended for [why]. */
    fun stopped(why: String): Finding =
        Finding(REPORTS_ARTIFACT, null, Severity.LOW, "the look through older artifacts stopped: $why")
}
