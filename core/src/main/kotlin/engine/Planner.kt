package ch.nokillswit.anubis.engine

import ch.nokillswit.anubis.model.Check
import ch.nokillswit.anubis.model.Pack
import ch.nokillswit.anubis.model.PackId
import ch.nokillswit.anubis.model.RepoRef

/** What one repo gets in a run: the packs to evaluate and the checks they need, each check once. */
data class RepoPlan(val repo: RepoRef, val packs: List<Pack>, val checks: List<Check>)

/** A run's plan (DESIGN.md §4.2, component 1), in the order the reports list it. */
data class Plan(val repos: List<RepoPlan>)

/** Why a plan could not be made; the CLI shows [message] as a usage error. */
class PlanException(message: String) : IllegalArgumentException(message)

/**
 * Decides what to run. M1-3 plans an explicit list of repos × packs; the due work from Toadie (`--due`, 6.8) and the known
 * pairs (§7.2) arrive with M1-5 and M2-8, and applicability (`appliesTo`) with M2-1.
 */
class Planner(private val catalog: Catalog) {
    fun plan(repos: List<RepoRef>, packIds: List<PackId>): Plan {
        if (repos.isEmpty()) refuse("name at least one repo")
        if (packIds.isEmpty()) refuse("name at least one pack")
        duplicates(repos.map { it.address })?.let { refuse("repo $it is named twice") }
        duplicates(repos.map { it.name })?.let { refuse("two repos are both called $it; reports could not tell them apart") }
        duplicates(packIds)?.let { refuse("pack $it is named twice") }
        val packs = packIds.map { id ->
            catalog.pack(id) ?: refuse("unknown pack $id; known: ${catalog.packs.joinToString { it.id.value }.ifEmpty { "none" }}")
        }
        val checks = packs.flatMap { it.checks }.distinct().map(catalog::check)
        return Plan(repos.map { RepoPlan(it, packs, checks) })
    }

    private fun refuse(message: String): Nothing = throw PlanException(message)

    private fun <T> duplicates(items: List<T>): T? = items.groupingBy { it }.eachCount().entries.firstOrNull { it.value > 1 }?.key
}
