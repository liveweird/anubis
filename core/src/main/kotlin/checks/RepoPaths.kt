package ch.nokillswit.anubis.checks

import ch.nokillswit.anubis.model.OwnFiles
import ch.nokillswit.anubis.model.RepoFile

/** A reference that counts: it [holds] (what it names is in the repo) or is broken; [file] is the file it names, if it names one. */
internal data class Resolution(val holds: Boolean, val file: RepoFile?)

/**
 * A file [path] after its symlinks: the [file] it ends at, or none; [refusal] says why a symlink is not followed (it leaves the
 * repo, or the chain is too long), and is null when there is simply no such file.
 */
internal data class Followed(val file: RepoFile?, val refusal: String? = null)

/**
 * The paths of a repo's tree and what a reference to them resolves to (DESIGN.md M2-6a). A reference counts only when it is
 * about the repo's own files (resolves, or names a file that is not there); anything else is [Resolution]`?` `null`: not ours.
 * A symlink ([links]: path to target as written) is a path that exists, and is followed, also where it is a directory on the way
 * (see [Symlinks]), to the real path; one that leaves the repo, or a chain of too many, cannot be judged. A path of more than
 * [MAX_SEGMENTS] segments is no reference.
 */
internal class RepoPaths(files: List<RepoFile>, private val links: Map<String, String> = emptyMap()) {
    private val byPath: Map<String, RepoFile> = files.associateBy { it.path }
    private val symlinks = Symlinks(links)

    /** Every directory that holds a file or a symlink, at any depth. */
    private val dirs: Set<String> = (byPath.keys + links.keys).flatMapTo(mutableSetOf()) { path ->
        val parts = path.split('/')
        (1 until parts.size).map { parts.take(it).joinToString("/") }
    }

    /** The file at [path] once its symlinks are followed (at most [MAX_HOPS] of them, none leaving the repo). */
    fun follow(path: String): Followed {
        val segments = segmentsOf(path)
        val real = if (segments.size > MAX_SEGMENTS) null else symlinks.resolve(segments, followLast = true)
        return Followed(real?.segments?.let { byPath[it.joinToString("/")] }, real?.refusal)
    }

    /** The file [target] names, resolved from the directory [docDir] (`""` is the root) the way a Markdown link is, symlinks followed. */
    fun followAt(docDir: String, target: String): Followed {
        val segments = normalize(docDir, target) ?: return Followed(null)
        return follow(segments.joinToString("/"))
    }

    /** The segments of [target] from [docDir] (`/x` from the root, `.` and empty ones dropped); null when `..` leaves the repo. */
    fun normalize(docDir: String, target: String): List<String>? {
        val parts = (if (target.startsWith("/")) emptyList() else segmentsOf(docDir)).toMutableList()
        for (segment in target.split('/')) {
            if (segment == "..") {
                if (parts.isEmpty()) return null
                parts.removeAt(parts.lastIndex)
            } else if (segment != "" && segment != ".") {
                parts += segment
            }
        }
        return parts
    }

    /**
     * A link's [path] (decoded, no fragment) from [docDir]: it holds when it names a file or a directory (or the root) of the
     * repo and is broken when it names none; one that leaves the repo is broken, one through somebody else's code, or through a
     * symlinked directory that cannot be followed, is not ours.
     */
    fun link(docDir: String, path: String): Resolution? {
        val segments = normalize(docDir, path)
        val real = segments?.takeIf { it.size <= MAX_SEGMENTS }?.let { symlinks.resolve(it, followLast = false).segments }
        return when {
            segments == null -> Resolution(false, null)
            real == null -> null
            real.isEmpty() || exists(real) -> Resolution(true, null)
            segments.any { it in OwnFiles.FOREIGN_DIRS } -> null
            else -> Resolution(false, null)
        }
    }

    /**
     * A span's [segments] (see [DocSpan]) in a doc of [docDir]: tried from the root when its first segment is a top-level entry,
     * and from the doc's directory when it is an entry there; neither is not ours. An unresolved one is broken only when it
     * [claimsFile] and does not go through somebody else's code.
     */
    fun span(docDir: String, segments: List<String>, claimsFile: Boolean): Resolution? {
        val real = rootings(docDir, segments) ?: return null
        return judge(segments, real, Markdown.ELISION in segments, claimsFile)
    }

    /**
     * The paths the span [segments] may mean in a doc of [docDir]: from the root when its first segment is a top-level entry, from
     * the doc's directory when it is an entry there, each with its symlinked directories followed (up to the first elision, which
     * stands for real ones). Null when it is not ours: neither rooting exists, or one cannot be followed.
     */
    fun rootings(docDir: String, segments: List<String>): List<List<String>>? {
        val dir = segmentsOf(docDir)
        val candidates = if (segments.size > MAX_SEGMENTS) emptyList() else listOfNotNull(
            segments.takeIf { exists(segments.take(1)) },
            (dir + segments).takeIf { dir.isNotEmpty() && exists(dir + segments.first()) },
        )
        val elided = Markdown.ELISION in segments
        val real = candidates.map { candidate ->
            val head = if (elided) candidate.takeWhile { it != Markdown.ELISION } else candidate
            symlinks.resolve(head, followLast = elided).segments?.let { it + candidate.drop(head.size) }
        }
        return if (candidates.isEmpty() || null in real) null else real.filterNotNull()
    }

    private fun judge(segments: List<String>, candidates: List<List<String>>, elided: Boolean, claimsFile: Boolean): Resolution? {
        val hit = candidates.firstOrNull { if (elided) matches(it) else exists(it) }
        return when {
            hit != null -> Resolution(true, follow(hit.joinToString("/")).file)
            !claimsFile || segments.any { it in OwnFiles.FOREIGN_DIRS } -> null
            else -> Resolution(false, null)
        }
    }

    private fun segmentsOf(dir: String) = dir.split('/').filter { it.isNotEmpty() }

    /** Whether a file, a symlink or a directory lies at [segments]. */
    fun exists(segments: List<String>): Boolean = segments.joinToString("/").let { it in byPath || it in links || it in dirs }

    /** Whether some file lies at, or under, [segments] (see [ElidedPath]). */
    private fun matches(segments: List<String>): Boolean {
        val pattern = ElidedPath(segments)
        val head = pattern.head
        return byPath.keys.any { path ->
            (path == head || path.startsWith("$head/")) && pattern.matches(path.split('/'))
        }
    }

    companion object {
        /** How many symlinks in a row are followed. */
        const val MAX_HOPS = 4

        /** The most segments a reference may have: a deeper path is no path of a repo (and costs time to look at). */
        const val MAX_SEGMENTS = 64
    }
}
