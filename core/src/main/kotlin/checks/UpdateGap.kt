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
import ch.nokillswit.anubis.model.RepoSource
import ch.nokillswit.anubis.model.Severity
import ch.nokillswit.anubis.model.oneLine
import ch.nokillswit.anubis.registry.AnswerOverBound
import ch.nokillswit.anubis.registry.MavenRepository
import ch.nokillswit.anubis.registry.MavenVersion
import ch.nokillswit.anubis.registry.NpmRegistry
import ch.nokillswit.anubis.registry.RegistryException
import ch.nokillswit.anubis.registry.SemVer
import java.time.Duration
import java.time.Instant
import java.util.Locale

/** One dependency as the repo declares it: its [name], the [version] it is at (null: its lockfile has none), and where. */
internal data class Declared(val name: String, val version: String?, val path: String, val line: Int?) {
    val label: String get() = listOfNotNull(name, version).joinToString(" ")
}

/** What the registry says about one dependency. */
internal sealed interface Lookup {
    /** It is at the newest version, or above it. */
    data object Current : Lookup

    /**
     * A newer version is out: [seconds] is the whole seconds between the two releases, [major] whether a new major is out. When
     * [newest] is itself in the used version's major line while a higher major exists, [newerMajor] names that higher one.
     */
    data class Behind(val newest: String, val seconds: Long, val major: Boolean, val newerMajor: String? = null) : Lookup

    /** The registry cannot tell: no such module, no date, a version it does not order. */
    data class Unresolved(val reason: String) : Lookup
}

/** A dependency with its lookup. */
internal data class Found(val declared: Declared, val lookup: Lookup)

/**
 * What a check gathered: the dependencies it looked up ([found]) and the manifests it could not measure ([skipped]), which
 * count as unresolved dependencies without being looked up. A check that measures more than the shared five adds its own
 * [extraMeasurements] and [extraFindings], which the outcome carries after the shared ones.
 */
internal data class Gathered(
    val found: List<Found>,
    val skipped: List<Skipped> = emptyList(),
    val extraMeasurements: List<Measurement> = emptyList(),
    val extraFindings: List<Finding> = emptyList(),
)

/** [count] direct dependencies of the manifest at [path] that were not measured, and the [reason] why. */
internal data class Skipped(val path: String, val count: Int, val reason: String)

/** The measuring both update-gap checks share: sums, counts and the findings of the ten largest gaps. */
internal object UpdateGaps {
    /** What both checks measure, always (a pack may put a threshold on each). */
    val MEASURES = setOf("libyears", "majors_behind", "outdated", "dependencies", "unresolved")

    private const val TOP = 10
    private const val COUNT = "count"
    private const val DAY = 86_400L

    /** A Julian year: 365.25 days. */
    private const val YEAR = 31_557_600L

    /**
     * What [gather] finds, as an outcome. A manifest the check cannot read and a registry that does not answer make it an
     * error with that reason: a partial sum would be a wrong measurement.
     */
    fun run(provenance: Provenance, gather: () -> Gathered): CheckOutcome = try {
        outcome(gather(), provenance)
    } catch (e: UnreadableManifest) {
        CheckOutcome.failed(e.reason, provenance)
    } catch (e: RegistryException) {
        CheckOutcome.failed(e.oneLine(), provenance)
    }

    /** The lookup of a dependency whose release dates are known; a gap is never negative. */
    fun behind(newest: String, usedAt: Instant, newestAt: Instant, major: Boolean, newerMajor: String? = null): Lookup =
        Lookup.Behind(newest, Duration.between(usedAt, newestAt).seconds.coerceAtLeast(0), major, newerMajor)

    /** The lookup of [ask], or an unresolved one when a registry's answer was over its bound: one dependency's loss, not the run's. */
    fun resolving(ask: () -> Lookup): Lookup = try {
        ask()
    } catch (e: AnswerOverBound) {
        Lookup.Unresolved("the answer is over the ${e.bound} bound")
    }

    private fun outcome(gathered: Gathered, provenance: Provenance): CheckOutcome {
        val found = gathered.found
        val gaps = found.mapNotNull { f -> (f.lookup as? Lookup.Behind)?.let { f.declared to it } }
        val unresolved = found.filter { it.lookup is Lookup.Unresolved }
        val libyears = gaps.sumOf { it.second.seconds }.toDouble() / YEAR
        val largest = gaps.sortedWith(compareByDescending<Pair<Declared, Lookup.Behind>> { it.second.seconds }.thenBy { it.first.label })
        val notMeasured = gathered.skipped.sumOf { it.count }
        val findings = largest.take(TOP).map { (declared, gap) -> gapFinding(declared, gap) } +
            unresolvedFindings(gathered, unresolved) + gathered.extraFindings
        val measurements = listOf(
            Measurement("libyears", libyears, "years", Direction.LOWER_IS_BETTER),
            count("majors_behind", gaps.count { it.second.major }),
            count("outdated", gaps.size),
            count("dependencies", found.size + notMeasured),
            count("unresolved", unresolved.size + notMeasured),
        ) + gathered.extraMeasurements
        return CheckOutcome(measurements, findings, provenance)
    }

