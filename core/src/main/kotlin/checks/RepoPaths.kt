package ch.nokillswit.anubis.checks

import ch.nokillswit.anubis.model.OwnFiles
import ch.nokillswit.anubis.model.RepoFile

/** A reference that counts: it [holds] (what it names is in the repo) or is broken; [file] is the file it names, if it names one. */
internal data class Resolution(val holds: Boolean, val file: RepoFile?)

/**
 * The paths of a repo's tree and what a reference to them resolves to (DESIGN.md M2-6a). A reference counts only when it is
 * about the repo's own files (resolves, or names a file that is not there); anything else is [Resolution]`?` `null`: not ours.
 */
internal class RepoPaths(files: List<RepoFile>) {
    private val byPath: Map<String, RepoFile> = files.associateBy { it.path }

    /** Every directory that holds a file, at any depth. */
    private val dirs: Set<String> = files.flatMapTo(mutableSetOf()) { file ->
        val parts = file.path.split('/')
        (1 until parts.size).map { parts.take(it).joinToString("/") }
    }

    fun file(path: String): RepoFile? = byPath[path]

    /** The file [target] names, resolved from the directory [docDir] (`""` is the root) the way a Markdown link is; null when none. */
    fun fileAt(docDir: String, target: String): RepoFile? = normalize(docDir, target)?.let { byPath[it.joinToString("/")] }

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
     * repo and is broken when it names none; one that leaves the repo is broken, one through somebody else's code is not ours.
     */
    fun link(docDir: String, path: String): Resolution? {
        val segments = normalize(docDir, path)
        return when {
            segments != null && (segments.isEmpty() || exists(segments)) -> Resolution(true, null)
            segments != null && segments.any { it in OwnFiles.FOREIGN_DIRS } -> null
            else -> Resolution(false, null)
        }
    }

    /**
     * A span's [segments] (see [DocSpan]) in a doc of [docDir]: tried from the root when its first segment is a top-level entry,
     * and from the doc's directory when it is an entry there; neither is not ours. An unresolved one is broken only when it
     * [claimsFile] and does not go through somebody else's code.
     */
    fun span(docDir: String, segments: List<String>, claimsFile: Boolean): Resolution? {
        val dir = segmentsOf(docDir)
        val candidates = listOfNotNull(
            segments.takeIf { exists(segments.take(1)) },
            (dir + segments).takeIf { dir.isNotEmpty() && exists(dir + segments.first()) },
        )
        if (candidates.isEmpty()) return null
        val elided = Markdown.ELISION in segments
        val hit = candidates.firstOrNull { if (elided) matches(it) else exists(it) }
        return when {
            hit != null -> Resolution(true, byPath[hit.joinToString("/")])
            !claimsFile || segments.any { it in OwnFiles.FOREIGN_DIRS } -> null
            else -> Resolution(false, null)
        }
    }

    private fun segmentsOf(dir: String) = dir.split('/').filter { it.isNotEmpty() }

    private fun exists(segments: List<String>): Boolean = segments.joinToString("/").let { it in byPath || it in dirs }

    /** Whether some file lies at, or under, [segments]: an elision stands for zero or more directories. */
    private fun matches(segments: List<String>): Boolean {
        val pattern = segments.joinToString("") { if (it == Markdown.ELISION) "(?:[^/]+/)*" else Regex.escape(it) + "/" }.trimEnd('/')
        val regex = Regex("$pattern(?:/.*)?")
        return byPath.keys.any { regex.matches(it) }
    }
}
