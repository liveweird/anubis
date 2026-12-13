package ch.nokillswit.anubis.facts

import ch.nokillswit.anubis.checks.Budgets
import ch.nokillswit.anubis.checks.ReadBounds
import ch.nokillswit.anubis.checks.TestFiles
import ch.nokillswit.anubis.ci.REPORTS_ARTIFACT
import ch.nokillswit.anubis.model.CiFacts
import ch.nokillswit.anubis.model.DocsFacts
import ch.nokillswit.anubis.model.GradleFacts
import ch.nokillswit.anubis.model.Limits
import ch.nokillswit.anubis.model.NpmPackage
import ch.nokillswit.anubis.model.OwnFiles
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

/** Test code is the repo's own, but a spec in these directories is a test's input, not the repo's API. */
private val SPEC_EXCLUDED_DIRS = setOf("test", "tests", "e2e")
private val SPEC_EXTENSIONS = setOf("yaml", "yml", "json")

/** How much of a candidate spec is read: a spec says what it is at the top. */
private const val SPEC_HEAD_BYTES = 4096
private val YAML_SPEC_KEY = Regex("(?m)^[\"']?(?:openapi|swagger)[\"']?\\s*:")

/** JSON: `{"openapi": …` on the first line, or a key with at most four columns of indentation (an approximation of top level). */
private val JSON_SPEC_KEY = Regex("(?m)^(?:\\{\\s*|[ \\t]{0,4})\"(?:openapi|swagger)\"\\s*:")


private const val CLAUDE_DOCS = ".claude/docs/"
private const val WORKFLOWS = ".github/workflows/"

/**
 * A workflow step or flow mapping that names the artifact `anubis-reports` (`name: anubis-reports`, quoted or not, a step's first key
 * with its `- `, or inside `{ ... }`). Matched per line, never across lines, so the work is linear in the text.
 */
private val REPORTS_NAME = listOf(
    Regex("(?m)^[ \\t]*(?:-[ \\t]+)?[\"']?name[\"']?[ \\t]*:[ \\t]*[\"']?${Regex.escape(REPORTS_ARTIFACT)}[\"']?[ \\t]*(?:#.*)?$"),
    Regex("[{,][ \\t]*[\"']?name[\"']?[ \\t]*:[ \\t]*[\"']?${Regex.escape(REPORTS_ARTIFACT)}[\"']?[ \\t]*[,}]"),
)

/**
 * A step that uploads an artifact: `uses: actions/upload-artifact` or `actions/upload-artifact/merge` at any ref (or none), the
 * action's name in any case (GitHub reads it so), in the same shapes as [REPORTS_NAME]. Naming the artifact is not uploading it.
 */
private const val UPLOAD_ACTION = "actions/upload-artifact(?:/merge)?(?:@[^\\s\"',}]*)?"
private val REPORTS_UPLOAD = listOf(
    Regex("(?mi)^[ \\t]*(?:-[ \\t]+)?[\"']?uses[\"']?[ \\t]*:[ \\t]*[\"']?$UPLOAD_ACTION[\"']?[ \\t]*(?:#.*)?$"),
    Regex("(?i)[{,][ \\t]*[\"']?uses[\"']?[ \\t]*:[ \\t]*[\"']?$UPLOAD_ACTION[\"']?[ \\t]*[,}]"),
)

/** The names the `package.json` at [path], whose text is [text], depends on, sorted; one that is no JSON object is [RepoUnreadable]. */
private fun dependencyNames(path: String, text: String): List<String> {
    val root = try {
        Json.parseToJsonElement(text) as? JsonObject
    } catch (e: SerializationException) {
        throw RepoUnreadable("$path is not valid JSON", e)
    } ?: throw RepoUnreadable("$path is not a JSON object")
    return DEPENDENCY_SECTIONS.flatMap { (root[it] as? JsonObject)?.keys.orEmpty() }.toSortedSet().toList()
}

/** Whether [workflow], a workflow's text, uploads the artifact Anubis reads: it names it, and has a step that uploads artifacts. */
private fun uploadsReportsArtifact(workflow: String): Boolean =
    REPORTS_NAME.any { it.containsMatchIn(workflow) } && REPORTS_UPLOAD.any { it.containsMatchIn(workflow) }

private val DEPENDABOT = setOf(".github/dependabot.yml", ".github/dependabot.yaml")

/** The facts of a repo (DESIGN.md M2-1): a pure function of its tree, so a directory and its commit give equal facts. */
object FactDetector {
    /**
     * The facts of [tree]; a breached bound of [limits] or a file that cannot be read is [RepoUnreadable]. The files are read in
     * batches of at most [batchBytes] ([FileReads]), which never changes which bound fails first.
     */
    fun detect(tree: RepoTree, limits: Limits = Limits(), batchBytes: Long = ReadBounds.BATCH_BYTES): RepoFacts =
        Detection(limits, FileReads(tree, limits, batchBytes), tree.files).facts()
}

private class Detection(private val limits: Limits, private val reads: FileReads, listed: List<RepoFile>) {
    /** Only the repo's own files are evidence: [OwnFiles.isOwn]. */
    private val files: List<RepoFile> = listed.filter { OwnFiles.isOwn(it.path) }.sortedBy { it.path }
    private val byPath: Map<String, RepoFile> = files.associateBy { it.path }
    private val paths: Set<String> = byPath.keys

