package ch.nokillswit.anubis.checks

/** The real path a path leads to once its symlinks are followed: its [segments], or, when there are none, why not ([refusal]). */
internal class Canonical(val segments: List<String>?, val refusal: String?)

/**
 * The symlinks of a repo ([links]: path to target as written, relative to the link's directory) and where a path leads through
 * them (DESIGN.md M2-6a). A symlink to a directory is followed wherever it is on a path, a symlink to a file at the end of one
 * when asked; at most [RepoPaths.MAX_HOPS] symlinks in all, none that leaves the repo. A repo without symlinks costs nothing.
 */
internal class Symlinks(private val links: Map<String, String>) {
    /** The last segments of the symlinks: only a segment that is one of them can be a symlink, so only that one is looked up. */
    private val names: Set<String> = links.keys.mapTo(HashSet()) { it.substringAfterLast('/') }

    /** The real path of [segments] (no `.` or `..` in them) with every symlink on the way followed, the last one when [followLast]. */
    fun resolve(segments: List<String>, followLast: Boolean): Canonical =
        if (links.isEmpty()) Canonical(segments, null) else Walk(segments, followLast).run()

    /** One walk along a path: what is left to read, what has been read (real), the hops taken and why it stopped. */
    private inner class Walk(segments: List<String>, private val followLast: Boolean) {
        private val pending = ArrayDeque(segments)
        private val done = ArrayList<String>()
        private var hops = 0
        private var refusal: String? = null

        fun run(): Canonical {
            while (refusal == null && pending.isNotEmpty()) step(pending.removeFirst())
            return Canonical(if (refusal == null) done else null, refusal)
        }

        private fun step(segment: String) {
            when (segment) {
                "", "." -> Unit
                ".." -> if (done.isEmpty()) refusal = LEAVES else done.removeAt(done.lastIndex)
                else -> {
                    done += segment
                    if (segment in names && (followLast || pending.isNotEmpty())) enter()
                }
            }
        }

        /** The segment just read is followed when it is a symlink: its target is read next, from the directory it was in. */
        private fun enter() {
            val target = links[done.joinToString("/")] ?: return
            when {
                target.startsWith("/") -> refusal = LEAVES
                hops == RepoPaths.MAX_HOPS -> refusal = "a chain of more than ${RepoPaths.MAX_HOPS} symlinks"
                else -> {
                    hops++
                    done.removeAt(done.lastIndex)
                    pending.addAll(0, target.split('/'))
                }
            }
        }
    }

    private companion object {
        const val LEAVES = "a symlink that leaves the repo"
    }
}
