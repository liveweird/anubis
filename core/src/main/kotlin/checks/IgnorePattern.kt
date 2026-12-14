package ch.nokillswit.anubis.checks

/**
 * One `.gitignore` pattern, the subset of git's syntax that Anubis understands (DESIGN.md M2-6d, rules R3 and R4), asked only
 * about directories. A body outside the subset is [of] `null`, "not understood": the caller takes the strict side. Matching is
 * iterative and linear in the pattern times the path: a glob by two pointers and one backtrack point, the segments by a row of
 * reachable positions per pattern segment, no recursion.
 */
internal class IgnorePattern private constructor(private val anchored: Boolean, private val segments: List<String>) {
    /** Whether the directory [relative] (its segments below the `.gitignore`'s own directory, at least one) is matched. */
    fun matches(relative: List<String>): Boolean {
        if (!anchored) return glob(segments.single(), relative.last())
        var reachable = BooleanArray(relative.size + 1).also { it[0] = true }
        for ((index, segment) in segments.withIndex()) {
            reachable = if (segment == DOUBLE_STAR) stars(reachable, index == segments.lastIndex) else step(reachable, segment, relative)
        }
        return reachable[relative.size]
    }

    /** The positions reachable after a `**`: any later position, or, as the last segment, one strictly later (one directory or more). */
    private fun stars(from: BooleanArray, last: Boolean): BooleanArray {
        val to = BooleanArray(from.size)
        var seen = false
        for (at in from.indices) {
            to[at] = if (last) seen else seen || from[at]
            seen = seen || from[at]
        }
        return to
    }

    /** The positions reachable after one directory whose name matches the glob [segment]. */
    private fun step(from: BooleanArray, segment: String, relative: List<String>): BooleanArray {
        val to = BooleanArray(from.size)
        for (at in relative.indices) to[at + 1] = from[at] && glob(segment, relative[at])
        return to
    }

    companion object {
        /** The longest body read: a longer one is not understood. */
        const val MAX_CHARS = 256
        private const val DOUBLE_STAR = "**"
        private const val SPECIAL = "\\[\u007f"

        /** The pattern of [body] (without a leading `!`), or `null` when it is outside the subset. */
        fun of(body: String): IgnorePattern? {
            val kept = body.removeSuffix("/")
            val parts = kept.removePrefix("/").split('/')
            val plain = body.length in 1..MAX_CHARS && body.none { it in SPECIAL || it < ' ' } && kept != DOUBLE_STAR
            val shaped = parts.none { it.isEmpty() || (DOUBLE_STAR in it && it != DOUBLE_STAR) }
            return if (plain && shaped) IgnorePattern(anchored = '/' in kept, parts) else null
        }

        /** Whether [text] matches the glob [pattern]: `*` any run of characters (none too), `?` exactly one, the rest itself. */
        fun glob(pattern: String, text: String): Boolean {
            var p = 0
            var t = 0
            var star = -1
            var mark = 0
            while (t < text.length) {
                if (p < pattern.length && pattern[p] == '*') {
                    star = p++
                    mark = t
                } else if (p < pattern.length && (pattern[p] == '?' || pattern[p] == text[t])) {
                    p++
                    t++
                } else if (star >= 0) {
                    p = star + 1
                    t = ++mark
                } else {
                    return false
                }
            }
            while (p < pattern.length && pattern[p] == '*') p++
            return p == pattern.length
        }
    }
}

/** A line of a `.gitignore`: [number] counts from 1, [pattern] is `null` when its body is not understood. */
internal class IgnoreLine(val number: Int, val negated: Boolean, private val pattern: IgnorePattern?) {
    /**
     * Whether this line decides the directory [relative] (rule R5): a pattern that matches it does; a line that is not
     * understood decides only when it is negated (the strict side: it takes everything back).
     */
    fun decides(relative: List<String>): Boolean = pattern?.matches(relative) ?: negated

    companion object {
        private const val BOM = '﻿'

        /** The lines of the text [text] of a `.gitignore` that say something (rule R2), in order. */
        fun of(text: String): List<IgnoreLine> = text.removePrefix(BOM.toString()).split('\n').mapIndexedNotNull { index, raw ->
            val line = raw.removeSuffix("\r").trimEnd(' ')
            if (line.isEmpty() || line.startsWith('#')) {
                null
            } else {
                val negated = line.startsWith('!')
                IgnoreLine(index + 1, negated, IgnorePattern.of(if (negated) line.substring(1) else line))
            }
        }
    }
}
