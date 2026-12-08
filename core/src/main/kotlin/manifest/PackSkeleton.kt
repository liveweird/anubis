package ch.nokillswit.anubis.manifest

import ch.nokillswit.anubis.model.Bound
import ch.nokillswit.anubis.model.Check
import ch.nokillswit.anubis.model.Pack
import ch.nokillswit.anubis.model.PackId
import ch.nokillswit.anubis.model.Threshold
import ch.nokillswit.anubis.model.plain
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/**
 * The text of a new pack manifest (`anubis new pack`, DESIGN.md §6.1), and the version it started from ([from], null for a new
 * name). A new name gets a manifest with no checks yet, which `anubis validate` refuses until it lists one; a name that has
 * versions gets its newest version's checks, thresholds and `appliesTo` as the next version, valid as written. Either way the
 * pack is `incubating`: it may change freely, and no ADR can adopt it yet (§5.5).
 */
data class PackSkeleton(val text: String, val from: PackId?) {
    companion object {
        private val PLAIN = Regex("^[A-Za-z0-9_.-]+$")

        /** Why [id] cannot be written: it has no version. */
        fun notVersioned(id: String) = "'$id' is not a pack id with a version: a name, a dot, v and a number, like tests.v1"

        /**
         * The skeleton of [id], given the [packs] that exist and the [checks] Anubis has. A refusal is an
         * [IllegalArgumentException]: [id] has no version, or it is not the next version of its name.
         */
        fun of(id: PackId, packs: List<Pack>, checks: List<Check>): PackSkeleton {
            val (name, number) = requireNotNull(versionOf(id)) { notVersioned(id.value) }
            val newest = packs.mapNotNull { pack -> versionOf(pack.id)?.takeIf { it.first == name }?.let { pack to it.second } }
                .maxByOrNull { it.second }
                ?: return PackSkeleton(fresh(id, name, number, checks), null)
            val next = newest.second.toLong() + 1
            require(number.toLong() == next) { "pack $name has v${newest.second} already: its next version is $name.v$next" }
            return PackSkeleton(following(id, number, newest.first), newest.first.id)
        }

        /**
         * A pack id's name and version number, from where its manifest sits; null for an id without a version, or one whose
         * number is not written plainly (`v02` would sit beside `v2` and name the same version).
         */
        private fun versionOf(id: PackId): Pair<String, Int>? {
            val path = PackManifests.pathOf(id) ?: return null
            val parts = path.split("/")
            return parts[1].removePrefix("v").toIntOrNull()?.takeIf { "v$it" == parts[1] }?.let { parts[0] to it }
        }

        /** A scalar as YAML reads it back unchanged: plain when it is safe, else double-quoted. */
        private fun scalar(text: String): String =
            if (PLAIN.matches(text) && !text.equals("null", ignoreCase = true)) text else Json.encodeToString(String.serializer(), text)

        private fun fresh(id: PackId, name: String, number: Int, checks: List<Check>): String {
            val known = checks.sortedBy { it.id.value }.map { check ->
                val measures = check.measures.sorted().joinToString(", ").ifEmpty { "(none)" }
                "#   ${check.id}: $measures"
            }
            return (
                listOf(
                    "# $id: say in a sentence or two what this pack decides, and why these bars (DESIGN.md §5.3, §6.1).",
                    "# It starts incubating: it may change freely, and no ADR can adopt it yet (§5.5).",
                    "id: $id",
                    "dimension: ${scalar(name)}   # the quality dimension it belongs to: edit it when that is not the pack's name",
                    "status: incubating",
                    "# List the checks the pack runs. It needs at least one threshold, each on a measurement its check declares:",
                    "#   - id: <check>",
                    "#     appliesTo: [<trait>]          # optional: the traits a repo must all have (anubis facts shows them)",
                    "#     thresholds:",
                    "#       - { measurement: <name>, max: <number> }   # exactly one of min, max, ratchet: true",
                    "# The checks Anubis has, and the measurements each declares:",
                ) + known + listOf(
                    "checks: []",
                    "changelog:",
                    "  - \"v$number: initial (material)\"",
                )
                ).joinToString("\n", postfix = "\n")
        }

        private fun following(id: PackId, number: Int, previous: Pack): String {
            val checks = previous.checks.flatMap { check ->
                val traits = previous.appliesTo[check]
                val thresholds = previous.thresholds.filter { it.measurement.check == check }
                listOf("  - id: ${scalar(check.value)}") +
                    listOfNotNull(traits?.let { "    appliesTo: [${it.joinToString(", ") { trait -> trait.id }}]" }) +
                    (if (thresholds.isEmpty()) listOf("    thresholds: []") else listOf("    thresholds:") + thresholds.map(::line))
            }
            return (
                listOf(
                    "# $id: say in a sentence or two what this version decides, and what changed since ${previous.id} (DESIGN.md §5.3).",
                    "# It starts as ${previous.id}'s checks, thresholds and appliesTo, incubating: it may change freely, and no ADR " +
                        "can adopt it yet (§5.5).",
                    "id: $id",
                    "dimension: ${scalar(previous.dimension)}",
                    "status: incubating",
                    "checks:",
                ) + checks + listOf(
                    "changelog:",
                    "  - \"v$number: <what changed since ${previous.id}> (material)\"",
                )
                ).joinToString("\n", postfix = "\n")
        }

        private fun line(threshold: Threshold): String {
            val bound = threshold.bound
            val written = when {
                bound !is Bound.Fixed -> "ratchet: true"
                bound.kind == Bound.Kind.AT_LEAST -> "min: ${bound.limit.plain()}"
                else -> "max: ${bound.limit.plain()}"
            }
            return "      - { measurement: ${scalar(threshold.measurement.name)}, $written }"
        }
    }
}
