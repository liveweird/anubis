package ch.nokillswit.anubis.checks

/**
 * A file name with the number placeholder `N` (DESIGN.md M2-6d, rule P): `format-N.json` stands for `format-1.json`. A name's
 * tokens are the maximal runs of ASCII letters and digits; every other character (`-`, `_`, `.`) stands for itself and ends a
 * token. A name is a pattern when one of its tokens is exactly `N` (not `n`, `NN`, `fooN`). A candidate fits when it is the name
 * with each such token replaced by one or more ASCII digits (the longest run there), everything else equal, case-sensitive. One
 * pass, no regular expression: a digit run is followed by a character that is no digit, so taking the longest is never wrong.
 */
internal class NumberPattern private constructor(private val parts: List<String?>) {
    /** Whether [candidate] is the name with a number in place of each `N`. */
    fun matches(candidate: String): Boolean {
        var at = 0
        for (part in parts) {
            at = if (part == null) endOfDigits(candidate, at) else if (candidate.startsWith(part, at)) at + part.length else -1
            if (at < 0) return false
        }
        return at == candidate.length
    }

    /** The index after the run of digits at [from], or -1 when there is no digit there. */
    private fun endOfDigits(text: String, from: Int): Int {
        var end = from
        while (end < text.length && text[end] in '0'..'9') end++
        return if (end == from) -1 else end
    }

    companion object {
        private const val PLACEHOLDER = "N"

        /** The pattern [name] is, or `null` when none of its tokens is `N`. */
        fun of(name: String): NumberPattern? {
            val tokens = mutableListOf<String>()
            for (c in name) {
                val last = tokens.lastOrNull()
                if (last != null && isToken(last[0]) == isToken(c)) tokens[tokens.lastIndex] = last + c else tokens += c.toString()
            }
            return if (PLACEHOLDER in tokens) NumberPattern(tokens.map { if (it == PLACEHOLDER) null else it }) else null
        }

        private fun isToken(c: Char): Boolean = c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9'
    }
}