    fun facts(): RepoFacts {
        val languages = LANGUAGE_EXTENSIONS.mapNotNull { (trait, extensions) ->
            files.count { extensionOf(it.path) in extensions }.takeIf { it > 0 }?.let { trait to it }
        }.toMap()
        val gradle = gradle()
        val npm = npm()
        val dependencies = npm.flatMap { it.dependencies }.toSet()
        val dockerfiles = paths.filter { isDockerfile(nameOf(it)) }.sorted()
        val composeFiles = paths.filter { isComposeFile(nameOf(it)) }.sorted()
        val ci = ci()
        val traits = buildSet {
            addAll(languages.keys)
            if (files.any { nameOf(it.path) in GRADLE_FILES }) add(Trait.GRADLE)
            if (npm.isNotEmpty()) add(Trait.NPM)
            if (hasKtor(gradle)) add(Trait.KTOR)
            if ("react" in dependencies) add(Trait.REACT)
            if ("vite" in dependencies) add(Trait.VITE)
            if (dockerfiles.isNotEmpty()) add(Trait.DOCKER)
            if (composeFiles.isNotEmpty()) add(Trait.COMPOSE)
            if (uploadsReports(ci.workflows)) add(Trait.CI_REPORTS)
        }
        return RepoFacts(
            traits = traits.toSortedSet(),
            languages = languages,
            gradle = gradle,
            npm = npm,
            openApiSpecs = openApiSpecs(),
            e2e = TestFiles.e2eConfigDirs(paths),
            docs = docs(),
            ci = ci,
            dockerfiles = dockerfiles,
            composeFiles = composeFiles,
        )
    }

    private fun gradle() = GradleFacts(
        modules = files.filter { nameOf(it.path) in GRADLE_BUILD_FILES }.map { dirOf(it.path) }.distinct().sorted(),
        versionCatalog = VERSION_CATALOG.takeIf { it in paths },
    )

    private fun hasKtor(gradle: GradleFacts): Boolean {
        val catalog = listOfNotNull(gradle.versionCatalog)
        val buildScripts = files.filter { nameOf(it.path) in GRADLE_BUILD_FILES }.map { it.path }
        val plan = reads.plan((catalog + buildScripts).map { whole(byPath.getValue(it)) })
        return (catalog + buildScripts).any { KTOR_GROUP in plan.take() }
    }

    private fun npm(): List<NpmPackage> {
        val manifests = files.filter { nameOf(it.path) == "package.json" }
        val plan = reads.plan(manifests.map(::whole))
        return manifests.map { file ->
            val dir = dirOf(file.path)
            val beside = { name: String -> if (dir == ".") name else "$dir/$name" }
            NpmPackage(dir, LOCKFILES.firstOrNull { beside(it) in paths }, dependencyNames(file.path, plan.take()))
        }.sortedBy { it.dir }
    }

    private fun openApiSpecs(): List<String> {
        val candidates = files.filter { isSpecCandidate(it.path) }
        val plan = reads.plan(candidates.map { Want(it, minOf(SPEC_HEAD_BYTES, limits.maxReadBytes), strict = false) })
        return candidates.map { it.path }.filter { path ->
            val key = if (extensionOf(path) == "json") JSON_SPEC_KEY else YAML_SPEC_KEY
            key.containsMatchIn(plan.take())
        }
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

    /**
     * Whether any of [workflows] uploads the artifact, each read up to the read bound: a longer tail is not looked at (no workflow
     * of this agreement is that long). An empty one is not read, and says nothing.
     */
    private fun uploadsReports(workflows: List<String>): Boolean {
        val listed = workflows.map { byPath.getValue(it) }.filter { it.size > 0 }
        val plan = reads.plan(listed.map { Want(it, limits.maxReadBytes, strict = false) })
        return listed.any { uploadsReportsArtifact(plan.take()) }
    }

    /** A whole file (a file over the read bound is [RepoUnreadable]: half a manifest would be a wrong answer). */
    private fun whole(file: RepoFile) = Want(file, limits.maxReadBytes, strict = true)
}

/**
 * Whether a file named [name] is a Dockerfile, in any case: `Dockerfile`, `Containerfile`, `Dockerfile.<x>` or `<x>.dockerfile`.
 * `<x>.dockerignore` (which BuildKit reads beside a Dockerfile) is never one, nor is a document about one (`dockerfile.md`,
 * `Dockerfile.txt`).
 */
private fun isDockerfile(name: String): Boolean {
    val lower = name.lowercase()
    return !lower.endsWith(".dockerignore") && DOC_SUFFIXES.none { lower.endsWith(it) } &&
        (lower == "dockerfile" || lower == "containerfile" || lower.startsWith("dockerfile.") || lower.endsWith(".dockerfile"))
}

/** The endings of a document, never a Dockerfile even when its name starts with `Dockerfile.`. */
private val DOC_SUFFIXES = listOf(".md", ".markdown", ".txt", ".rst", ".adoc")

/**
 * Whether a file named [name] is a compose file, in any case: `compose.yaml`, `compose.yml`, `docker-compose.yaml`,
 * `docker-compose.yml`, or one of those with a word before the extension (`compose.sso.yaml`, `docker-compose.real-toadie.yml`).
 */
private fun isComposeFile(name: String): Boolean {
    val lower = name.lowercase()
    return COMPOSE_PREFIXES.filter { lower.startsWith(it) }.any { prefix ->
        val rest = lower.removePrefix(prefix)
        COMPOSE_EXTENSIONS.any { rest == it || (rest.endsWith(".$it") && rest.length > it.length + 1) }
    }
}

private val COMPOSE_PREFIXES = listOf("compose.", "docker-compose.")
private val COMPOSE_EXTENSIONS = listOf("yaml", "yml")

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
