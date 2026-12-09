package ch.nokillswit.anubis.checks

import ch.nokillswit.anubis.model.Check
import ch.nokillswit.anubis.model.CheckContext
import ch.nokillswit.anubis.model.CheckId
import ch.nokillswit.anubis.model.CheckKind
import ch.nokillswit.anubis.model.CheckOutcome
import ch.nokillswit.anubis.model.Direction
import ch.nokillswit.anubis.model.Finding
import ch.nokillswit.anubis.model.Measurement
import ch.nokillswit.anubis.model.NpmPackage
import ch.nokillswit.anubis.model.Provenance
import ch.nokillswit.anubis.model.ReadsRepo
import ch.nokillswit.anubis.model.RepoSource
import ch.nokillswit.anubis.model.Severity

/**
 * Whether each `package-lock.json` still records the ranges its `package.json` declares (DESIGN.md M2-3, `deps.v2`): the text of
 * every range in `dependencies`, `devDependencies`, `optionalDependencies` and `peerDependencies`, against the root entry of the
 * lockfile, both ways (a range only one of them has, or the two spell differently, is one out-of-sync entry; a name in both
 * `dependencies` and `optionalDependencies` counts as optional only, as npm writes it). Stricter than
 * `npm ci`, which accepts a range the lockfile's version still satisfies; no network. A `package.json` with no `package-lock.json`
 * beside it (another tool's lockfile, none) is not compared and counts in `unlocked`; a repo where none can be compared is an error.
 *
 * Measurements: `out_of_sync` (the entries that differ), `dependencies` (the ranges compared), `unlocked` (the dependencies of
 * the `package.json` files that could not be). At most [TOP] entries are findings, the rest one line.
 */
class NpmLockSync : Check, ReadsRepo {
    override val id = ID
    override val kind = CheckKind.TOOL
    override val measures = setOf("out_of_sync", "dependencies", "unlocked")

    /** One range the lockfile and the `package.json` at [path] do not agree on. */
    private data class Drift(val path: String, val message: String)

    override fun run(context: CheckContext): CheckOutcome = try {
        measure(context.source)
    } catch (e: UnreadableManifest) {
        CheckOutcome.failed(e.reason, PROVENANCE)
    }

    private fun measure(source: RepoSource): CheckOutcome {
        val packages = source.facts.npm.ifEmpty { throw UnreadableManifest("the repo has no package.json") }
        val (locked, unlocked) = packages.partition { it.lockfile == LOCKFILE }
        if (locked.isEmpty()) {
            val why = unlocked.joinToString { "${inDir(it.dir, MANIFEST)} (${reason(it)})" }
            throw UnreadableManifest("no package.json has a $LOCKFILE beside it: $why")
        }
        val compared = locked.map { compare(source, it) }
        val drifts = compared.flatMap { it.first }
        val skipped = unlocked.filter { it.dependencies.isNotEmpty() }
        return CheckOutcome(
            listOf(
                count("out_of_sync", drifts.size),
                count("dependencies", compared.sumOf { it.second }),
                count("unlocked", unlocked.sumOf { it.dependencies.size }),
            ),
            findings(drifts, skipped),
            PROVENANCE,
        )
    }

    /** The first [TOP] entries that differ and one line for the rest, then the manifests that were not compared. */
    private fun findings(drifts: List<Drift>, skipped: List<NpmPackage>): List<Finding> {
        val shown = drifts.take(TOP).map { Finding(it.path, null, Severity.MEDIUM, it.message) }
        val more = drifts.getOrNull(TOP)?.let { Finding(it.path, null, Severity.MEDIUM, "and ${drifts.size - TOP} more out of sync") }
        val unlocked = skipped.map {
            val count = it.dependencies.size
            val noun = if (count == 1) "dependency" else "dependencies"
            Finding(inDir(it.dir, MANIFEST), null, Severity.LOW, "${reason(it)}: $count $noun not compared")
        }
        return shown + listOfNotNull(more) + unlocked
    }

    /** The entries of the `package.json` of [pkg] that differ from its lockfile's root entry, and how many ranges it declares. */
    private fun compare(source: RepoSource, pkg: NpmPackage): Pair<List<Drift>, Int> {
        val manifestPath = inDir(pkg.dir, MANIFEST)
        val lockPath = inDir(pkg.dir, LOCKFILE)
        val declared = optionalDeduped(NpmLock.manifestRanges(ManifestFiles.read(source.tree, manifestPath), manifestPath))
        val recorded = NpmLock.rootRanges(ManifestFiles.read(source.tree, lockPath), lockPath)
        val drifts = NpmLock.SECTIONS.flatMap { section ->
            val asked = declared.getValue(section)
            val kept = recorded.getValue(section)
            (asked.keys + kept.keys).sorted().mapNotNull { name -> drift(manifestPath, section, name, asked[name], kept[name]) }
        }
        return drifts to declared.values.sumOf { it.size }
    }

    /**
     * A name in both `dependencies` and `optionalDependencies` is kept in the optional one only: npm drops it from `dependencies`
     * before it writes the lockfile (`optionalDedupe` of `@npmcli/package-json`'s normalize), so the lockfile never lists it twice.
     */
    private fun optionalDeduped(ranges: Map<String, Map<String, String>>): Map<String, Map<String, String>> {
        val optional = ranges.getValue("optionalDependencies").keys
        return ranges + ("dependencies" to ranges.getValue("dependencies").filterKeys { it !in optional })
    }

    private fun drift(path: String, section: String, name: String, asked: String?, kept: String?): Drift? = when {
        asked == kept -> null
        kept == null -> Drift(path, "$name ($section): package.json asks $asked, the lockfile does not list it")
        asked == null -> Drift(path, "$name ($section): the lockfile lists $kept, package.json does not")
        else -> Drift(path, "$name ($section): package.json asks $asked, the lockfile recorded $kept")
    }

    private fun count(name: String, value: Int) = Measurement(name, value.toDouble(), "count", Direction.LOWER_IS_BETTER)

    private fun reason(pkg: NpmPackage) =
        if (pkg.lockfile == null) "no lockfile beside it" else "an unsupported lockfile, ${pkg.lockfile}"

    private fun inDir(dir: String, name: String) = if (dir == ".") name else "$dir/$name"

    companion object {
        val ID = CheckId("npm-lock-sync")

        /** The most out-of-sync entries that are findings. */
        const val TOP = 10
        private const val LOCKFILE = "package-lock.json"
        private const val MANIFEST = "package.json"
        private val PROVENANCE = Provenance("repo-files", "npm-lock-sync-1")
    }
}
