package ch.nokillswit.anubis.report

import ch.nokillswit.anubis.model.CheckResult
import ch.nokillswit.anubis.model.Finding
import ch.nokillswit.anubis.model.Measurement
import ch.nokillswit.anubis.model.PackResult
import ch.nokillswit.anubis.model.Run
import ch.nokillswit.anubis.model.ThresholdResult
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * The machine-readable report of a run (`anubis run --format json`): everything the text report shows, and every finding. The
 * shape is versioned by [JsonRunReport.format]; a breaking change bumps it. v3 (M2-2) adds the bound kind `RATCHET` and makes a
 * bound's `value` nullable: it is the limit the value was judged against, `null` for a ratchet without a baseline yet. v2 (M2-1)
 * adds the verdict `NOT_APPLICABLE`: a pack result's `score` is then `null` when no threshold applies, and `notApplicable` maps
 * each check that does not apply to why. A pack result's `commit` (an additive field of v2, no bump) is the full id of the commit
 * the repo's files were read at, or
 * `null` when the run never opened the repo.
 */
object JsonReport {
    const val FORMAT = "anubis.run.v3"

    private val json = Json {
        prettyPrint = true
        encodeDefaults = true
    }

    fun render(run: Run): String = json.encodeToString(JsonRunReport.serializer(), from(run))

    internal fun from(run: Run) = JsonRunReport(
        format = FORMAT,
        runId = run.id.value,
        anubisVersion = run.anubisVersion,
        startedAt = run.startedAt.toString(),
        finishedAt = run.finishedAt.toString(),
        results = run.results.map(::packResult),
    )

    private fun packResult(result: PackResult) = JsonPackResult(
        repo = JsonRepo(result.repo.name, result.repo.address),
        commit = result.commit,
        pack = result.pack.value,
        verdict = result.verdict.name,
        score = result.score,
        thresholds = result.thresholds.map(::thresholdResult),
        checks = result.checks.map(::checkResult),
        notApplicable = result.notApplicable.entries.associate { it.key.value to it.value },
    )

    private fun thresholdResult(result: ThresholdResult) = JsonThresholdResult(
        measurement = result.threshold.measurement.toString(),
        bound = JsonBound(result.threshold.bound.kind.name, result.limit?.limit),
        value = result.value,
        margin = result.margin,
        outcome = result.outcome.name,
    )

    private fun checkResult(result: CheckResult) = JsonCheckResult(
        check = result.check.value,
        durationMs = result.durationMs,
        error = result.outcome.error,
        provenance = result.outcome.provenance?.let { JsonProvenance(it.source, it.version) },
        measurements = result.outcome.measurements.map(::measurement),
        findings = result.outcome.findings.map(::finding),
    )

    private fun measurement(m: Measurement) = JsonMeasurement(m.name, m.value, m.unit, m.direction.name)

    private fun finding(f: Finding) = JsonFinding(f.path, f.line, f.severity.name, f.message)
}

@Serializable
internal data class JsonRunReport(
    val format: String,
    val runId: String,
    val anubisVersion: String,
    val startedAt: String,
    val finishedAt: String,
    val results: List<JsonPackResult>,
)

@Serializable
internal data class JsonRepo(val name: String, val address: String)

@Serializable
internal data class JsonPackResult(
    val repo: JsonRepo,
    val commit: String?,
    val pack: String,
    val verdict: String,
    val score: Int?,
    val thresholds: List<JsonThresholdResult>,
    val checks: List<JsonCheckResult>,
    val notApplicable: Map<String, String>,
)

@Serializable
internal data class JsonBound(val kind: String, val value: Double?)

@Serializable
internal data class JsonThresholdResult(
    val measurement: String,
    val bound: JsonBound,
    val value: Double?,
    val margin: Double?,
    val outcome: String,
)

@Serializable
internal data class JsonProvenance(val source: String, val version: String)

@Serializable
internal data class JsonCheckResult(
    val check: String,
    val durationMs: Long,
    val error: String?,
    val provenance: JsonProvenance?,
    val measurements: List<JsonMeasurement>,
    val findings: List<JsonFinding>,
)

@Serializable
internal data class JsonMeasurement(val name: String, val value: Double, val unit: String, val direction: String)

@Serializable
internal data class JsonFinding(val path: String, val line: Int?, val severity: String, val message: String)