    /** An unresolved finding and the number of dependencies it stands for (a skipped manifest stands for all of its own). */
    private data class Unresolved(val finding: Finding, val dependencies: Int)

    /** The skipped manifests, then the dependencies the registry could not place: [TOP] findings, and one line for the rest. */
    private fun unresolvedFindings(gathered: Gathered, unresolved: List<Found>): List<Finding> {
        val all = gathered.skipped.map {
            Unresolved(Finding(it.path, null, Severity.LOW, "${it.reason}: ${it.count} ${dependencies(it.count)} not measured"), it.count)
        } + unresolved.map { Unresolved(Finding(it.declared.path, it.declared.line, Severity.LOW, unresolvedMessage(it)), 1) }
        val omitted = all.drop(TOP)
        val more = omitted.firstOrNull()?.let { first ->
            Finding(first.finding.path, null, Severity.LOW, "and ${omitted.sumOf { it.dependencies }} more unresolved")
        }
        return all.take(TOP).map { it.finding } + listOfNotNull(more)
    }

    private fun dependencies(count: Int) = if (count == 1) "dependency" else "dependencies"

    /** A count measurement, lower is better: the shared ones, and a check's own. */
    fun count(name: String, value: Int) = Measurement(name, value.toDouble(), COUNT, Direction.LOWER_IS_BETTER)

    private fun gapFinding(declared: Declared, gap: Lookup.Behind): Finding {
        // The target is a new major itself, or it is in the line and a higher major is only named beside it (severity by the target).
        val newMajor = gap.major && gap.newerMajor == null
        val major = when {
            newMajor -> ", a new major version"
            gap.newerMajor != null -> "; ${gap.newerMajor} is a new major"
            else -> ""
        }
        return Finding(
            declared.path,
            declared.line,
            if (newMajor) Severity.MEDIUM else Severity.LOW,
            "${declared.label} -> ${gap.newest}: ${span(gap.seconds)} behind$major",
        )
    }

    private fun unresolvedMessage(found: Found): String = "${found.declared.label}: ${(found.lookup as Lookup.Unresolved).reason}"

    /** A gap for people: days below a year, tenths of a year from there. */
    private fun span(seconds: Long): String =
        if (seconds < YEAR) "${seconds / DAY} day(s)" else String.format(Locale.ROOT, "%.1f year(s)", seconds.toDouble() / YEAR)
}

/**
 * How far behind the newest releases a Gradle build is (DESIGN.md M2-3): every library and plugin the version catalog declares
 * with a version, and every catalog the settings lockfile imports, at its declared version, against Maven Central. The gap of a
 * dependency is the time between the release of its version and of the newest one of its kind ([MavenVersion.newest]); the check
 * sums them (`libyears`) and counts the dependencies a major version behind.
 *
 * Measurements: `libyears`, `majors_behind`, `outdated`, `dependencies`, `unresolved` (see [UpdateGaps.MEASURES]).
 */
class GradleUpdateGap(private val maven: MavenRepository) : Check {
    override val id = ID
    override val kind = CheckKind.TOOL
    override val measures = UpdateGaps.MEASURES

    override fun run(context: CheckContext): CheckOutcome = UpdateGaps.run(PROVENANCE) {
        Gathered(
            declared(context.source).distinctBy { it.second.module to it.second.version }.map { (path, dependency) ->
                val declared = Declared("${dependency.module}", dependency.version, path, dependency.line)
                Found(declared, UpdateGaps.resolving { lookup(dependency) })
            },
        )
    }

    /** Every dependency to look up, each with the file that declares it: the catalog's, then the settings lockfile's. */
    private fun declared(source: RepoSource): List<Pair<String, GradleDependency>> {
        val catalog = source.facts.gradle.versionCatalog ?: throw UnreadableManifest("the repo has no ${VersionCatalog.PATH}")
        val tree = source.tree
        val imported = if (tree.files.any { it.path == SettingsLockfile.PATH }) {
            SettingsLockfile.parse(ManifestFiles.read(tree, SettingsLockfile.PATH), SettingsLockfile.PATH)
        } else {
            emptyList()
        }
        val own = VersionCatalog.parse(ManifestFiles.read(tree, catalog), catalog)
        return own.map { catalog to it } + imported.map { SettingsLockfile.PATH to it }
    }

    private fun lookup(dependency: GradleDependency): Lookup {
        val used = MavenVersion.parse(dependency.version)
        val available = used?.let { maven.versions(dependency.module) }
        return when {
            used == null -> Lookup.Unresolved("the version is not one this check can order")
            available == null -> Lookup.Unresolved("Maven Central has no ${dependency.module}")
            else -> compare(dependency, used, MavenVersion.newest(used, available))
        }
    }

