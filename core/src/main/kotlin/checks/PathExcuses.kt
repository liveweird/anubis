package ch.nokillswit.anubis.checks

import ch.nokillswit.anubis.model.RepoTree

/**
 * Why a span that names nothing in the tree is not counted as broken (DESIGN.md M2-6d): git ignores a directory on its way and
 * the commit holds nothing of it ([ignored], rules I and D), or the name is a number pattern that a file beside it fits
 * ([fitsPattern], rule P). Both look at every rooting of the span ([RepoPaths.rootings]) and answer no for a span with an
 * elision. A link is never asked about: it is dead on GitHub whatever git ignores.
 */
internal class PathExcuses(private val tree: RepoTree, private val paths: RepoPaths, bounds: IgnoreBounds) {
    private val rules = IgnoreRules(tree, bounds)

    /** The names of the files and symlinks directly in each directory, built on the first pattern asked. */
    private val beside: Map<String, Set<String>> by lazy {
        (tree.files.map { it.path } + tree.links.keys).groupBy({ it.substringBeforeLast('/', "") }, { it.substringAfterLast('/') })
            .mapValues { it.value.toSet() }
    }

    /**
     * The directory git ignores that excuses the unresolved span: the first ignored directory on the way of a rooting that holds
     * nothing in the tree, under a directory the tree has. [namesFile] says whether the span's last segment is a file (it is never
     * asked about, only its directories are).
     */
    fun ignored(docDir: String, segments: List<String>, namesFile: Boolean): IgnoredDir? {
        if (Markdown.ELISION in segments) return null
        return paths.rootings(docDir, segments).orEmpty().firstNotNullOfOrNull { rooting ->
            rules.firstIgnored(if (namesFile) rooting.dropLast(1) else rooting)?.takeIf { holdsNothingUnder(it.dir.split('/')) }
        }
    }

    /**
     * Whether the ignored directory [dir] is a place a build could have made: it holds nothing in the tree, and the directory
     * above it is there. A path through a directory the commit lacks (an old module's) is broken, not ignored. A top-level
     * directory of a span that is ours exists, so none is ever excused here.
     */
    private fun holdsNothingUnder(dir: List<String>): Boolean = !paths.exists(dir) && paths.exists(dir.dropLast(1))

    /** Whether the unresolved file span is a number pattern that a file or symlink directly in its directory fits. */
    fun fitsPattern(docDir: String, segments: List<String>): Boolean {
        val pattern = segments.lastOrNull()?.takeIf { Markdown.ELISION !in segments }?.let { NumberPattern.of(it) } ?: return false
        return paths.rootings(docDir, segments).orEmpty().any { rooting ->
            beside[rooting.dropLast(1).joinToString("/")].orEmpty().any(pattern::matches)
        }
    }
}
