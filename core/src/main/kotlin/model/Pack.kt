package ch.nokillswit.anubis.model

/**
 * Where a pack is in its life cycle (DESIGN.md §5.5). "Adopted" is never declared: it is derived from Toadie's due work.
 */
enum class PackStatus { INCUBATING, AVAILABLE, DEPRECATED }

/**
 * A versioned set of checks and thresholds for one quality dimension (DESIGN.md C5). The pack is the unit of decision, status
 * and exception: its verdict is the one Toadie receives. A check may sit in several packs, each with its own thresholds.
 */
data class Pack(
    val id: PackId,
    val dimension: String,
    val status: PackStatus,
    val checks: List<CheckId>,
    val thresholds: List<Threshold>,
    /**
     * Per check, the traits a repo must all have for the check to apply to it (DESIGN.md M2-1); a check not named applies to
     * every repo. A threshold of a check that does not apply is left out of the verdict and the score.
     */
    val appliesTo: Map<CheckId, Set<Trait>> = emptyMap(),
) {
    init {
        require(dimension.isNotBlank()) { "pack $id needs a dimension" }
        require(checks.isNotEmpty()) { "pack $id needs at least one check" }
        require(checks.toSet().size == checks.size) { "pack $id lists a check twice" }
        require(thresholds.isNotEmpty()) { "pack $id needs at least one threshold: a pack decides something" }
        val ratcheted = thresholds.filter { it.bound is Bound.Ratchet }.map { it.measurement }
        require(ratcheted.toSet().size == ratcheted.size) { "pack $id ratchets a measurement twice: ${ratcheted.repeated()}" }
        val strangers = thresholds.map { it.measurement.check }.filterNot { it in checks }.distinct()
        require(strangers.isEmpty()) { "pack $id has thresholds on checks it does not list: ${strangers.joinToString()}" }
        val unlisted = appliesTo.keys.filterNot { it in checks }
        require(unlisted.isEmpty()) { "pack $id has appliesTo on checks it does not list: ${unlisted.joinToString()}" }
        require(appliesTo.values.none { it.isEmpty() }) { "pack $id has an empty appliesTo: omit it to apply to every repo" }
    }
}

private fun <T> List<T>.repeated(): String = groupingBy { it }.eachCount().filterValues { it > 1 }.keys.joinToString()
