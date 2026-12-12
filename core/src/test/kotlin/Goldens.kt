package ch.nokillswit.anubis

import ch.nokillswit.anubis.engine.Catalog
import ch.nokillswit.anubis.engine.CheckRuntime
import ch.nokillswit.anubis.engine.LazyRepoSource
import ch.nokillswit.anubis.model.CheckContext
import ch.nokillswit.anubis.model.CheckOutcome
import ch.nokillswit.anubis.model.RepoRef
import ch.nokillswit.anubis.workspace.DirectoryTree
import ch.nokillswit.anubis.workspace.Workspace
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** One golden file: what [check] measures on the fixture repo [repo], `fixtures/expected/<check>/<repo>.json`. */
internal data class GoldenPair(val check: String, val repo: String) {
    val path get() = "$check/$repo.json"
}

/** The text of a golden file. No duration, timestamp, verdict or absolute path is in it: it holds only what the check measured. */
@Serializable
internal data class GoldenFile(
    val check: String,
    val repo: String,
    val error: String?,
    val provenance: GoldenProvenance?,
    val measurements: List<GoldenMeasurement>,
    val findings: List<GoldenFinding>,
)

@Serializable
internal data class GoldenProvenance(val source: String, val version: String)

@Serializable
internal data class GoldenMeasurement(val name: String, val value: Double, val unit: String, val direction: String)

@Serializable
internal data class GoldenFinding(val path: String, val line: Int?, val severity: String, val message: String)

/**
 * The golden measurements (M2-10, `fixtures/README.md`): what every check measures on a fixture repo, kept under
 * `fixtures/expected/<check>/<repo>.json`, byte for byte, and measured again by `GoldensTest`. GitHub's and the registries' answers
 * are [GoldenAnswers]'. [update] is what `./gradlew :core:updateGoldens` runs.
 *
 * It never writes what the released packs decide about the fixture repos: that is pinned by hand in `GoldensTest`. A pinned
 * verdict changes only when its fixture repo or its canned answers change in the same commit, or when the user accepts, in the
 * pull request, that a check's bug fix moved it; otherwise the pack gets its next version (DESIGN.md §5.3).
 */
internal object Goldens {
    private const val EXTENSION = ".json"
    private const val CHECK_SECONDS = 30L

    private val json = Json {
        prettyPrint = true
        encodeDefaults = true
    }

    private val repoRoot: Path = Path.of(System.getProperty("repo.root"))

    val root: Path = repoRoot.resolve("fixtures").resolve("expected")

    /** The pairs that have a golden file in [root], by check then repo. A name that starts with a dot is nobody's. */
    fun pairs(root: Path = this.root): List<GoldenPair> =
        entries(root)
            .filter { it.size == 2 && it[1].endsWith(EXTENSION) && Files.isRegularFile(root.resolve(it[0]).resolve(it[1])) }
            .map { GoldenPair(it[0], it[1].removeSuffix(EXTENSION)) }
            .sortedWith(compareBy({ it.check }, { it.repo }))

    /** What else is in [root]: a file at the top, a file that is not `.json`, a directory below a check's, anything deeper. */
    fun strays(root: Path = this.root): List<String> {
        val goldens = pairs(root).map { it.path }.toSet()
        return entries(root)
            .filterNot { it.size == 1 && Files.isDirectory(root.resolve(it[0])) }
            .map { it.joinToString("/") }
            .filterNot { it in goldens }
            .sorted()
    }

    /** Every path below [root] as its names, leaving out whatever has a name that starts with a dot. */
    private fun entries(root: Path): List<List<String>> = Files.walk(root).use { paths ->
        paths.map { path -> root.relativize(path).map(Path::toString) }
            .filter { names -> names.isNotEmpty() && names.none { it.startsWith(".") } }
            .toList()
    }

    /** The fixture repos, by name. */
    fun repos(): List<String> = Files.list(repoRoot.resolve("fixtures").resolve("repos")).use { dirs ->
        dirs.filter(Files::isDirectory).map { it.fileName.toString() }.toList().sorted()
    }

    /** The checks Anubis has, by id. */
    fun checkIds(): List<String> = catalog(repos().first()).checks.map { it.id.value }.sorted()

    /** The built-in packs and checks, with the canned answers for [repo]. */
    fun catalog(repo: String): Catalog =
        Catalog.builtIn(
            testClients(
                GoldenAnswers.github(repo),
                GoldenAnswers.maven(),
                GoldenAnswers.npm(),
                GoldenAnswers.images(),
                GoldenAnswers.artifacts(repo),
            ),
            GoldenAnswers.clock,
        )

    /** What the check of [pair] measures on its repo, as `anubis try <check> --repo <fixture>` runs it. */
    fun measure(pair: GoldenPair): CheckOutcome {
        val check = catalog(pair.repo).checks.single { it.id.value == pair.check }
        val repo = RepoRef.of("https://github.com/liveweird/${pair.repo}")
        val workspace = Workspace { DirectoryTree(TestGit.fixture(pair.repo)) }
        val context = CheckContext(repo, LazyRepoSource(workspace, repo))
        return CheckRuntime(Duration.ofSeconds(CHECK_SECONDS)).runAll(context, listOf(check)).single().outcome
    }

    /** The text of the golden file of [pair] for [outcome]. */
    fun render(pair: GoldenPair, outcome: CheckOutcome): String {
        val file = GoldenFile(
            check = pair.check,
            repo = pair.repo,
            error = outcome.error,
            provenance = outcome.provenance?.let { GoldenProvenance(it.source, it.version) },
            measurements = outcome.measurements.map { GoldenMeasurement(it.name, it.value, it.unit, it.direction.name) },
            findings = outcome.findings.map { GoldenFinding(it.path, it.line, it.severity.name, it.message) },
        )
        return json.encodeToString(GoldenFile.serializer(), file) + "\n"
    }

    /**
     * Writes the golden files in [root]: with no [named] pairs, every one that exists; otherwise those `<check>/<repo>` pairs, added
     * or rewritten. Nothing is deleted. Returns one line per file (`unchanged`, `updated` or `added`) and a summary line. A name
     * that is not a check of Anubis and a fixture repo is an [IllegalArgumentException] that lists both.
     */
    fun update(root: Path, named: List<String>): List<String> {
        val pairs = if (named.isEmpty()) pairs(root) else named.distinct().map(::parse)
        val lines = pairs.map { write(root, it) }
        val counts = listOf("unchanged", "updated", "added").map { verb -> lines.count { it.startsWith("$verb ") } }
        return lines + "${lines.size} golden(s) in $root: ${counts[0]} unchanged, ${counts[1]} updated, ${counts[2]} added"
    }

    private fun write(root: Path, pair: GoldenPair): String {
        val target = root.resolve(pair.path)
        val text = render(pair, measure(pair))
        val before = if (Files.exists(target)) Files.readString(target) else null
        if (before != text) {
            Files.createDirectories(target.parent)
            Files.writeString(target, text)
        }
        val verb = when (before) {
            null -> "added"
            text -> "unchanged"
            else -> "updated"
        }
        return "$verb ${pair.path}"
    }

    private fun parse(name: String): GoldenPair {
        val parts = name.split("/")
        val known = parts.size == 2 && parts[0] in checkIds() && parts[1] in repos()
        require(known) { "'$name' is not <check>/<repo>; checks: ${checkIds().joinToString()}; repos: ${repos().joinToString()}" }
        return GoldenPair(parts[0], parts[1])
    }
}
