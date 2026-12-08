package ch.nokillswit.anubis.checks

/**
 * Where the type arguments `<…>` that a scanner skips end (DESIGN.md M2-6b). The scanners read no types, but a `,` or an `=>` inside
 * `mapOf<String, Int>(` or `Record<string, (x: number) => void>` would end or begin a function, so a `<` that follows a word at once
 * and has a matching `>` is read as one token, without looking inside.
 *
 * A bounded look-ahead, so the scan stays linear: at most [WINDOW] characters from the `<`, in which only what a type argument can
 * hold is allowed (no `+ - / % ! ~ ^ @ # \`, no `&&` or `||`; `=>` and `->` are arrows) and every bracket must be balanced. The
 * closing `>` must be followed by a `(` (a generic call, `foo<A, B>(…)`), unless the caller knows it is inside a type
 * (`anywhere`). Known errors: type arguments longer than [WINDOW] characters are not skipped; a comparison with no operator in it
 * and a `(` after (`a<b>(c)`) is read as type arguments.
 */
internal object TypeArguments {
    const val WINDOW = 256
    private const val NOT_IN_TYPES = "+-/%!~^@#\\"
    private const val OPENERS = "([{"
    private const val CLOSERS = ")]}"

    /** The offset just past the `>` that closes the `<` at [at], or -1 when it is not type arguments. */
    fun end(code: String, at: Int, anywhere: Boolean): Int {
        val closing = Reader(code).closing(at)
        return if (closing >= 0 && (anywhere || followedByParenthesis(code, closing + 1))) closing + 1 else -1
    }

    private fun followedByParenthesis(code: String, from: Int): Boolean {
        var i = from
        while (i < code.length && code[i].isWhitespace()) i++
        return i < code.length && code[i] == '('
    }

    /** One look-ahead: the angle brackets and the other brackets that are open so far. */
    private class Reader(private val code: String) {
        private var angles = 0
        private var brackets = 0
        private var closeAt = -1

        /** The offset of the `>` that closes the `<` at [at] with every bracket balanced, or -1. */
        fun closing(at: Int): Int {
            val limit = minOf(code.length, at + WINDOW)
            var i = at
            while (i in 0 until limit) i = step(i)
            return if (i == CLOSED) closeAt else -1
        }

        /** The offset to read next, [CLOSED] at the matching `>` or [FAILED] at what no type argument holds. */
        private fun step(i: Int): Int {
            val c = code[i]
            return when {
                isArrow(i) -> i + 2
                c == '<' -> {
                    angles++
                    i + 1
                }
                c == '>' -> close(i)
                c in OPENERS -> {
                    brackets++
                    i + 1
                }
                c in CLOSERS -> if (--brackets < 0) FAILED else i + 1
                c in NOT_IN_TYPES || isLogical(i) -> FAILED
                else -> i + 1
            }
        }

        private fun isArrow(i: Int) = code.startsWith("=>", i) || code.startsWith("->", i)

        private fun isLogical(i: Int) = code.startsWith("&&", i) || code.startsWith("||", i)

        private fun close(i: Int): Int {
            angles--
            closeAt = i
            return when {
                angles > 0 -> i + 1
                brackets == 0 -> CLOSED
                else -> FAILED
            }
        }
    }

    private const val CLOSED = -2
    private const val FAILED = -1
}
