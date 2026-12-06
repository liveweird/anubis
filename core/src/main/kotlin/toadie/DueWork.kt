package ch.nokillswit.anubis.toadie

import ch.nokillswit.anubis.engine.Plan
import ch.nokillswit.anubis.engine.Planner
import ch.nokillswit.anubis.model.PackId
import ch.nokillswit.anubis.model.RepoRef

/** A record a result goes to: the rule (ADR key) and Toadie's id of the entity, both from 6.8. */
data class Target(val rule: String, val entityId: Long)

/**
 * What 6.8 says is due, as a [plan] to run, and for each (repo address, pack) the [targets] its result is reported to (one
 * assessment may serve several rules carrying the same pack id). [notes] are the due items that cannot be assessed.
 */
class DueWork(val plan: Plan, val targets: Map<Pair<String, PackId>, List<Target>>, val notes: List<String>) {
    companion object {
        /**
         * Polls 6.8 once per pack id in [packIds] (DESIGN.md §4.0, step 2) and plans each repo with the packs due for it. What
         * cannot be assessed becomes a note and the rest goes ahead: a pack Toadie refuses to answer for (a key not bound to it
         * yet), an entity without an `https://` repository address, or a repo whose name another due repo already has (the
         * reports could not tell them apart).
         */
        fun poll(toadie: Toadie, planner: Planner, packIds: List<PackId>, limit: Int = Toadie.MAX_ROWS): DueWork {
            val notes = mutableListOf<String>()
            val repos = linkedMapOf<String, RepoRef>()
            val targets = linkedMapOf<Pair<String, PackId>, MutableList<Target>>()
            for (packId in packIds) {
                val items = try {
                    toadie.due(packId, limit)
                } catch (e: ToadieException) {
                    notes += "$packId: ${e.message}"
                    continue
                }
                if (items.size == limit) notes += "$packId: $limit items, the most one poll returns; the rest are due next time"
                for (item in items) {
                    val repo = repoOf(item, repos, notes) ?: continue
                    repos[repo.address] = repo
                    val list = targets.getOrPut(repo.address to packId) { mutableListOf() }
                    val target = Target(item.rule, item.entity.id)
                    if (target !in list) list += target
                }
            }
            val perRepo = repos.values.map { repo -> repo to packIds.filter { (repo.address to it) in targets } }
            return DueWork(planner.plan(perRepo), targets, notes)
        }

        /** The repo a due item names, or null (and a note) when it cannot be assessed beside the [known] ones. */
        private fun repoOf(item: DueItem, known: Map<String, RepoRef>, notes: MutableList<String>): RepoRef? {
            val entity = item.entity
            val who = "${item.rule}: ${entity.blueprint}:${entity.identifier} (id ${entity.id})"
            val repository = entity.repository
            // 6.8 gives a repository as https://host/path; anything else would be taken for a path on this machine.
            val repo = repository?.takeIf { it.startsWith("https://") }?.let { runCatching { RepoRef.of(it) }.getOrNull() }
            val twin = repo?.let { r -> known.values.firstOrNull { it.name == r.name && it.address != r.address } }
            val problem = when {
                repository == null -> "has no repository"
                repo == null -> "has the repository '$repository', which is not an https address of a repo"
                twin != null -> "has the repository ${repo.address}, named ${repo.name} like ${twin.address}, which is due too"
                else -> null
            }
            if (problem != null) notes += "$who $problem, so it cannot be assessed"
            return repo.takeIf { problem == null }
        }
    }
}
