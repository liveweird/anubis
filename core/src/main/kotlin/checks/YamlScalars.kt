package ch.nokillswit.anubis.checks

/** The longest raw text of a quoted scalar that can decode to `<<` (two escapes of `\U0000003c` are twenty characters). */
private const val MERGE_ESCAPES = 20

/** What a quoted scalar that decodes to `<<` must hold: the character itself, or an escape of a code point (`\x3c`, `<`, `\U0000003c`). */
private val MERGE_PARTS = listOf("<", "\\x", "\\u", "\\U")

/** The scalars of a YAML text: the quoted ones, which may go on over lines, and the plain ones (see [YamlGuard]). */
internal class YamlScalars(private val state: YamlState) {
    private val text = state.text

    fun openQuote(p: Int): Int {
        state.mark(p)
        state.quote = text[p]
        state.quoteFrom = p + 1
        state.quoteLine = state.lineStart
        return p + 1
    }

    /** The rest of a quoted scalar from [from]: to its closing quote, or the end of the line (it goes on). */
    fun quoted(from: Int, end: Int): Int {
        var i = from
        while (i < end) {
            val c = text[i]
            when {
                c == '\\' && state.quote == '"' -> {
                    // A backslash at the end of the line escapes the break: the scalar is joined, and may read `<<` across lines.
                    if (i + 1 >= end) state.merge()
                    i += 2
                }
                c != state.quote -> i++
                state.quote == '\'' && i + 1 < end && text[i + 1] == '\'' -> i += 2
                else -> return closeQuote(i)
            }
        }
        return end
    }

    private fun closeQuote(at: Int): Int {
        val short = state.quoteLine == state.lineStart && at - state.quoteFrom <= MERGE_ESCAPES
        val raw = if (short) text.substring(state.quoteFrom, at) else ""
        if (MERGE_PARTS.any { it in raw }) state.merge()
        state.quote = YamlState.NONE
        state.afterNode = true
        return at + 1
    }

    /** A plain scalar starts at [p]. */
    fun scalar(p: Int): Int {
        state.mark(p)
        if (text.startsWith("<<", p)) state.merge()
        state.plain = true
        state.plainParent = state.levels.parentColumn
        return p
    }

    /** The rest of a plain scalar from [from]: to the `: ` or comment that ends it, or the end of the line (it may go on). */
    fun plainText(from: Int, end: Int): Int {
        var i = from
        while (i < end && !endsPlain(i, end)) i++
        if (i >= end) return end
        state.plain = false
        return when (text[i]) {
            ':' -> keyEnd(i)
            '#' -> end
            else -> i
        }
    }

    /** Whether the plain scalar ends at [i]: at a key's `:`, at a comment, or (in a flow) at a bracket or a comma. */
    private fun endsPlain(i: Int, end: Int): Boolean {
        val c = text[i]
        return (c == ':' && state.endsWord(c, i, end)) ||
            (c == '#' && state.isSeparated(i)) ||
            (state.levels.flow > 0 && isFlowIndicator(c))
    }

    /** The `:` at [i] ends a key. */
    private fun keyEnd(i: Int): Int {
        state.entries++
        state.afterNode = false
        state.pushKey()
        if (state.levels.flow == 0) state.nodeColumn = -1
        return i + 1
    }
}
