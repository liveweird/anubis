package ch.nokillswit.anubis.engine

import ch.nokillswit.anubis.manifest.PackManifest
import ch.nokillswit.anubis.manifest.PackManifests
import ch.nokillswit.anubis.manifest.PackSkeleton
import ch.nokillswit.anubis.manifest.nameAndVersion
import ch.nokillswit.anubis.model.CheckId
import ch.nokillswit.anubis.model.PackId
import ch.nokillswit.anubis.model.PackStatus
import ch.nokillswit.anubis.model.Threshold
import ch.nokillswit.anubis.model.Trait

/**
 * One check of a pack as the catalogue page tells it: what the check [measures] (sorted), the [appliesTo] traits a repo must all
 * have for it to apply (empty: every repo), the pack's [thresholds] on it, in the pack's order, and the [guidance]: its "how to
 * comply" text ([CheckGuidance], Markdown), or null when Anubis ships none for the check.
 */
data class PackCheckEntry(
    val id: CheckId,
    val measures: List<String>,
    val appliesTo: List<Trait>,
    val thresholds: List<Threshold>,
    val guidance: String?,
)

/** Another version of a pack's name: its [id], its [version] (`v1`) and where it is in its life cycle. */
data class PackVersionRef(val id: PackId, val version: String, val status: PackStatus)

/**
 * One pack version of the catalogue (DESIGN.md §5.5, M2-9b): what its page shows. [newest] is true for the highest version of the
 * [name]; [versions] are the OTHER versions of the name, newest first. "Adopted" is not here: it is derived from Toadie's due work
 * and lives in the store.
 */
data class PackEntry(
    val id: PackId,
    val name: String,
    val version: String,
    val dimension: String,
    val status: PackStatus,
    val newest: Boolean,
    val description: String,
    val checks: List<PackCheckEntry>,
    val changelog: List<String>,
    val versions: List<PackVersionRef>,
)

/**
 * Every pack version Anubis ships, read for a page rather than a run (DESIGN.md M2-9b): the manifests and what each check
 * [measures] and how to comply with it ([guidance]). Deprecated packs are in it, since an ADR's link to one must keep working. Built
 * once; it holds no store, no clock and no client.
 */
class PackCatalogue(
    manifests: List<PackManifest>,
    measures: Map<CheckId, Set<String>>,
    private val guidance: (CheckId) -> String? = { null },
) {
    private class Numbered(val manifest: PackManifest, val name: String, val number: Int)

    /** Every pack version, by name and then newest version first. */
    val entries: List<PackEntry>

    private val byId: Map<String, PackEntry>

    init {
        val numbered = manifests.map { manifest ->
            val id = manifest.pack.id
            val (name, number) = requireNotNull(id.nameAndVersion()) { PackSkeleton.notVersioned(id.value) }
            Numbered(manifest, name, number)
        }
        require(numbered.map { it.manifest.pack.id }.toSet().size == numbered.size) { "the pack catalogue lists a pack id twice" }
        entries = numbered.groupBy { it.name }.toSortedMap().values.flatMap { sameName ->
            val newestFirst = sameName.sortedByDescending { it.number }
            newestFirst.map { entry(it, newestFirst, measures) }
        }
        byId = entries.associateBy { it.id.value }
    }

    /** The pack version [id] (as written, `docs.v1`), or null when Anubis ships none. */
    fun entry(id: String): PackEntry? = byId[id]

    private fun entry(own: Numbered, newestFirst: List<Numbered>, measures: Map<CheckId, Set<String>>): PackEntry {
        val pack = own.manifest.pack
        val checks = pack.checks.map { check ->
            val declared = requireNotNull(measures[check]) { "pack ${pack.id} lists a check the catalogue does not know: $check" }
            PackCheckEntry(
                check,
                declared.sorted(),
                pack.appliesTo[check].orEmpty().toList(),
                pack.thresholds.filter { it.measurement.check == check },
                guidance(check),
            )
        }
        return PackEntry(
            id = pack.id,
            name = own.name,
            version = "v${own.number}",
            dimension = pack.dimension,
            status = pack.status,
            newest = own.number == newestFirst.first().number,
            description = own.manifest.description,
            checks = checks,
            changelog = own.manifest.changelog,
            versions = newestFirst.filter { it !== own }.map { other ->
                PackVersionRef(other.manifest.pack.id, "v${other.number}", other.manifest.pack.status)
            },
        )
    }

    companion object {
        /** The packs and checks Anubis ships. */
        fun builtIn(): PackCatalogue = PackCatalogue(PackManifests.builtInManifests(), Catalog.measures(), CheckGuidance::of)
    }
}
