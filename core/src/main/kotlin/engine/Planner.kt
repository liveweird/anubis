package ch.nokillswit.anubis.engine

import ch.nokillswit.anubis.model.BaselineKey
import ch.nokillswit.anubis.model.Bound
import ch.nokillswit.anubis.model.Check
import ch.nokillswit.anubis.model.Pack
import ch.nokillswit.anubis.model.PackId
import ch.nokillswit.anubis.model.RepoRef

/** What one repo gets in a run: the packs to evaluate and the checks they need, each check once. */
data class RepoPlan(val repo: RepoRef, val packs: List<Pack>, val checks: List<Check>)

/** A run's plan (DESIGN.md §4.2, component 1), in the order the reports list it. */
data class Plan(val repos: List<RepoPlan>) {
    /** The baseline of every ratchet threshold of every pack over every repo (C9): what the run reads, before it judges. */
    val ratchets: Set<BaselineKey> = repos.flatMap { plan ->
        plan.packs.flatMap { pack ->
            pack.thresholds.filter { it.bound is Bound.Ratchet }.map { BaselineKey(plan.repo.address, pack.id, it.measurement) }
        }
    }.toSet()
}

/** Why a plan could not be made; the CLI shows [message] as a usage error. */
class PlanException(message: String) : IllegalArgumentException(message)

/**
 * Decides what to run: an explicit list of repos × packs, or each repo with its own packs (the due work from Toadie, 6.8,
 * M1-5). The known pairs (§7.2) join the due work in `DueWork.withKnown` (M2-8), which hands this planner the result.
 * Applicability (`appliesTo`, M2-1) is not planned here: the plan lists every check of every pack, and the [Assessor] decides per
 * repo which of them apply.
 */
class Planner(private val catalog: Catalog) {
    /** Every pack over every repo (`anubis run --repo … --pack …`). */
    fun plan(repos: List<RepoRef>, packIds: List<PackId>): Plan {
        if (repos.isEmpty()) refuse("name at least one repo")
        if (packIds.isEmpty()) refuse("name at least one pack")
        return plan(repos.map { it to packIds })
    }

    /** Each repo with its own packs (the due work of 6.8, where each pack names its own repos); may be empty. */
    fun plan(targets: List<Pair<RepoRef, List<PackId>>>): Plan {
        duplicates(targets.map { it.first.address })?.let { refuse("repo $it is named twice") }
        duplicates(targets.map { it.first.name })?.let { refuse("two repos are both called $it; reports could not tell them apart") }
        return Plan(
            targets.map { (repo, packIds) ->
                val twice = duplicates(packIds)
                if (twice != null) refuse("pack $twice is named twice")
                val packs = packIds.map { id -> catalog.pack(id) ?: refuse(unknownPack(id)) }
                RepoPlan(repo, packs, packs.flatMap { it.checks }.distinct().map(catalog::check))
            },
        )
    }

    /** The message for a pack the catalog does not have, with the ones it does. */
    fun unknownPack(id: PackId): String = "unknown pack $id; known: ${catalog.packs.joinToString { it.id.value }.ifEmpty { "none" }}"

    private fun refuse(message: String): Nothing = throw PlanException(message)

    private fun <T> duplicates(items: List<T>): T? = items.groupingBy { it }.eachCount().entries.firstOrNull { it.value > 1 }?.key
}
