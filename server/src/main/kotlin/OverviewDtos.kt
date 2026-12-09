package ch.nokillswit.anubis.server

import ch.nokillswit.anubis.model.PackId
import ch.nokillswit.anubis.model.RepoRef
import ch.nokillswit.anubis.store.KeptAcceptance
import ch.nokillswit.anubis.store.KeptLatest
import ch.nokillswit.anubis.store.KeptOverview
import ch.nokillswit.anubis.store.KeptPairTrend
import ch.nokillswit.anubis.store.ScorePoint
import kotlinx.serialization.Serializable

// The wire shapes of the overview and the pair trend (the spec's `Overview`, `OverviewCell`, `PairTrend` and `ScorePoint`).

@Serializable
data class OverviewDto(val items: List<OverviewCellDto>, val truncated: Boolean)

@Serializable
data class OverviewCellDto(val runId: String, val at: String, val result: ResultSummaryDto)

@Serializable
data class PairTrendDto(
    val repo: String,
    val name: String,
    val pack: String,
    val items: List<ScorePointDto>,
    val acceptances: List<AcceptanceDto>,
    val page: Int,
    val pageSize: Int,
    val total: Long,
)

@Serializable
data class ScorePointDto(
    val resultId: Long,
    val runId: String,
    val at: String,
    val verdict: String,
    val score: Int?,
    val commit: String?,
)

internal fun KeptOverview.toDto(): OverviewDto = OverviewDto(items = items.map { it.toDto() }, truncated = truncated)

internal fun KeptLatest.toDto(): OverviewCellDto = OverviewCellDto(runId = runId.value, at = at.rfc3339(), result = result.toDto())

internal fun ScorePoint.toDto(): ScorePointDto = ScorePointDto(
    resultId = resultId,
    runId = runId.value,
    at = at.rfc3339(),
    verdict = verdict.name,
    score = score,
    commit = commit,
)

internal fun KeptPairTrend.toDto(
    repo: RepoRef,
    pack: PackId,
    paging: PageRequest,
    acceptances: List<KeptAcceptance>,
): PairTrendDto = PairTrendDto(
    repo = repo.address,
    name = repo.name,
    pack = pack.value,
    items = items.map { it.toDto() },
    acceptances = acceptances.map { it.toDto() },
    page = paging.page,
    pageSize = paging.pageSize,
    total = total,
)
