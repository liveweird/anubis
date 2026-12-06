package ch.nokillswit.anubis.facts

import ch.nokillswit.anubis.checks.Budgets
import ch.nokillswit.anubis.model.CiFacts
import ch.nokillswit.anubis.model.DocsFacts
import ch.nokillswit.anubis.model.GradleFacts
import ch.nokillswit.anubis.model.Limits
import ch.nokillswit.anubis.model.NpmPackage
import ch.nokillswit.anubis.model.RepoFacts
import ch.nokillswit.anubis.model.RepoFile
import ch.nokillswit.anubis.model.RepoTree
import ch.nokillswit.anubis.model.RepoUnreadable
import ch.nokillswit.anubis.model.Trait
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/** Source files by extension, one language trait each. */
private val LANGUAGE_EXTENSIONS = mapOf(
    Trait.KOTLIN to setOf("kt"),
    Trait.TYPESCRIPT to setOf("ts", "tsx"),
    Trait.JAVASCRIPT to setOf("js", "jsx", "mjs", "cjs"),
    Trait.PYTHON to setOf("py"),
)

private val GRADLE_BUILD_FILES = setOf("build.gradle", "build.gradle.kts")
private val GRADLE_FILES = GRADLE_BUILD_FILES + setOf("settings.gradle", "settings.gradle.kts")
private const val VERSION_CATALOG = "gradle/libs.versions.toml"
private const val KTOR_GROUP = "io.ktor"

private val LOCKFILES = listOf("package-lock.json", "yarn.lock", "pnpm-lock.yaml", "bun.lockb", "bun.lock")
private val DEPENDENCY_SECTIONS = listOf("dependencies", "devDependencies", "peerDependencies", "optionalDependencies")

/** Directories that hold other repos' shapes (fixtures, samples, test data), never evidence about this repo. */
private val SAMPLE_DIRS = setOf("fixtures", "samples", "sample-data", "examples", "testdata")

/** `src/<test set>/resources`: three directories. */
private const val TEST_RESOURCES_DEPTH = 3

/** Somebody else's code or build output (a directory and its commit must give equal facts, so every tree is held to this). */
private val FOREIGN_DIRS = setOf("node_modules", "build", ".gradle")

/** Test code is the repo's own, but a spec in these directories is a test's input, not the repo's API. */
private val SPEC_EXCLUDED_DIRS = setOf("test", "tests", "e2e")
private val SPEC_EXTENSIONS = setOf("yaml", "yml", "json")

/** How much of a candidate spec is read: a spec says what it is at the top. */
private const val SPEC_HEAD_BYTES = 4096
private val YAML_SPEC_KEY = Regex("(?m)^[\"']?(?:openapi|swagger)[\"']?\\s*:")

/** JSON: `{"openapi": …` on the first line, or a key with at most four columns of indentation (an approximation of top level). */
private val JSON_SPEC_KEY = Regex("(?m)^(?:\\{\\s*|[ \\t]{0,4})\"(?:openapi|swagger)\"\\s*:")

private val E2E_CONFIG = Regex("^(?:playwright|cypress)[^/]*\\.config\\.\\w+$")

private const val CLAUDE_DOCS = ".claude/docs/"
private const val WORKFLOWS = ".github/workflows/"
private val DEPENDABOT = setOf(".github/dependabot.yml", ".github/dependabot.yaml")

/** The facts of a repo (DESIGN.md M2-1): a pure function of its tree, so a directory and its commit give equal facts. */
object FactDetector {
    /** The facts of [tree]; a breached bound of [limits] or a file that cannot be read is [RepoUnreadable]. */
    fun detect(tree: RepoTree, limits: Limits = Limits()): RepoFacts = Detection(tree, limits).facts()
}

private class Detection(private val tree: RepoTree, private val limits: Limits) {
    /** Only the repo's own files are evidence: [isOwn]. */
    private val files: List<RepoFile> = tree.files.filter { isOwn(it.path) }.sortedBy { it.path }
    private val sizes: Map<String, Long> = files.associate { it.path to it.size }
    private val paths: Set<String> = sizes.keys
    private var reads = 0

    fun facts(): RepoFacts {
        val languages = LANGUAGE_EXTENSIONS.mapNotNull { (trait, extensions) ->
            files.count { extensionOf(it.path) in extensions }.takeIf { it > 0 }?.let { trait to it }
        }.toMap()
        val gradle = gradle()
        val npm = npm()
        val dependencies = npm.flatMap { it.dependencies }.toSet()
        val traits = buildSet {
            addAll(languages.keys)
            if (files.any { nameOf(it.path) in GRADLE_FILES }) add(Trait.GRADLE)
            if (npm.isNotEmpty()) add(Trait.NPM)
            if (hasKtor(gradle)) add(Trait.KTOR)
            if ("react" in dependencies) add(Trait.REACT)
            if ("vite" in dependencies) add(Trait.VITE)
        }
        return RepoFacts(
            traits = traits.toSortedSet(),
            languages = languages,
            gradle = gradle,
            npm = npm,
            openApiSpecs = openApiSpecs(),
            e2e = files.filter { E2E_CONFIG.matches(nameOf(it.path)) }.map { dirOf(it.path) }.distinct().sorted(),
            docs = docs(),
            ci = ci(),
        )
    }

