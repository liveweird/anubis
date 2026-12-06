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
) {
    init {
        require(dimension.isNotBlank()) { "pack $id needs a dimension" }
        require(checks.isNotEmpty()) { "pack $id needs at least one check" }
        require(checks.toSet().size == checks.size) { "pack $id lists a check twice" }
        require(thresholds.isNotEmpty()) { "pack $id needs at least one threshold: a pack decides something" }
        val strangers = thresholds.map { it.measurement.check }.filterNot { it in checks }.distinct()
        require(strangers.isEmpty()) { "pack $id has thresholds on checks it does not list: ${strangers.joinToString()}" }
    }
}
