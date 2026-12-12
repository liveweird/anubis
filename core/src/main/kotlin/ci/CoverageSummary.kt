package ch.nokillswit.anubis.ci

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * The whole-project coverage of vitest's `json-summary` reporter (`coverage-summary.json`): `total.lines` and `total.branches`,
 * each `{ total, covered, skipped, pct }`. The share is computed from `covered` and `total`: `pct` is "Unknown" when there is
 * nothing to count, and is never read. Anything wrong with the file is one constant [CiArtifactsException].
 */
internal object CoverageSummary {
    const val PROBLEM = "the coverage summary in the artifact is not a valid vitest coverage-summary.json"
    private val json = Json { ignoreUnknownKeys = true }

    /** The coverage [summary] states; [CiArtifactsException] when it is no summary, or a count is not one. */
    fun parse(summary: ByteArray): CoverageReport {
        val total = try {
            json.decodeFromString(SummaryDto.serializer(), summary.decodeToString()).total
        } catch (e: IllegalArgumentException) {
            // A SerializationException is one.
            throw CiArtifactsException(PROBLEM, e)
        } ?: throw CiArtifactsException(PROBLEM)
        return CoverageReport(total.lines?.coverage(), total.branches?.coverage())
    }
}

@Serializable
private data class SummaryDto(val total: TotalDto? = null)

@Serializable
private data class TotalDto(val lines: CounterDto? = null, val branches: CounterDto? = null)

@Serializable
private data class CounterDto(val total: Long, val covered: Long) {
    fun coverage(): Coverage {
        if (total < 0 || covered < 0 || covered > total) throw CiArtifactsException(CoverageSummary.PROBLEM)
        return Coverage(covered, total)
    }
}
