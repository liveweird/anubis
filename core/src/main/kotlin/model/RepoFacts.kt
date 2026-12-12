package ch.nokillswit.anubis.model

/**
 * What a repo IS, in words a pack can name in `appliesTo` (DESIGN.md M2-1). A trait says what the repo contains, never which
 * tool or artifact a check demands of it: there is no `kover` or `vitest` trait, a repo without them is the one that fails. The one
 * trait about CI, [CI_REPORTS], is the repo's own agreement with Anubis (a workflow uploads the artifact `anubis-reports`, Q11), the
 * way a Dockerfile is what makes a repo [DOCKER].
 */
enum class Trait(val id: String) {
    KOTLIN("kotlin"),
    TYPESCRIPT("typescript"),
    JAVASCRIPT("javascript"),
    PYTHON("python"),
    GRADLE("gradle"),
    NPM("npm"),
    KTOR("ktor"),
    REACT("react"),
    VITE("vite"),
    DOCKER("docker"),
    COMPOSE("compose"),
    CI_REPORTS("ci-reports"),
    ;

    companion object {
        /** The trait named [id], or `null` when there is none. */
        fun of(id: String): Trait? = entries.firstOrNull { it.id == id }
    }
}

/** A file of a repo's tree: its [path] relative to the root (`/`-separated, no leading `/`) and its size in bytes. */
data class RepoFile(val path: String, val size: Long)

/** A repo that could not be read (git failed, a directory is unlistable, a [Limits] bound is breached): never a partial answer. */
class RepoUnreadable(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

/**
 * The files of a repo at one point in time, read-only. Nothing in it is written out or executed. Symlinks and submodules are
 * not files of the tree; the symlinks are listed in [links], never followed.
 */
interface RepoTree {
    /** The commit the tree is at, or `null` for a plain directory. */
    val commit: String?

    /** Every file, sorted by path. */
    val files: List<RepoFile>

    /**
     * Every symlink that is the repo's own ([OwnFiles.isOwn]): its path (as for [files]) to its target as written (relative to
     * the link's directory, or absolute), sorted by path. A target is only text: it may name a file, a directory, something
     * outside the repo or nothing at all.
     */
    val links: Map<String, String>

    /**
     * The first [maxBytes] bytes of the file at [path] as UTF-8 text (a cut multi-byte character becomes U+FFFD), or `null`
     * when the tree has no such file. A file that cannot be read is [RepoUnreadable].
     */
    fun head(path: String, maxBytes: Int): String?

    /**
     * The whole text of each of [files], by path, as [head] decodes it. A file that is not in the tree, or cannot be read, is
     * [RepoUnreadable]. The caller bounds and batches: the answer is held in memory, so it asks for as many files at a time as
     * it can afford (a [GitTree][ch.nokillswit.anubis.workspace.GitTree] reads them all with one git command and refuses a
     * request over a bound of its own). The default reads each file through [head].
     */
    fun read(files: List<RepoFile>): Map<String, String> = files.associate { file ->
        file.path to (head(file.path, minOf(file.size, Int.MAX_VALUE.toLong()).toInt()) ?: throw notAFile(file.path))
    }
}

/** The one failure for a path that is no file of the tree. */
internal fun notAFile(path: String) = RepoUnreadable("$path is not a file of the tree")

/** The bounds a read is held to; a breach is [RepoUnreadable], never a truncated answer. */
data class Limits(
    val maxFiles: Int = DEFAULT_MAX_FILES,
    val maxReadBytes: Int = DEFAULT_MAX_READ_BYTES,
    val maxReads: Int = DEFAULT_MAX_READS,
) {
    init {
        require(maxFiles >= 1 && maxReadBytes >= 1 && maxReads >= 1) { "a limit is at least 1" }
    }

    companion object {
        const val DEFAULT_MAX_FILES = 100_000
        const val DEFAULT_MAX_READ_BYTES = 1024 * 1024
        const val DEFAULT_MAX_READS = 200
    }
}

/** Gradle: the directories holding a build script (`.` is the root) and the version catalog's path, when there is one. */
data class GradleFacts(val modules: List<String>, val versionCatalog: String?)

/** One `package.json`: its directory (`.` is the root), the lockfile beside it and the names it depends on, sorted. */
data class NpmPackage(val dir: String, val lockfile: String?, val dependencies: List<String>)

/** The documentation a repo keeps: the root `CLAUDE.md` and `README.md`, `.claude/docs`, and the markdown count. */
data class DocsFacts(val claudeMd: Boolean, val readme: Boolean, val claudeDocs: List<String>, val markdownFiles: Int)

/** The CI a repo has: its workflow files, the budgets file (`Budgets.PATH`) and Dependabot's configuration. */
data class CiFacts(val workflows: List<String>, val budgets: Boolean, val dependabot: Boolean)

/**
 * What is true of a repo, as a pure function of its [RepoTree] (the fact detector): no clock, no absolute path, lists sorted,
 * so a directory and its commit give equal facts.
 */
data class RepoFacts(
    val traits: Set<Trait>,
    /** The number of files per language trait (only the languages the repo has). */
    val languages: Map<Trait, Int>,
    val gradle: GradleFacts,
    val npm: List<NpmPackage>,
    val openApiSpecs: List<String>,
    /** The directories holding a Playwright or Cypress configuration (`.` is the root). */
    val e2e: List<String>,
    val docs: DocsFacts,
    val ci: CiFacts,
    /** The repo's own Dockerfiles (`Dockerfile`, `Containerfile`, `Dockerfile.<x>`, `<x>.dockerfile`), sorted. */
    val dockerfiles: List<String>,
    /**
     * The repo's own compose files (`compose.yaml`, `compose.yml`, `docker-compose.yaml`, `docker-compose.yml`, and `compose.<x>.yaml`
     * or `docker-compose.<x>.yml` of them, in any case), sorted.
     */
    val composeFiles: List<String>,
)

/** Where a repo's tree and facts come from: the tree read once, the facts detected once. Both throw [RepoUnreadable]. */
interface RepoSource {
    val tree: RepoTree
    val facts: RepoFacts

    /** No repo behind it: a run without a workspace (a unit test of a check that reads nothing). Using it is a bug. */
    object None : RepoSource {
        override val tree: RepoTree get() = error("this run has no repo source")
        override val facts: RepoFacts get() = error("this run has no repo source")
    }
}
