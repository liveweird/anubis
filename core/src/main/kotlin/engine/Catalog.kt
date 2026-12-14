package ch.nokillswit.anubis.engine

import ch.nokillswit.anubis.checks.ActionsUpdateGap
import ch.nokillswit.anubis.checks.AgentsMd
import ch.nokillswit.anubis.checks.AlwaysLoadedDocs
import ch.nokillswit.anubis.checks.BaseImageGap
import ch.nokillswit.anubis.checks.CiCoverage
import ch.nokillswit.anubis.checks.CiDurations
import ch.nokillswit.anubis.checks.CiFlakeRate
import ch.nokillswit.anubis.checks.CiJobTimes
import ch.nokillswit.anubis.checks.CiTestTimes
import ch.nokillswit.anubis.checks.ComposeImageGap
import ch.nokillswit.anubis.checks.DependabotBumps
import ch.nokillswit.anubis.checks.DocPaths
import ch.nokillswit.anubis.checks.DocReferences
import ch.nokillswit.anubis.checks.DocTargets
import ch.nokillswit.anubis.checks.FlakeRules
import ch.nokillswit.anubis.checks.GradleUpdateGap
import ch.nokillswit.anubis.checks.GradleWrapperGap
import ch.nokillswit.anubis.checks.KotlinFunctions
import ch.nokillswit.anubis.checks.NamedTargets
import ch.nokillswit.anubis.checks.NpmLockSync
import ch.nokillswit.anubis.checks.NpmUpdateGap
import ch.nokillswit.anubis.checks.PyramidShape
import ch.nokillswit.anubis.checks.ScriptFunctions
import ch.nokillswit.anubis.checks.Suppressions
import ch.nokillswit.anubis.ci.CiArtifacts
import ch.nokillswit.anubis.ci.CiReports
import ch.nokillswit.anubis.github.GitHub
import ch.nokillswit.anubis.manifest.PackManifests
import ch.nokillswit.anubis.model.Check
import ch.nokillswit.anubis.model.CheckId
import ch.nokillswit.anubis.model.Pack
import ch.nokillswit.anubis.model.PackId
import ch.nokillswit.anubis.registry.ImageRegistry
import ch.nokillswit.anubis.registry.MavenRepository
import ch.nokillswit.anubis.registry.NpmRegistry
import java.lang.reflect.Proxy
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
        fun builtIn(clients: Clients, clock: Clock): Catalog = Catalog(PackManifests.builtIn(), checks(clients, clock))

        /**
         * What each check Anubis ships measures, for a reader that never runs one (the report app's catalogue pages): the checks are
         * built over clients that refuse every call, so nothing here can reach GitHub or a registry.
         */
        fun measures(): Map<CheckId, Set<String>> =
            checks(Clients(refusing(), refusing(), refusing(), refusing(), refusing()), Clock.systemUTC())
                .associate { it.id to it.measures }

        /** The checks Anubis ships. */
        fun checks(clients: Clients, clock: Clock): List<Check> = with(clients) {
            // One catalogue is one run, so each artifact of the CI is read once a run, whichever checks read it.
            val reports = CiReports(artifacts)
            listOf(
                CiDurations(github), CiJobTimes(github), GradleUpdateGap(maven), NpmUpdateGap(npm), DependabotBumps(github, clock),
                DocReferences(), DocPaths(), AlwaysLoadedDocs(), AgentsMd(), DocTargets(), NamedTargets(), Suppressions(),
                KotlinFunctions(), ScriptFunctions(), GradleWrapperGap(github), ActionsUpdateGap(github), NpmLockSync(),
                BaseImageGap(images), ComposeImageGap(images), CiCoverage(reports, clock), CiTestTimes(reports, clock),
                CiFlakeRate(github, clock), CiFlakeRate(github, clock, FlakeRules.V2), PyramidShape(),
            )
        }
    }
}

/** The outside clients the checks read through: GitHub, the registries and the CI's artifacts. */
class Clients(
    val github: GitHub,
    val maven: MavenRepository,
    val npm: NpmRegistry,
    val images: ImageRegistry,
    val artifacts: CiArtifacts,
)

/** An [T] whose every method throws: for building what only describes itself (a check's `measures`), never for a run. */
internal inline fun <reified T : Any> refusing(): T = T::class.java.cast(
    Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, _ ->
        throw UnsupportedOperationException("${T::class.java.simpleName}.${method.name} is not available here")
    },
)
