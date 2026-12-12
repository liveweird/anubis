package ch.nokillswit.anubis.checks

/** The tags a compose file may use (its merge tags). */
private val ALLOWED_TAGS = setOf("!reset", "!override")

/** The longest of [ALLOWED_TAGS]: a longer one is refused before it is cut out of the text. */
private const val ALLOWED_TAG_LENGTH = 9

private fun isQuote(c: Char) = c == '\'' || c == '"'

private fun isAnchor(c: Char) = c == '&' || c == '*'

private fun isBlockScalar(c: Char) = c == '|' || c == '>'

private fun isFlowOpen(c: Char) = c == '[' || c == '{'

private fun isFlowClose(c: Char) = c == ']' || c == '}'

/** The tokens of a YAML text outside its scalars: properties, flow brackets, separators and indicators (see [YamlGuard]). */
internal class YamlNodes(private val state: YamlState, private val scalars: YamlScalars) {
    private val text = state.text

    /** The scan of the next token at [p], which is not in a scalar; where the next one is looked for. */
    fun token(p: Int, end: Int): Int {
        val c = text[p]
        return when {
            isBlank(c) -> p + 1
            c == '#' && state.isSeparated(p) -> end
            isAnchor(c) -> anchored(p, end)
            c == '!' -> tagged(p, end)
            isQuote(c) -> scalars.openQuote(p)
            isBlockScalar(c) && state.levels.flow == 0 -> blockScalar(end)
            isFlowOpen(c) -> flowOpen(p)
            isFlowClose(c) -> flowClose(p)
            c == ',' -> separator(p)
            state.isIndicator(p, end) -> indicator(p)
            else -> scalars.scalar(p)
        }
    }

    /** `&name` or `*name`. */
    private fun anchored(p: Int, end: Int): Int {
        if (++state.anchors > state.limits.anchorsAndAliases) throw Refused(state.limits.anchorsReason)
        state.mark(p)
        state.afterNode = text[p] == '*'
        return nameEnd(p + 1, end)
    }

    private fun nameEnd(from: Int, end: Int): Int {
        var i = from
        while (i < end && !isBlank(text[i]) && !isFlowIndicator(text[i])) i++
        return i
    }

    /** A tag: refused, but for compose's merge tags. */
    private fun tagged(p: Int, end: Int): Int {
        val stop = nameEnd(p + 1, end)
        if (stop - p > ALLOWED_TAG_LENGTH || text.substring(p, stop) !in ALLOWED_TAGS) throw Refused(YamlGuard.TAG)
        state.mark(p)
        state.afterNode = false
        return stop
    }

    /** `|` or `>`: the rest of the line is the header, and the lines that follow are text until one is not indented past the key. */
    private fun blockScalar(end: Int): Int {
        state.blockParent = maxOf(state.levels.parentColumn, 0)
        return end
    }

    private fun flowOpen(p: Int): Int {
        state.mark(p)
        state.levels.open()
        state.afterNode = false
        return p + 1
    }

    private fun flowClose(p: Int): Int {
        state.levels.close()
        state.afterNode = true
        return p + 1
    }

    private fun separator(p: Int): Int {
        state.entries++
        state.afterNode = false
        if (state.levels.flow == 0) state.nodeColumn = -1
        return p + 1
    }

    /** A `- `, `? ` or `: `. */
    private fun indicator(p: Int): Int {
        state.entries++
        if (text[p] == ':' && state.afterNode) {
            state.pushKey()
        } else if (state.levels.flow == 0) {
            state.levels.push(2 * (p - state.lineStart) + 1)
        }
        state.afterNode = false
        if (state.levels.flow == 0) state.nodeColumn = -1
        return p + 1
    }
}
