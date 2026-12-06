package ch.nokillswit.anubis.workspace

import ch.nokillswit.anubis.model.Limits
import ch.nokillswit.anubis.model.RepoFile
import ch.nokillswit.anubis.model.RepoTree
import ch.nokillswit.anubis.model.RepoUnreadable
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import kotlin.io.path.invariantSeparatorsPathString

/** Directories that are never the repo's own source: VCS data, dependencies and build output. */
private val PRUNED_DIRS = setOf(".git", "node_modules", "build", ".gradle")

/**
 * A plain directory as a tree (no `.git`: the fixtures, a bare checkout). Walked once at construction: symlinks are not
 * followed and are no files of the tree, [PRUNED_DIRS] are skipped. A directory that cannot be listed is [RepoUnreadable].
 */
class DirectoryTree(private val root: Path, limits: Limits = Limits()) : RepoTree {
    override val commit: String? = null
    override val files: List<RepoFile> = walk(root, limits)
    private val known: Set<String> = files.map { it.path }.toSet()

    override fun head(path: String, maxBytes: Int): String? {
        if (path !in known) return null
        return try {
            String(Files.newInputStream(root.resolve(path)).use { it.readNBytes(maxBytes) }, Charsets.UTF_8)
        } catch (e: IOException) {
            throw RepoUnreadable("$path cannot be read: ${e.message}", e)
        }
    }
}

private fun walk(root: Path, limits: Limits): List<RepoFile> {
    if (!Files.isDirectory(root)) throw RepoUnreadable("$root is not a directory")
    val found = mutableListOf<RepoFile>()
    val visitor = object : SimpleFileVisitor<Path>() {
        override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult =
            if (dir != root && dir.fileName.toString() in PRUNED_DIRS) FileVisitResult.SKIP_SUBTREE else FileVisitResult.CONTINUE

        override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
            if (attrs.isRegularFile) {
                found += RepoFile(root.relativize(file).invariantSeparatorsPathString, attrs.size())
                if (found.size > limits.maxFiles) throw RepoUnreadable("$root has more than ${limits.maxFiles} files")
            }
            return FileVisitResult.CONTINUE
        }
    }
    try {
        Files.walkFileTree(root, visitor)
    } catch (e: IOException) {
        throw RepoUnreadable("$root cannot be listed: ${e.message}", e)
    }
    return found.sortedBy { it.path }
}
