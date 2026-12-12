package ch.nokillswit.anubis.checks

import ch.nokillswit.anubis.ci.ArtifactZip
import ch.nokillswit.anubis.ci.CiArtifact
import ch.nokillswit.anubis.ci.CiArtifacts
import ch.nokillswit.anubis.ci.CiArtifactsException
import ch.nokillswit.anubis.ci.CiRun
import ch.nokillswit.anubis.ci.Coverage
import ch.nokillswit.anubis.ci.CoverageReport
import ch.nokillswit.anubis.ci.CoverageSummary
import ch.nokillswit.anubis.ci.KoverReport
import ch.nokillswit.anubis.ci.REPORTS_ARTIFACT
import ch.nokillswit.anubis.model.Check
import ch.nokillswit.anubis.model.CheckContext
import ch.nokillswit.anubis.model.CheckId
import ch.nokillswit.anubis.model.CheckKind
import ch.nokillswit.anubis.model.CheckOutcome
import ch.nokillswit.anubis.model.Direction
import ch.nokillswit.anubis.model.Finding
import ch.nokillswit.anubis.model.Measurement
import ch.nokillswit.anubis.model.Provenance
import ch.nokillswit.anubis.model.Severity
import java.time.Clock
import java.time.Duration
import java.util.Locale

/**
 * The test coverage a repo's own CI measured (DESIGN.md Q11, M2-5), read from the artifact `anubis-reports` of its successful
 * default-branch push runs ([CiArtifacts]; never a pull request's, never built or run by Anubis): the JVM half from Kover's XML
 * (`kover/report.xml`, JaCoCo's format), the web half from vitest's `coverage-summary.json`, each found by file name anywhere in
 * the zip. Measurements: `jvm_line_pct`, `jvm_branch_pct`, `web_line_pct`, `web_branch_pct` (the share covered of the whole
 * project, computed from the counts), and `artifact_age_days`.
 *
 * Each half comes from the newest artifact that holds its file: a docs-only run uploads the web half alone, a failed server build
 * no Kover XML, and the half the newest run lacks is looked for in the runs before it. At most [MAX_DOWNLOADS] artifacts are
 * downloaded per repo (one that holds both halves ends the look); a download serves both halves when it holds both. The age is the
 * older artifact's of those used, and a finding names the run of each. A half found in none of them, or with nothing to count (0
 * of 0), is NOT MEASURED: its measurements are left out, never 0, and a finding says which (so a pack with a bar on it is an
 * `ERROR`, never a pass). A repo whose workflows upload the artifact (the trait `ci-reports`) but whose successful runs have none
 * (or only an expired one), a zip over its bounds, a report that is not valid, or more than one report or summary in a zip (the
 * contract is one of each: summing could count an aggregate twice) is an `ERROR`, never a silent pass; unless the failure is of
 * an artifact after the first and something was read from it: that ends the look there, what was read stays, and a finding says
 * why it stopped.
 */
class CiCoverage(private val artifacts: CiArtifacts, private val clock: Clock) : Check {
    override val id = CheckId("coverage")
    override val kind = CheckKind.TOOL
    override val measures = setOf("jvm_line_pct", "jvm_branch_pct", "web_line_pct", "web_branch_pct", "artifact_age_days")

    private val provenance get() = Provenance("${artifacts.ci}-artifact", "$REPORTS_ARTIFACT-1")

    override fun run(context: CheckContext): CheckOutcome {
        val address = context.repo.address
        if (!artifacts.serves(address)) return CheckOutcome.failed("$address is not a repo of a CI Anubis reads artifacts from", provenance)
        return try {
            measure(artifacts.recent(address, REPORTS_ARTIFACT).take(MAX_DOWNLOADS))
        } catch (e: CiArtifactsException) {
            CheckOutcome.failed(e.message, provenance)
        }
    }

    private fun measure(recent: Sequence<CiArtifact>): CheckOutcome {
        val seen = Seen()
        var stopped: String? = null
        try {
            recent.firstOrNull(seen::add)
        } catch (e: CiArtifactsException) {
            // The first artifact failing is the check's failure; a later, older one failing leaves what was read, said in a finding.
            if (seen.runs.isEmpty()) throw e
            stopped = e.message
        }
        if (seen.runs.isEmpty()) throw CiArtifactsException(NONE)
        val used = listOfNotNull(seen.jvm, seen.web).map { it.run }.distinctBy { it.id }.ifEmpty { listOf(seen.runs.first()) }
        val reading = Reading(seen.runs)
        val measurements = reading.half(seen.jvm, JVM) + reading.half(seen.web, WEB)
        val ages = used.associateWith { maxOf(Duration.between(it.createdAt, clock.instant()).toMillis() / MILLIS_PER_DAY, 0.0) }
        val told = used.map { Finding(REPORTS_ARTIFACT, null, Severity.LOW, told(it, ages.getValue(it), seen, used.size > 1)) }
        val cut = stopped?.let { Finding(REPORTS_ARTIFACT, null, Severity.LOW, "the look through older artifacts stopped: $it") }
        return CheckOutcome(
            measurements + Measurement("artifact_age_days", ages.values.max(), "days", Direction.LOWER_IS_BETTER),
            told + reading.findings + listOfNotNull(cut),
            provenance,
        )
    }