    private fun compare(dependency: GradleDependency, used: MavenVersion, newest: MavenVersion): Lookup {
        if (newest <= used) return Lookup.Current
        val usedAt = maven.publishedAt(dependency.module, used.raw)
        val newestAt = maven.publishedAt(dependency.module, newest.raw)
        return when {
            usedAt == null -> Lookup.Unresolved("Maven Central has no release date for version ${used.raw}")
            newestAt == null -> Lookup.Unresolved("Maven Central has no release date for version ${newest.raw}")
            else -> UpdateGaps.behind(newest.raw, usedAt, newestAt, newest.major > used.major)
        }
    }

    companion object {
        val ID = CheckId("gradle-update-gap")
        private val PROVENANCE = Provenance("maven-central", "maven2")
    }
}

/**
 * How far behind the newest releases an npm project is (DESIGN.md M2-3): every dependency of every `package.json` (dev ones
 * too), at the version its `package-lock.json` installs, against the `latest` dist-tag of the public registry. A dependency
 * the lockfile lacks, or took from elsewhere than the public registry, is unresolved. Gaps are summed as for [GradleUpdateGap].
 *
 * Measurements: `libyears`, `majors_behind`, `outdated`, `dependencies`, `unresolved` (see [UpdateGaps.MEASURES]).
 */
class NpmUpdateGap(private val npm: NpmRegistry) : Check {
    override val id = ID
    override val kind = CheckKind.TOOL
    override val measures = UpdateGaps.MEASURES

    /** A dependency by name in the `package.json` at [path], with what its lockfile installed (null: nothing). */
    private data class Use(val name: String, val locked: LockedPackage?, val path: String) {
        /** The name the registry knows it by: an alias (`"foo": "npm:bar@^1"`) is looked up as `bar`. */
        val real: String get() = locked?.name ?: name
    }

    override fun run(context: CheckContext): CheckOutcome = UpdateGaps.run(PROVENANCE) { gather(context.source) }

    /**
     * The dependencies of every `package.json` that has a `package-lock.json` beside it; the others (another tool's lockfile,
     * none) are skipped with their reason. A repo with no readable `package-lock.json` at all is refused: nothing would be measured.
     */
    private fun gather(source: RepoSource): Gathered {
        val packages = source.facts.npm.ifEmpty { throw UnreadableManifest("the repo has no package.json") }
        val (readable, unread) = packages.partition { it.lockfile == LOCKFILE }
        if (readable.isEmpty()) {
            val why = unread.joinToString { "${inDir(it.dir, MANIFEST)} (${reason(it)})" }
            throw UnreadableManifest("no package.json has a $LOCKFILE beside it: $why")
        }
        val uses = readable.flatMap { pkg ->
            val lockPath = inDir(pkg.dir, LOCKFILE)
            val locked = NpmLock.parse(ManifestFiles.read(source.tree, lockPath), lockPath)
            pkg.dependencies.map { Use(it, locked[it], inDir(pkg.dir, MANIFEST)) }
        }
        val skipped = unread.filter { it.dependencies.isNotEmpty() }.map {
            Skipped(inDir(it.dir, MANIFEST), it.dependencies.size, reason(it))
        }
        return Gathered(uses.distinctBy { it.real to it.locked?.version }.map(::found), skipped)
    }

    private fun reason(pkg: NpmPackage) =
        if (pkg.lockfile == null) "no lockfile beside it" else "an unsupported lockfile, ${pkg.lockfile}"

    private fun inDir(dir: String, name: String) = if (dir == ".") name else "$dir/$name"

    private fun found(use: Use): Found {
        val locked = use.locked
        val lookup = when {
            locked == null -> Lookup.Unresolved("the lockfile does not install it")
            !locked.publicRegistry -> Lookup.Unresolved("it does not come from the public npm registry")
            else -> UpdateGaps.resolving { lookup(use.real, locked.version) }
        }
        val label = if (locked?.name == null) use.name else "${use.name} (npm:${locked.name})"
        return Found(Declared(label, locked?.version, use.path, null), lookup)
    }

    private fun lookup(name: String, version: String): Lookup {
        val used = SemVer.parseOrNull(version)
        val packument = used?.let { npm.packument(name) }
        val latest = packument?.latest
        val newest = latest?.let(SemVer::parseOrNull)
        return when {
            used == null -> Lookup.Unresolved("the version is not a semantic version")
            packument == null -> Lookup.Unresolved("the npm registry has no package $name")
            latest == null || newest == null -> Lookup.Unresolved("the npm registry names no usable latest version")
            newest <= used -> Lookup.Current
            else -> {
                val usedAt = packument.published[version]
                val newestAt = packument.published[latest]
                if (usedAt == null || newestAt == null) {
                    Lookup.Unresolved("the npm registry has no release date for version ${if (usedAt == null) version else latest}")
                } else {
                    UpdateGaps.behind(latest, usedAt, newestAt, newest.major > used.major)
                }
            }
        }
    }

    companion object {
        val ID = CheckId("npm-update-gap")
        private const val LOCKFILE = "package-lock.json"
        private const val MANIFEST = "package.json"
        private val PROVENANCE = Provenance("npm-registry", "packument")
    }
}
