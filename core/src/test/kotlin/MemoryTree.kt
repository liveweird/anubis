package ch.nokillswit.anubis

import ch.nokillswit.anubis.model.RepoFile
import ch.nokillswit.anubis.model.RepoTree

/** A tree held in memory: the text of each file by path, and the [links] (symlink path to target). [reads] counts the files read. */
class MemoryTree(
    private val contents: Map<String, String>,
    override val commit: String? = null,
    override val links: Map<String, String> = emptyMap(),
) : RepoTree {
    var reads = 0
        private set

    override val files: List<RepoFile> = contents.map { RepoFile(it.key, it.value.toByteArray().size.toLong()) }.sortedBy { it.path }

    override fun head(path: String, maxBytes: Int): String? {
        reads++
        return contents[path]?.let { String(it.toByteArray().copyOf(minOf(maxBytes, it.toByteArray().size)), Charsets.UTF_8) }
    }
}
