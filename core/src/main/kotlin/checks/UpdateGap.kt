package ch.nokillswit.anubis.checks

import ch.nokillswit.anubis.model.Check
import ch.nokillswit.anubis.model.CheckContext
import ch.nokillswit.anubis.model.CheckId
import ch.nokillswit.anubis.model.CheckKind
import ch.nokillswit.anubis.model.CheckOutcome
import ch.nokillswit.anubis.model.Direction
import ch.nokillswit.anubis.model.Finding
import ch.nokillswit.anubis.model.Measurement
import ch.nokillswit.anubis.model.Provenance
import ch.nokillswit.anubis.model.RepoSource
import ch.nokillswit.anubis.model.Severity
import ch.nokillswit.anubis.model.oneLine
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

    /** A newer version is out: [seconds] is the whole seconds between the two releases, [major] whether it is a new major. */
    data class Behind(val newest: String, val seconds: Long, val major: Boolean) : Lookup

    /** The registry cannot tell: no such module, no date, a version it does not order. */
    data class Unresolved(val reason: String) : Lookup
}

/** A dependency with its lookup. */
internal data class Found(val declared: Declared, val lookup: Lookup)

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
    fun run(provenance: Provenance, gather: () -> List<Found>): CheckOutcome = try {
        outcome(gather(), provenance)
    } catch (e: UnreadableManifest) {
        CheckOutcome.failed(e.reason, provenance)
    } catch (e: RegistryException) {
        CheckOutcome.failed(e.oneLine(), provenance)
    }

    /** The lookup of a dependency whose release dates are known; a gap is never negative. */
    fun behind(newest: String, usedAt: Instant, newestAt: Instant, major: Boolean): Lookup =
        Lookup.Behind(newest, Duration.between(usedAt, newestAt).seconds.coerceAtLeast(0), major)

    private fun outcome(found: List<Found>, provenance: Provenance): CheckOutcome {
        val gaps = found.mapNotNull { f -> (f.lookup as? Lookup.Behind)?.let { f.declared to it } }
        val unresolved = found.filter { it.lookup is Lookup.Unresolved }
        val libyears = gaps.sumOf { it.second.seconds }.toDouble() / YEAR
        val largest = gaps.sortedWith(compareByDescending<Pair<Declared, Lookup.Behind>> { it.second.seconds }.thenBy { it.first.label })
        val findings = largest.take(TOP).map { (declared, gap) -> gapFinding(declared, gap) } +
            unresolved.map { Finding(it.declared.path, it.declared.line, Severity.LOW, unresolvedMessage(it)) }
        val measurements = listOf(
            Measurement("libyears", libyears, "years", Direction.LOWER_IS_BETTER),
            count("majors_behind", gaps.count { it.second.major }),
            count("outdated", gaps.size),
            count("dependencies", found.size),
            count("unresolved", unresolved.size),
        )
        return CheckOutcome(measurements, findings, provenance)
    }

    private fun count(name: String, value: Int) = Measurement(name, value.toDouble(), COUNT, Direction.LOWER_IS_BETTER)

    private fun gapFinding(declared: Declared, gap: Lookup.Behind): Finding {
        val major = if (gap.major) ", a new major version" else ""
        return Finding(
            declared.path,
            declared.line,
            if (gap.major) Severity.MEDIUM else Severity.LOW,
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
        declared(context.source).distinctBy { it.second.module to it.second.version }.map { (path, dependency) ->
            Found(Declared("${dependency.module}", dependency.version, path, dependency.line), lookup(dependency))
        }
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
    private data class Use(val name: String, val locked: LockedPackage?, val path: String)

    override fun run(context: CheckContext): CheckOutcome = UpdateGaps.run(PROVENANCE) {
        uses(context.source).distinctBy { it.name to it.locked?.version }.map(::found)
    }

    private fun uses(source: RepoSource): List<Use> {
        val packages = source.facts.npm.ifEmpty { throw UnreadableManifest("the repo has no package.json") }
        return packages.flatMap { pkg ->
            val lockName = pkg.lockfile ?: throw UnreadableManifest("the package.json in ${pkg.dir} has no lockfile beside it")
            val lockPath = inDir(pkg.dir, lockName)
            val locked = NpmLock.parse(ManifestFiles.read(source.tree, lockPath), lockPath)
            pkg.dependencies.map { Use(it, locked[it], inDir(pkg.dir, "package.json")) }
        }
    }

    private fun inDir(dir: String, name: String) = if (dir == ".") name else "$dir/$name"

    private fun found(use: Use): Found {
        val locked = use.locked
        val lookup = when {
            locked == null -> Lookup.Unresolved("the lockfile does not install it")
            !locked.publicRegistry -> Lookup.Unresolved("it does not come from the public npm registry")
            else -> lookup(use.name, locked.version)
        }
        return Found(Declared(use.name, locked?.version, use.path, null), lookup)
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
        private val PROVENANCE = Provenance("npm-registry", "packument")
    }
}
