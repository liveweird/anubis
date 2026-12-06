package ch.nokillswit.anubis.workspace

import ch.nokillswit.anubis.git.Git
import ch.nokillswit.anubis.git.GitException
import ch.nokillswit.anubis.model.Limits
import ch.nokillswit.anubis.model.RepoFile
import ch.nokillswit.anubis.model.RepoTree
import ch.nokillswit.anubis.model.RepoUnreadable
import java.nio.file.Path

/** `<mode> <type> <object> <size>TAB<path>`, one NUL-terminated entry of `git ls-tree -r -l -z`. */
private val LS_TREE_ENTRY = Regex("^(\\d+) (\\w+) +([0-9a-f]+) +(\\d+|-)\t(.+)$", RegexOption.DOT_MATCHES_ALL)

private const val MODE_GROUP = 1
private const val TYPE_GROUP = 2
private const val OID_GROUP = 3
private const val SIZE_GROUP = 4
private const val PATH_GROUP = 5

/** The mode git gives a symlink. */
private const val SYMLINK_MODE = "120000"

/** An entry of the listing; [size] is `-` for what is no blob. */
private class Entry(val mode: String, val type: String, val oid: String, val size: String, val path: String) {
    val isFile get() = type == "blob" && mode != SYMLINK_MODE
}

private fun parse(entry: String): Entry {
    val match = LS_TREE_ENTRY.matchEntire(entry) ?: throw RepoUnreadable("git ls-tree printed an entry that is not understood")
    val groups = match.groupValues
    return Entry(groups[MODE_GROUP], groups[TYPE_GROUP], groups[OID_GROUP], groups[SIZE_GROUP], groups[PATH_GROUP])
}

/** What a listing may take per file at most; a longer one is not a repo Anubis reads. */
private const val LISTING_BYTES_PER_FILE = 1024L

/**
 * The tree of [commit] in the git repository at [dir] (a bare snapshot or a work tree), read from the object store: nothing is
 * checked out. Symlinks and submodules are no files of the tree. Any git failure is [RepoUnreadable].
 */
class GitTree(private val git: Git, private val dir: Path, override val commit: String, limits: Limits = Limits()) : RepoTree {
    private val objects: Map<String, String>
    override val files: List<RepoFile>

    init {
        val listing = try {
            git.bytes(dir, listOf("ls-tree", "-r", "-l", "-z", commit), limits.maxFiles * LISTING_BYTES_PER_FILE)
        } catch (e: GitException) {
            throw RepoUnreadable("the tree of $commit cannot be listed: ${e.message}", e)
        }
        val entries = String(listing, Charsets.UTF_8).split('\u0000').filter { it.isNotEmpty() }.map(::parse)
            .filter { it.isFile }
        if (entries.size > limits.maxFiles) throw RepoUnreadable("the tree of $commit has more than ${limits.maxFiles} files")
        files = entries.map { RepoFile(it.path, it.size.toLong()) }.sortedBy { it.path }
        objects = entries.associate { it.path to it.oid }
    }

    override fun head(path: String, maxBytes: Int): String? {
        val oid = objects[path] ?: return null
        return try {
            String(git.head(dir, listOf("cat-file", "blob", oid), maxBytes.toLong()), Charsets.UTF_8)
        } catch (e: GitException) {
            throw RepoUnreadable("$path cannot be read: ${e.message}", e)
        }
    }
}
