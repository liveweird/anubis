package ch.nokillswit.anubis.model

/**
 * A record a result is reported to, as 6.8 names it (DESIGN.md §4.0 step 2, §7.2): the [rule] (ADR key) and Toadie's [entityId],
 * both from 6.8, and the [pack] whose result it takes. A rule carries one pack id, but a pack id may serve several rules.
 */
data class PairKey(val rule: String, val pack: PackId, val entityId: Long)

/** A known pair: its [key] and the [repo] (a `RepoRef.address`) 6.8 last showed it with. */
data class KnownPair(val key: PairKey, val repo: String)
