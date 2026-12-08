package ch.nokillswit.anubis.toadie

import ch.nokillswit.anubis.engine.Plan
import ch.nokillswit.anubis.engine.Planner
import ch.nokillswit.anubis.model.KnownPair
import ch.nokillswit.anubis.model.PackId
import ch.nokillswit.anubis.model.PairKey
import ch.nokillswit.anubis.model.RepoRef

/** A record a result goes to: the rule (ADR key) and Toadie's id of the entity, both from 6.8. */
data class Target(val rule: String, val entityId: Long)

/**
 * What 6.8 says is due, as a [plan] to run, and for each (repo address, pack) the [targets] its result is reported to (one
 * assessment may serve several rules carrying the same pack id). [notes] are the due items that cannot be assessed; [unbound] are
 * the packs [poll] skipped because Toadie answered 403 (the key is not bound to them), which are no note; [answered] are the packs
 * whose poll Toadie answered (with items or none), the ones whose known pairs [withKnown] may add.
 */
class DueWork(
    val plan: Plan,
    val targets: Map<Pair<String, PackId>, List<Target>>,
    val notes: List<String>,
    val unbound: List<PackId> = emptyList(),
    val answered: List<PackId> = emptyList(),
) {
    /**
     * What [withKnown] made: the [work] with the pairs added, how many pairs were [added], how many were [heldBack] for a later run
     * (the cap on the repos one run adds), and why some could not be added at all ([notes]).
     */
    class WithKnown(val work: DueWork, val added: Int, val heldBack: Int, val notes: List<String>)

    /** Every (rule, pack, entity) this work reports to, with the repository 6.8 gave it: what a run remembers (§7.2). */
    fun pairs(): List<KnownPair> =
        targets.flatMap { (key, list) -> list.map { KnownPair(PairKey(it.rule, key.second, it.entityId), key.first) } }

    /**
     * This work with the [known] pairs of the [answered] packs added (§4.2: the pairs Toadie has had no row for lately; M2-8). A pair
     * of another pack is left alone, and so is one this work reports to already, under whichever repository: a pair is one record,
     * due or known. A known pair whose repository cannot be assessed, beside the ones in the plan, is a note, as a due item is.
     * The [known] pairs come in the store's order (the longest-waiting first), and the pairs added are those of at most [maxRepos]
     * distinct repos, the first ones met: a pair of another repo is [WithKnown.heldBack] for the next run.
     */
    fun withKnown(planner: Planner, known: List<KnownPair>, maxRepos: Int = MAX_KNOWN_REPOS): WithKnown {
        val reported = pairs().mapTo(mutableSetOf()) { it.key }
        val repos = plan.repos.associateTo(linkedMapOf()) { it.repo.address to it.repo }
        val packsOf = plan.repos.associateTo(linkedMapOf()) { it.repo.address to it.packs.mapTo(mutableSetOf()) { pack -> pack.id } }
        val grown = targets.mapValuesTo(linkedMapOf()) { it.value.toMutableList() }
        val unassessable = mutableListOf<String>()
        val addedRepos = mutableSetOf<String>()
        var added = 0
        var heldBack = 0
        for (pair in known.filter { it.key.pack in answered && it.key !in reported }) {
            val (repo, problem) = resolve(pair.repo, repos, "which this run assesses already")
            when {
                repo == null -> {
                    val who = "${pair.key.rule} ${pair.key.pack} entity ${pair.key.entityId}"
                    unassessable += "$who, a known pair, $problem, so it cannot be assessed"
                }
                repo.address !in addedRepos && addedRepos.size >= maxRepos -> heldBack++
                else -> {
                    addedRepos += repo.address
                    repos[repo.address] = repo
                    packsOf.getOrPut(repo.address) { mutableSetOf() } += pair.key.pack
                    grown.getOrPut(repo.address to pair.key.pack) { mutableListOf() } += Target(pair.key.rule, pair.key.entityId)
                    added++
                }
            }
        }
        val perRepo = repos.values.map { repo -> repo to answered.filter { it in packsOf.getValue(repo.address) } }
        return WithKnown(DueWork(planner.plan(perRepo), grown, notes, unbound, answered), added, heldBack, unassessable)
    }

    companion object {
        /**
         * The most distinct repos one run adds known pairs for ([withKnown]). Every repo is a snapshot to fetch and every pack of it a
         * run of its checks, and the hourly run is stopped after 3000 s (`schedule.md`): a first run over a store full of never-tried
         * pairs would not fit, so it takes this many repos a run, the longest-waiting first, and the rest wait for the next hour.
         */
        const val MAX_KNOWN_REPOS = 16

        /**
         * Polls 6.8 once per pack id in [packIds] (DESIGN.md §4.0, step 2) and plans each repo with the packs due for it. What
         * cannot be assessed becomes a note and the rest goes ahead: a pack Toadie refuses to answer for (a key not bound to it
         * yet), an entity without an `https://` repository address, or a repo whose name another due repo already has (the
         * reports could not tell them apart).
         *
         * With [skipUnbound], a pack answered with 403 is not a note but one of [unbound], unless every pack in [packIds] was
         * refused so: then the key itself is wrong or revoked, and each refusal is a note again.
         */
        fun poll(
            toadie: Toadie,
            planner: Planner,
            packIds: List<PackId>,
            limit: Int = Toadie.MAX_ROWS,
            skipUnbound: Boolean = false,
        ): DueWork {
            // A note and, for a 403, the pack it is about: kept in the order they came, and decided at the end.
            val raw = mutableListOf<Pair<PackId?, String>>()
            val answered = mutableListOf<PackId>()
            val repos = linkedMapOf<String, RepoRef>()
            val targets = linkedMapOf<Pair<String, PackId>, MutableList<Target>>()
            for (packId in packIds) {
                val items = try {
                    toadie.due(packId, limit)
                } catch (e: ToadieException) {
                    raw += (packId.takeIf { e.status == HTTP_FORBIDDEN }) to "$packId: ${e.message}"
                    continue
                }
                answered += packId
                if (items.size == limit) raw += null to "$packId: $limit items, the most one poll returns; the rest are due next time"
                for (item in items) {
                    val repo = repoOf(item, repos, raw) ?: continue
                    repos[repo.address] = repo
                    val list = targets.getOrPut(repo.address to packId) { mutableListOf() }
                    val target = Target(item.rule, item.entity.id)
                    if (target !in list) list += target
                }
            }
            val perRepo = repos.values.map { repo -> repo to packIds.filter { (repo.address to it) in targets } }
            val refused = raw.mapNotNull { it.first }
            val unbound = if (skipUnbound && refused.size < packIds.size) refused else emptyList()
            val notes = raw.filter { it.first == null || it.first !in unbound }.map { it.second }
            return DueWork(planner.plan(perRepo), targets, notes, unbound, answered)
        }

        private const val HTTP_FORBIDDEN = 403

        /** The repo a due item names, or null (and a note) when it cannot be assessed beside the [known] ones. */
        private fun repoOf(item: DueItem, known: Map<String, RepoRef>, notes: MutableList<Pair<PackId?, String>>): RepoRef? {
            val entity = item.entity
            val who = "${item.rule}: ${entity.blueprint}:${entity.identifier} (id ${entity.id})"
            val (repo, problem) = resolve(entity.repository, known, "which is due too")
            if (problem != null) notes += null to "$who $problem, so it cannot be assessed"
            return repo
        }

        /**
         * The repo a 6.8 [repository] names and null, or null and what is wrong with it: 6.8 gives a repository as https://host/path
         * (anything else would be taken for a path on this machine), and the reports cannot tell two repos of one name apart, so a
         * name another of the [known] repos has is refused, and the problem says of that other repo what the caller says ([clash]).
         */
        private fun resolve(repository: String?, known: Map<String, RepoRef>, clash: String): Pair<RepoRef?, String?> {
            val repo = repository?.takeIf { it.startsWith("https://") }?.let { runCatching { RepoRef.of(it) }.getOrNull() }
            val twin = repo?.let { r -> known.values.firstOrNull { it.name == r.name && it.address != r.address } }
            val problem = when {
                repository == null -> "has no repository"
                repo == null -> "has the repository '$repository', which is not an https address of a repo"
                twin != null -> "has the repository ${repo.address}, named ${repo.name} like ${twin.address}, $clash"
                else -> null
            }
            return repo.takeIf { problem == null } to problem
        }
    }
}
