package ch.nokillswit.anubis.workspace

import ch.nokillswit.anubis.git.Git
import ch.nokillswit.anubis.git.GitException
import ch.nokillswit.anubis.model.Limits
import ch.nokillswit.anubis.model.OwnFiles
import ch.nokillswit.anubis.model.RepoFile
import ch.nokillswit.anubis.model.RepoTree
import ch.nokillswit.anubis.model.RepoUnreadable
import ch.nokillswit.anubis.model.notAFile
import java.nio.file.Path
import java.util.Arrays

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
    val isLink get() = type == "blob" && mode == SYMLINK_MODE
}

private fun parse(entry: String): Entry {
    val match = LS_TREE_ENTRY.matchEntire(entry) ?: throw RepoUnreadable("git ls-tree printed an entry that is not understood")
    val groups = match.groupValues
    return Entry(groups[MODE_GROUP], groups[TYPE_GROUP], groups[OID_GROUP], groups[SIZE_GROUP], groups[PATH_GROUP])
}

/** What a listing may take per file at most; a longer one is not a repo Anubis reads. */
private const val LISTING_BYTES_PER_FILE = 1024L

/** The most symlinks whose targets are read (one git command each), and the most bytes of a target (a path is shorter). */
private const val MAX_LINKS = 1000
private const val MAX_TARGET_BYTES = 4096L

/** The most bytes one [GitTree.read] may take from git (the answer is held in memory); a bigger request is refused up front. */
private const val MAX_BATCH_BYTES = 64L * 1024 * 1024

/** What `git cat-file --batch` prints for a blob of [size] bytes: the header line, the content and a newline. */
private fun answerBytes(oid: String, size: Long): Long = header(oid, size).length + size + 1

private fun header(oid: String, size: Long) = "$oid blob $size\n"

/** "1 file", "2 files". */
private fun filesOf(count: Int) = if (count == 1) "1 file" else "$count files"

/**
 * The answer of `git cat-file --batch`, taken one blob at a time in the order they were asked for. It is never longer than the
 * bytes the blobs add up to (the command is stopped there), so once every blob has been taken nothing is left over.
 */
private class BatchAnswer(private val bytes: ByteArray) {
    private var at = 0

    /** The text of the blob [oid] of [file]'s listed size, or [RepoUnreadable] when the answer is anything but that. */
    fun take(oid: String, file: RepoFile): String {
        val header = header(oid, file.size).toByteArray(Charsets.UTF_8)
        val size = file.size.toInt()
        val end = at + header.size + size + 1
        val asListed = end <= bytes.size &&
            Arrays.equals(bytes, at, at + header.size, header, 0, header.size) &&
            bytes[end - 1] == NEWLINE
        if (!asListed) throw RepoUnreadable("git cat-file --batch did not print ${file.path} as listed")
        val text = String(bytes, at + header.size, size, Charsets.UTF_8)
        at = end
        return text
    }

    private companion object {
        const val NEWLINE = '\n'.code.toByte()
    }
}

/**
 * The tree of [commit] in the git repository at [dir] (a bare snapshot or a work tree), read from the object store: nothing is
 * checked out. Symlinks and submodules are no files of the tree; the target of each symlink that is the repo's own
 * ([OwnFiles.isOwn]: none in `node_modules`, `build`, fixtures and the like) is in [links], read from its blob when first asked
 * for, and more than [MAX_LINKS] of them is [RepoUnreadable]. Any git failure is [RepoUnreadable].
 */
class GitTree(private val git: Git, private val dir: Path, override val commit: String, limits: Limits = Limits()) : RepoTree {
    private val objects: Map<String, String>
    private val linkObjects: Map<String, String>
    override val files: List<RepoFile>
    override val links: Map<String, String> by lazy { readLinks() }

    init {
        val listing = try {
            git.bytes(dir, listOf("ls-tree", "-r", "-l", "-z", commit), limits.maxFiles * LISTING_BYTES_PER_FILE)
        } catch (e: GitException) {
            throw RepoUnreadable("the tree of $commit cannot be listed: ${e.message}", e)
        }
        val all = String(listing, Charsets.UTF_8).split('\u0000').filter { it.isNotEmpty() }.map(::parse)
        val entries = all.filter { it.isFile }
        linkObjects = all.filter { it.isLink && OwnFiles.isOwn(it.path) }.associate { it.path to it.oid }.toSortedMap()
        if (entries.size > limits.maxFiles) throw RepoUnreadable("the tree of $commit has more than ${limits.maxFiles} files")
        files = entries.map { RepoFile(it.path, it.size.toLong()) }.sortedBy { it.path }
        objects = entries.associate { it.path to it.oid }
    }

    private fun readLinks(): Map<String, String> {
        if (linkObjects.size > MAX_LINKS) throw RepoUnreadable("the tree of $commit has more than $MAX_LINKS symlinks")
        return linkObjects.mapValues { (path, oid) ->
            try {
                String(git.head(dir, listOf("cat-file", "blob", oid), MAX_TARGET_BYTES), Charsets.UTF_8)
            } catch (e: GitException) {
                throw RepoUnreadable("the symlink $path cannot be read: ${e.message}", e)
            }
        }
    }

    /** All of [files] with one `git cat-file --batch`; a request of more than [MAX_BATCH_BYTES] is refused before git starts. */
    override fun read(files: List<RepoFile>): Map<String, String> {
        if (files.isEmpty()) return emptyMap()
        val oids = files.map { objects[it.path] ?: throw notAFile(it.path) }
        val expected = files.indices.sumOf { answerBytes(oids[it], files[it].size) }
        if (expected > MAX_BATCH_BYTES) {
            throw RepoUnreadable("${filesOf(files.size)} cannot be read at once: they are $expected bytes, over the $MAX_BATCH_BYTES read")
        }
        val answer = BatchAnswer(batch(files.size, oids, expected))
        return files.indices.associate { files[it].path to answer.take(oids[it], files[it]) }
    }

    private fun batch(count: Int, oids: List<String>, expected: Long): ByteArray = try {
        val input = oids.joinToString("") { "$it\n" }.toByteArray(Charsets.UTF_8)
        git.bytes(dir, listOf("cat-file", "--batch"), expected, input)
    } catch (e: GitException) {
        throw RepoUnreadable("${filesOf(count)} cannot be read: ${e.message}", e)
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
