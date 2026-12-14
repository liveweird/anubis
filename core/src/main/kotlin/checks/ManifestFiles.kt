package ch.nokillswit.anubis.checks

import ch.nokillswit.anubis.model.RepoFile
import ch.nokillswit.anubis.model.RepoTree

/** A manifest the update-gap checks cannot read: absent, over the bound, or outside the subset they understand. One line. */
class UnreadableManifest(val reason: String, cause: Throwable? = null) : IllegalArgumentException(reason, cause)

/** Whole-file reads of manifests: half a manifest would be a wrong answer, so a file over the bound is refused, not cut. */
object ManifestFiles {
    /**
     * The largest manifest read (the family's package locks are under 0.5 MB). A workflow of `ci-job-times` is read to this bound,
     * but [YamlGuard] refuses a text over 3 Mi code points (the YAML engine's own limit), so for it the bound is about 3 MiB.
     */
    const val MAX_BYTES = 4 * 1024 * 1024

    /** The largest workflow file read: the family's are under 20 KB, and a YAML parser's cost grows with the text it is given. */
    const val MAX_WORKFLOW_BYTES = 512 * 1024

    /** The largest Dockerfile read: the family's are under 5 KB, and its reader is linear in the text it is given. */
    const val MAX_DOCKERFILE_BYTES = 512 * 1024

    /**
     * The largest compose file read: the family's are under 5 KB, and a YAML parser's cost grows with the text it is given (a tree
     * of nodes that each keep their path). With [YamlGuard]'s limits, the tree a file of 64 KiB may build holds about 45 MB at
     * most; `ComposeFilesTest` measures the worst shapes that pass.
     */
    const val MAX_COMPOSE_BYTES = 64 * 1024

    /** The text of the file at [path] in [tree]; [UnreadableManifest] when it is absent, over [maxBytes] or cannot be read. */
    fun read(tree: RepoTree, path: String, maxBytes: Int = MAX_BYTES): String {
        val file = tree.files.firstOrNull { it.path == path } ?: refuse("$path is not in the repo")
        return read(tree, file, maxBytes)
    }

    /** The text of [file], a file of [tree] the caller already holds (no search of the tree); refused as [read] refuses. */
    fun read(tree: RepoTree, file: RepoFile, maxBytes: Int): String {
        checkSize(file, maxBytes)
        return tree.head(file.path, file.size.toInt()) ?: refuse("${file.path} is listed but cannot be read")
    }

    /** [UnreadableManifest] when [file] is over [maxBytes]: the one message of every whole-file read. */
    fun checkSize(file: RepoFile, maxBytes: Int) {
        if (file.size > maxBytes) refuse("${file.path} is ${file.size} bytes, over the $maxBytes bytes read")
    }

    private fun refuse(reason: String): Nothing = throw UnreadableManifest(reason)
}
