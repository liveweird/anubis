package ch.nokillswit.anubis.checks

import ch.nokillswit.anubis.model.RepoFile
import ch.nokillswit.anubis.model.RepoTree

/** The bounds on the `.gitignore` files read: one file, and all of them. */
data class IgnoreBounds(val maxBytes: Int = IgnoreRules.MAX_BYTES, val maxTotalBytes: Long = IgnoreRules.MAX_TOTAL_BYTES)

/** The directory [dir] that line [line] of the committed [file] ignores. */
internal data class IgnoredDir(val dir: String, val file: String, val line: Int)

/** The line that decided a directory: line [line] of [file], which is not ignored when the line is negated. */
private class Ruling(val file: String, val line: IgnoreLine)

/**
 * What the `.gitignore` files of a commit say about a directory (DESIGN.md M2-6d, rules R1 to R7), read from the tree alone:
 * `.git/info/exclude`, a global ignore file and `core.ignorecase` are not in a commit, so they are not read. A regular file named
 * `.gitignore` is read when a decision first needs it (a symlink is not, as git does not follow it), each once, within [bounds]:
 * a file over its bound, or all of them over theirs, is [UnreadableManifest], never a partial answer. Each file is parsed once
 * and each directory decided once.
 *
 * The claim: whenever [firstIgnored] answers a directory, `git check-ignore` says that directory is ignored. The converse is not
 * claimed: a pattern for single files, and a line outside the subset ([IgnorePattern]), leave this stricter than git.
 */
internal class IgnoreRules(private val tree: RepoTree, private val bounds: IgnoreBounds = IgnoreBounds()) {
    private val files: Map<String, RepoFile> = tree.files.filter { it.path.substringAfterLast('/') == FILE }.associateBy { it.path }
    private val parsed = HashMap<String, List<IgnoreLine>>()
    private val rulings = HashMap<String, Ruling?>()
    private var total = 0L

    /**
     * The first of the prefixes of [dirs], from the shortest, that a line ignores: nothing below an ignored directory is taken
     * back, which is why the walk stops there. `null` when none is, when [dirs] is empty, when a segment is `.` or `..`, or when
     * one holds a character outside U+0021..U+007E (git compares bytes: a name Anubis cannot compare the same way is never excused).
     */
    fun firstIgnored(dirs: List<String>): IgnoredDir? {
        if (dirs.isEmpty() || dirs.any { it in DOTS || it.any { c -> c !in PRINTABLE } }) return null
        return (1..dirs.size).firstNotNullOfOrNull { size ->
            val ruling = ruling(dirs.subList(0, size))
            ruling?.takeIf { !it.line.negated }?.let { IgnoredDir(dirs.subList(0, size).joinToString("/"), it.file, it.line.number) }
        }
    }

    /** The line that decides the directory [dir]: the deepest `.gitignore` on its way with a matching line, the last line winning. */
    private fun ruling(dir: List<String>): Ruling? {
        val key = dir.joinToString("/")
        if (key in rulings) return rulings[key]
        val ruling = (dir.size - 1 downTo 0).firstNotNullOfOrNull { depth ->
            val relative = dir.subList(depth, dir.size)
            val file = (dir.subList(0, depth) + FILE).joinToString("/")
            lines(file).lastOrNull { it.decides(relative) }?.let { Ruling(file, it) }
        }
        rulings[key] = ruling
        return ruling
    }

    /** The lines of the `.gitignore` at [path]: none when the tree has no such file; read and parsed once. */
    private fun lines(path: String): List<IgnoreLine> {
        val file = files[path] ?: return emptyList()
        return parsed.getOrPut(path) {
            total += file.size
            if (total > bounds.maxTotalBytes) throw UnreadableManifest("the $FILE files read are over ${bounds.maxTotalBytes} bytes in all")
            IgnoreLine.of(ManifestFiles.read(tree, file, bounds.maxBytes))
        }
    }

    companion object {
        /** The largest `.gitignore` read: the family's are under 1.5 KB. */
        const val MAX_BYTES = 64 * 1024

        /** The most bytes of `.gitignore` files read in all: 4 MiB. */
        const val MAX_TOTAL_BYTES = 4L * 1024 * 1024
        private const val FILE = ".gitignore"
        private val DOTS = setOf(".", "..")
        private val PRINTABLE = '!'..'~'
    }
}