    private fun gradle() = GradleFacts(
        modules = files.filter { nameOf(it.path) in GRADLE_BUILD_FILES }.map { dirOf(it.path) }.distinct().sorted(),
        versionCatalog = VERSION_CATALOG.takeIf { it in paths },
    )

    private fun hasKtor(gradle: GradleFacts): Boolean {
        val catalog = listOfNotNull(gradle.versionCatalog)
        val buildScripts = files.filter { nameOf(it.path) in GRADLE_BUILD_FILES }.map { it.path }
        return (catalog + buildScripts).any { KTOR_GROUP in readWhole(it) }
    }

    private fun npm(): List<NpmPackage> = files.filter { nameOf(it.path) == "package.json" }.map { file ->
        val dir = dirOf(file.path)
        val beside = { name: String -> if (dir == ".") name else "$dir/$name" }
        NpmPackage(dir, LOCKFILES.firstOrNull { beside(it) in paths }, dependencyNames(file.path))
    }.sortedBy { it.dir }

    private fun dependencyNames(path: String): List<String> {
        val root = try {
            Json.parseToJsonElement(readWhole(path)) as? JsonObject
        } catch (e: SerializationException) {
            throw RepoUnreadable("$path is not valid JSON", e)
        } ?: throw RepoUnreadable("$path is not a JSON object")
        return DEPENDENCY_SECTIONS.flatMap { (root[it] as? JsonObject)?.keys.orEmpty() }.toSortedSet().toList()
    }

    private fun openApiSpecs(): List<String> = files.map { it.path }.filter(::isSpecCandidate).filter { path ->
        val key = if (extensionOf(path) == "json") JSON_SPEC_KEY else YAML_SPEC_KEY
        key.containsMatchIn(read(path, minOf(SPEC_HEAD_BYTES, limits.maxReadBytes)))
    }

    private fun docs() = DocsFacts(
        claudeMd = "CLAUDE.md" in paths,
        readme = "README.md" in paths,
        claudeDocs = paths.filter { directChild(it, CLAUDE_DOCS) && it.endsWith(".md") }.sorted(),
        markdownFiles = paths.count { it.endsWith(".md") },
    )

    private fun ci() = CiFacts(
        workflows = paths.filter { directChild(it, WORKFLOWS) && (it.endsWith(".yml") || it.endsWith(".yaml")) }.sorted(),
        budgets = Budgets.PATH in paths,
        dependabot = paths.any { it in DEPENDABOT },
    )

    /** A whole file (a file over the read bound is [RepoUnreadable]: half a manifest would be a wrong answer). */
    private fun readWhole(path: String): String {
        val size = sizes.getValue(path)
        if (size > limits.maxReadBytes) throw RepoUnreadable("$path is larger than ${limits.maxReadBytes} bytes")
        return read(path, size.toInt())
    }

    private fun read(path: String, maxBytes: Int): String {
        reads++
        if (reads > limits.maxReads) throw RepoUnreadable("reading the repo takes more than ${limits.maxReads} file reads")
        return tree.head(path, maxBytes) ?: throw RepoUnreadable("$path is listed but cannot be read")
    }

}

/**
 * Whether [path] is the repo's own: none of its directories is a sample directory or somebody else's code, and it does not
 * lie in test resources (`src/test/resources`, `src/<name>Test/resources`).
 */
private fun isOwn(path: String): Boolean {
    val dirs = path.split('/').dropLast(1)
    val inTestResources = dirs.windowed(TEST_RESOURCES_DEPTH).any { (src, set, resources) ->
        src == "src" && resources == "resources" && (set == "test" || set.endsWith("Test"))
    }
    return !inTestResources && dirs.none { it in SAMPLE_DIRS || it in FOREIGN_DIRS }
}

private fun isSpecCandidate(path: String): Boolean {
    val lower = path.lowercase()
    return extensionOf(path) in SPEC_EXTENSIONS && ("openapi" in lower || "swagger" in lower) &&
        path.split('/').dropLast(1).none { it in SPEC_EXCLUDED_DIRS }
}

private fun directChild(path: String, dir: String) = path.startsWith(dir) && '/' !in path.removePrefix(dir)

private fun nameOf(path: String) = path.substringAfterLast('/')

private fun extensionOf(path: String) = nameOf(path).substringAfterLast('.', "")

/** `.` for a file at the root. */
private fun dirOf(path: String) = path.substringBeforeLast('/', ".")
