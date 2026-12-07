package ch.nokillswit.anubis.engine

import ch.nokillswit.anubis.checks.AlwaysLoadedDocs
import ch.nokillswit.anubis.checks.CiDurations
import ch.nokillswit.anubis.checks.CiJobTimes
import ch.nokillswit.anubis.checks.DependabotBumps
import ch.nokillswit.anubis.checks.DocReferences
import ch.nokillswit.anubis.checks.GradleUpdateGap
import ch.nokillswit.anubis.checks.NpmUpdateGap
import ch.nokillswit.anubis.checks.Suppressions
import ch.nokillswit.anubis.github.GitHub
import ch.nokillswit.anubis.manifest.PackManifests
import ch.nokillswit.anubis.model.Check
import ch.nokillswit.anubis.model.CheckId
import ch.nokillswit.anubis.model.Pack
import ch.nokillswit.anubis.model.PackId
import ch.nokillswit.anubis.registry.MavenRepository
import ch.nokillswit.anubis.registry.NpmRegistry
import java.time.Clock

/**
 * Every pack and check Anubis knows (DESIGN.md §5.5 "the catalogue"): the packs from the `packs/` manifests (M1-3a), the checks
 * in code. Every check a pack lists must be in the catalog, so a run never meets an unknown check.
 */
class Catalog(packs: List<Pack>, val checks: List<Check>) {
    private val packsById: Map<PackId, Pack> = packs.associateBy { it.id }
    private val checksById: Map<CheckId, Check> = checks.associateBy { it.id }

    init {
        require(packsById.size == packs.size) { "the catalog lists a pack id twice" }
        require(checksById.size == checks.size) { "the catalog lists a check id twice" }
        packs.forEach { pack ->
            val missing = pack.checks.filterNot { it in checksById }
            require(missing.isEmpty()) { "pack ${pack.id} lists checks the catalog does not have: ${missing.joinToString()}" }
        }
    }

    val packs: List<Pack> get() = packsById.values.sortedBy { it.id.value }

    fun pack(id: PackId): Pack? = packsById[id]

    fun check(id: CheckId): Check = checksById.getValue(id)

    companion object {
        /** The packs and checks Anubis ships, with the clients their checks read through and the clock they age things by. */
        fun builtIn(github: GitHub, maven: MavenRepository, npm: NpmRegistry, clock: Clock): Catalog =
            Catalog(PackManifests.builtIn(), checks(github, maven, npm, clock))

        /** The checks Anubis ships. */
        fun checks(github: GitHub, maven: MavenRepository, npm: NpmRegistry, clock: Clock): List<Check> =
            listOf(
                CiDurations(github), CiJobTimes(github), GradleUpdateGap(maven), NpmUpdateGap(npm), DependabotBumps(github, clock),
                DocReferences(), AlwaysLoadedDocs(), Suppressions(),
            )
    }
}
