package ch.nokillswit.anubis.manifest

import ch.nokillswit.anubis.git.Git
import java.nio.file.Path
import java.time.Duration

/** How long one git command may take by default. */
private const val TIMEOUT_SECONDS = 30L

/** The pack manifests as a released version had them: read from git, never from a checkout. */
class GitPacks(executable: String = "git", timeout: Duration = Duration.ofSeconds(TIMEOUT_SECONDS)) {
    private val git = Git(executable, timeout)

    /**
     * The manifests under [packs] (a directory in a git work tree) as they were at [ref], a tag such as `v0.6.0`. A ref before
     * the directory existed has none.
     */
    fun read(packs: Path, ref: String): PackSet {
        require(ref.isNotBlank() && !ref.startsWith("-")) { "'$ref' is not a git ref" }
        val parent = packs.toAbsolutePath().normalize().parent
        val name = packs.toAbsolutePath().normalize().fileName.toString()
        // Paths are relative to the parent directory: `ls-tree` lists them so, and `<ref>:./<path>` reads them so.
        // -z: names come raw, NUL-separated (without it, git quotes unusual ones and they would not match).
        val listing = git.text(parent, listOf("ls-tree", "-r", "-z", "--name-only", ref, "--", "$name/"))
        val paths = listing.split('\u0000').filter { it.endsWith("/${PackManifests.FILE}") }.map { it.removePrefix("$name/") }
        return PackManifests.read(paths) { path -> git.text(parent, listOf("show", "$ref:./$name/$path")) }
    }
}
