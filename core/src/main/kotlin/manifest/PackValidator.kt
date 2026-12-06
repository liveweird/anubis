package ch.nokillswit.anubis.manifest

import ch.nokillswit.anubis.model.Check
import ch.nokillswit.anubis.model.Pack
import ch.nokillswit.anubis.model.PackId
import ch.nokillswit.anubis.model.PackStatus

/**
 * What `anubis validate` checks (DESIGN.md §6.1), one line per problem:
 * - every manifest reads (the strict schema, the file in its place, a changelog whose entries say their kind);
 * - every check a pack lists is one Anubis has, and every threshold names a measurement that check declares;
 * - against a released version: a released pack is never removed (it is deprecated), and its checks and thresholds never
 *   change, nor does where a check applies (`appliesTo`), since that can turn a `PASS` into a `FAIL` behind an ADR's back (the
 *   material-change rule, §5.3). A pack that was still incubating when released may change: no ADR can adopt it yet.
 */
object PackValidator {
    /** The released version to compare with: its packs, and its name for the messages. */
    data class Released(val packs: PackSet, val ref: String)

    fun problems(packs: PackSet, checks: List<Check>, released: Released? = null): List<String> {
        val byId = checks.associateBy { it.id }
        val problems = packs.problems.toMutableList()
        for (pack in packs.packs) {
            val where = PackManifests.pathOf(pack.id) ?: pack.id.value
            pack.checks.filter { it !in byId }.forEach {
                problems += "$where: Anubis has no check $it (it has: ${byId.keys.joinToString()})"
            }
            for (threshold in pack.thresholds) {
                val check = byId[threshold.measurement.check] ?: continue
                if (threshold.measurement.name !in check.measures) {
                    problems += "$where: check ${check.id} does not declare the measurement ${threshold.measurement.name} " +
                        "(it declares: ${check.measures.sorted().joinToString()})"
                }
            }
        }
        released?.let { release ->
            // A released manifest this version cannot read would drop out of the comparison, and the rule with it.
            problems += release.packs.problems.map { "as released in ${release.ref}, $it: the material-change rule cannot check it" }
            problems += materialChanges(packs.packs.associateBy { it.id }, release)
        }
        return problems
    }

    private fun materialChanges(current: Map<PackId, Pack>, released: Released): List<String> =
        released.packs.packs.mapNotNull { old ->
            val where = PackManifests.pathOf(old.id) ?: old.id.value
            val now = current[old.id]
            when {
                now == null -> "$where: pack ${old.id} was released in ${released.ref}; deprecate it instead of removing it"
                old.status != PackStatus.INCUBATING && decides(now) != decides(old) ->
                    "$where: the checks, thresholds or appliesTo of ${old.id} changed since ${released.ref}, a material change: " +
                        "ship it as the pack's next version, with a new or amended ADR (DESIGN.md §5.3)"
                else -> null
            }
        }

    /** What decides a pack's verdict: its checks, thresholds and where each check applies, in any order. */
    private fun decides(pack: Pack) = Triple(pack.checks.toSet(), pack.thresholds.toSet(), pack.appliesTo)
}