    /** Which run a measurement came from, with its age; with more than one run used, which half each one gave. */
    private fun told(run: CiRun, age: Double, seen: Seen, several: Boolean): String {
        val halves = listOfNotNull(seen.jvm, seen.web).filter { it.run.id == run.id }.map { it.half.label }
        val what = if (several) "the ${halves.joinToString(" and ")} coverage " else ""
        return "${what}measured from run ${run.id} (commit ${run.sha.take(SHORT_SHA)}, uploaded ${run.createdAt}, " +
            "${String.format(Locale.ROOT, "%.1f", age)} days ago): ${run.url}"
    }

    /** One half of the artifact: the prefix of its measurements, its name in a sentence, and the file it comes from. */
    private class Half(val prefix: String, val label: String, val file: String)

    /** A [half]'s report, and the run whose artifact it was read from. */
    private class Sighting(val report: CoverageReport, val run: CiRun, val half: Half)

    /** The artifacts looked at so far, newest first, and the half each of the first that holds one gave. */
    private class Seen {
        val runs = mutableListOf<CiRun>()
        var jvm: Sighting? = null
        var web: Sighting? = null

        /**
         * Reads [artifact] for the halves still missing; true when both are found, so the look ends. All or nothing: an artifact
         * that fails to read leaves [runs] and the halves as they were.
         */
        fun add(artifact: CiArtifact): Boolean {
            val run = artifact.run
            val files = ArtifactZip.read(artifact.bytes)
            val foundJvm = files.kover.takeIf { jvm == null }?.let { Sighting(KoverReport.parse(it), run, JVM) }
            val foundWeb = files.coverageSummary.takeIf { web == null }?.let { Sighting(CoverageSummary.parse(it), run, WEB) }
            runs += run
            jvm = jvm ?: foundJvm
            web = web ?: foundWeb
            return jvm != null && web != null
        }
    }

    /** What the halves say, and what they leave out (a finding each); [runs] are the artifacts that were looked at. */
    private class Reading(private val runs: List<CiRun>) {
        val findings = mutableListOf<Finding>()

        /** The measurements of [half]; a half that is missing, or has no lines or no branches to count, says so in a finding. */
        fun half(sighting: Sighting?, half: Half): List<Measurement> {
            if (sighting == null) {
                findings += Finding(half.file, null, Severity.LOW, "${missing(half.file)}: the ${half.label} coverage is not measured")
                return emptyList()
            }
            return listOfNotNull(
                share(sighting.report.lines, "${half.prefix}_line_pct", "lines", half.file),
                share(sighting.report.branches, "${half.prefix}_branch_pct", "branches", half.file),
            )
        }

        private fun missing(file: String): String =
            if (runs.size == 1) {
                "the artifact of run ${runs.single().id} holds no $file"
            } else {
                "none of the ${runs.size} newest artifacts (runs ${runs.joinToString { it.id.toString() }}) holds $file"
            }

        private fun share(coverage: Coverage?, name: String, what: String, file: String): Measurement? {
            val pct = coverage?.pct
            if (pct == null) {
                findings += Finding(file, null, Severity.LOW, "$file states no $what to count: $name is not measured")
                return null
            }
            return Measurement(name, pct, "pct", Direction.HIGHER_IS_BETTER)
        }
    }

    companion object {
        private const val KOVER = "kover/report.xml"
        private const val SUMMARY = "coverage-summary.json"
        private val JVM = Half("jvm", "JVM", KOVER)
        private val WEB = Half("web", "web", SUMMARY)
        private const val SHORT_SHA = 12

        /** The artifacts downloaded per repo at most: the newest, and two more to find a half it lacks. */
        const val MAX_DOWNLOADS = 3
        private const val MILLIS_PER_DAY = 86_400_000.0
        private const val NONE = "no successful default-branch run has an $REPORTS_ARTIFACT artifact"
    }
}
