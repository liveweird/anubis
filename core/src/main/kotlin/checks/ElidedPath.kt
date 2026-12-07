package ch.nokillswit.anubis.checks

/**
 * A path pattern of a code span in which `…` stands for zero or more directories (`core/…/Foo.kt`): whether the path of a file
 * lies at, or under, what the pattern names. Matched segment by segment, never by a backtracking regex: the first run of
 * literal segments is anchored at the start, each later one is found at its earliest place (the rest is free, so the earliest is
 * as good as any), so the time is the pattern's length times the path's. Consecutive elisions are one. A pattern that ends in
 * an elision names no file.
 */
internal class ElidedPath(segments: List<String>) {
    private val endsInElision = segments.last() == Markdown.ELISION

    /** The runs of literal segments between the elisions; the first is anchored (empty when the pattern starts with one). */
    private val runs: List<List<String>> = segments.fold(mutableListOf(mutableListOf<String>())) { runs, segment ->
        if (segment == Markdown.ELISION) runs.add(mutableListOf()) else runs.last().add(segment)
        runs
    }.filterIndexed { index, run -> index == 0 || run.isNotEmpty() }

    /** The first segment of the pattern, a literal (a span never starts with an elision): a path not starting with it matches nothing. */
    val head: String = segments.first()

    fun matches(parts: List<String>): Boolean {
        var at = 0
        var matched = !endsInElision
        for ((index, run) in runs.withIndex()) {
            if (!matched) break
            val found = if (index == 0) (if (hasAt(parts, run, 0)) 0 else NONE) else firstAt(parts, run, at)
            matched = found != NONE
            at = found + run.size
        }
        return matched
    }

    private fun hasAt(parts: List<String>, run: List<String>, at: Int): Boolean =
        at + run.size <= parts.size && run.indices.all { parts[at + it] == run[it] }

    private fun firstAt(parts: List<String>, run: List<String>, from: Int): Int =
        (from..parts.size - run.size).firstOrNull { hasAt(parts, run, it) } ?: NONE

    private companion object {
        const val NONE = -1
    }
}
