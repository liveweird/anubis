package ch.nokillswit.anubis.checks

import ch.nokillswit.anubis.ci.ArtifactReports
import ch.nokillswit.anubis.ci.CiArtifactsException
import ch.nokillswit.anubis.ci.CiReports
import ch.nokillswit.anubis.ci.CiRun
import ch.nokillswit.anubis.ci.Coverage
import ch.nokillswit.anubis.ci.CoverageReport
import ch.nokillswit.anubis.model.Check
import ch.nokillswit.anubis.model.CheckContext
import ch.nokillswit.anubis.model.CheckId
import ch.nokillswit.anubis.model.CheckKind
import ch.nokillswit.anubis.model.CheckOutcome
import ch.nokillswit.anubis.model.Direction
import ch.nokillswit.anubis.model.Finding
import ch.nokillswit.anubis.model.Measurement
import ch.nokillswit.anubis.model.Severity
import java.time.Clock

/**
 * The test coverage a repo's own CI measured (DESIGN.md Q11, M2-5), read from the artifact `anubis-reports` of its successful
 * default-branch push runs ([CiReports]; never a pull request's, never built or run by Anubis): the JVM half from Kover's XML
 * (`kover/report.xml`, JaCoCo's format), the web half from vitest's `coverage-summary.json`, each found by file name anywhere in
 * the zip. Measurements: `jvm_line_pct`, `jvm_branch_pct`, `web_line_pct`, `web_branch_pct` (the share covered of the whole
 * project, computed from the counts), and `artifact_age_days`.
 *
 * Each half comes from the newest artifact that holds its file: a docs-only run uploads the web half alone, a failed server build
 * no Kover XML, and the half the newest run lacks is looked for in the runs before it. At most [CiReports.MAX_DOWNLOADS] artifacts
 * are downloaded per repo (one that holds both halves ends the look); a download serves both halves when it holds both. The
 * artifacts are read through [CiReports], shared with [CiTestTimes]: each is read once a run. The age is the older artifact's of
 * those used, and a finding names the run of each. A half found in none of them, or with nothing to count (0
 * of 0), is NOT MEASURED: its measurements are left out, never 0, and a finding says which (so a pack with a bar on it is an
 * `ERROR`, never a pass). A repo whose workflows upload the artifact (the trait `ci-reports`) but whose successful runs have none
 * (or only an expired one), a zip over its bounds, a report that is not valid, or more than one report or summary in a zip (the
 * contract is one of each: summing could count an aggregate twice) is an `ERROR`, never a silent pass; unless the failure is of
 * an artifact after the first and something was read from it: that ends the look there, what was read stays, and a finding says
 * why it stopped.
 */
class CiCoverage(private val reports: CiReports, private val clock: Clock) : Check {
    override val id = ID
    override val kind = CheckKind.TOOL
    override val measures = setOf("jvm_line_pct", "jvm_branch_pct", "web_line_pct", "web_branch_pct", "artifact_age_days")

    private val provenance get() = ReportsArtifact.provenance(reports.ci)

    override fun run(context: CheckContext): CheckOutcome {
        val address = context.repo.address
        if (!reports.serves(address)) return CheckOutcome.failed(ReportsArtifact.notServed(address), provenance)
        return try {
            measure(reports.recent(address))
        } catch (e: CiArtifactsException) {
            CheckOutcome.failed(e.message, provenance)
        }
    }

    private fun measure(recent: Sequence<ArtifactReports>): CheckOutcome {
        val seen = Seen()
        var stopped: String? = null
        try {
            recent.firstOrNull(seen::add)
        } catch (e: CiArtifactsException) {
            // The first artifact failing is the check's failure; a later, older one failing leaves what was read, said in a finding.
            if (seen.runs.isEmpty()) throw e
            stopped = e.message
        }
        if (seen.runs.isEmpty()) throw CiArtifactsException(ReportsArtifact.NONE)
        val used = listOfNotNull(seen.jvm, seen.web).map { it.run }.distinctBy { it.id }.ifEmpty { listOf(seen.runs.first()) }
        val reading = Reading(seen.runs)
        val measurements = reading.half(seen.jvm, JVM) + reading.half(seen.web, WEB)
        val ages = used.associateWith { ReportsArtifact.ageDays(it, clock) }
        val told = used.map { ReportsArtifact.measuredFrom(it, ages.getValue(it), told(it, seen, used.size > 1)) }
        val cut = stopped?.let(ReportsArtifact::stopped)
        return CheckOutcome(
            measurements + ReportsArtifact.age(ages.values.max()),
            told + reading.findings + listOfNotNull(cut),
            provenance,
        )
    }

    /** With more than one run used, which half [run] gave, to put before "measured from"; otherwise nothing. */
    private fun told(run: CiRun, seen: Seen, several: Boolean): String {
        val halves = listOfNotNull(seen.jvm, seen.web).filter { it.run.id == run.id }.map { it.half.label }
        return if (several) "the ${halves.joinToString(" and ")} coverage " else ""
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
         * Reads [reports] for the halves still missing (a part it holds for a half already found is never asked for); true when both
         * are found, so the look ends. All or nothing: an artifact that fails to read leaves [runs] and the halves as they were.
         */
        fun add(reports: ArtifactReports): Boolean {
            val run = reports.run
            val foundJvm = reports.takeIf { jvm == null }?.kover()?.let { Sighting(it, run, JVM) }
            val foundWeb = reports.takeIf { web == null }?.coverageSummary()?.let { Sighting(it, run, WEB) }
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
                val why = "${ReportsArtifact.holdsNo(runs, half.file)}: the ${half.label} coverage is not measured"
                findings += Finding(half.file, null, Severity.LOW, why)
                return emptyList()
            }
            return listOfNotNull(
                share(sighting.report.lines, "${half.prefix}_line_pct", "lines", half.file),
                share(sighting.report.branches, "${half.prefix}_branch_pct", "branches", half.file),
            )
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
        val ID = CheckId("coverage")
        private const val KOVER = "kover/report.xml"
        private const val SUMMARY = "coverage-summary.json"
        private val JVM = Half("jvm", "JVM", KOVER)
        private val WEB = Half("web", "web", SUMMARY)
    }
}
