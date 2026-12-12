package ch.nokillswit.anubis.checks

/** The scan's refusal: no stack trace, since it is the control flow of a file that is over a limit. */
internal class Refused(val reason: String) : RuntimeException(reason, null, false, false)

private const val FLOW_INDICATORS = ",[]{}"
private const val BLOCK_INDICATORS = "-?:"
private const val MARKER_LENGTH = 3
private const val BOM = '\uFEFF'

internal fun isBlank(c: Char) = c == ' ' || c == '\t'

/** A line ends at a line feed or a carriage return (YAML 1.2). */
private fun isBreak(c: Char) = c == '\n' || c == '\r'

/** The line breaks of older YAML versions: whether the parser takes them for breaks depends on where they stand, so they are refused. */
private fun isOldBreak(c: Char) = c == '\u0085' || c == '\u2028' || c == '\u2029'

internal fun isFlowIndicator(c: Char) = c in FLOW_INDICATORS

/**
 * The levels of block nesting of one document, as the parser's indentation stack: one entry per key or `- ` (a key at a column is
 * `2 * column`, an entry marker `2 * column + 1`, so a sequence at the key's own column still counts as a level), and the flow
 * depth on top of it.
 */
internal class Levels(private val limits: YamlLimits) {
    private val stack = IntArray(limits.depth)
    private var size = 0

    var flow = 0
        private set

    /** The column of the innermost block collection, or -1 when there is none (the parser's own indent). */
    val parentColumn: Int get() = if (size == 0) -1 else stack[size - 1] shr 1

    fun clear() {
        size = 0
        flow = 0
    }

    /** Leaves every level at a column past [code]. */
    fun unwind(code: Int) {
        while (size > 0 && stack[size - 1] > code) size--
    }

    fun push(code: Int) {
        if (size > 0 && stack[size - 1] >= code) return
        if (size + flow >= limits.depth) throw Refused(limits.depthReason)
        stack[size++] = code
    }

    /** A flow collection is two levels: `[a: b]` is a sequence of a one-pair mapping, one the text does not open with a bracket. */
    fun open() {
        if (size + flow + 2 > limits.depth) throw Refused(limits.depthReason)
        flow += 2
    }

    fun close() {
        if (flow > 0) flow -= 2
    }
}

/** What a scan knows of the text so far: where it is, what is open, and what it has counted. */
internal class YamlState(val text: String, val limits: YamlLimits) {
    val levels = Levels(limits)
    var anchors = 0
    var merges = 0
    var entries = 0L
    var lineStart = 0

    /** The quote of a quoted scalar open at the end of the line, and where its text starts, on which line (for `<<`). */
    var quote = NONE
    var quoteFrom = 0
    var quoteLine = 0

    /** The indentation a block scalar's text must exceed; [NO_BLOCK] when none is open. */
    var blockParent = NO_BLOCK

    /** Whether a plain scalar is open (it may go on in the next line), and the indent that its next line must exceed. */
    var plain = false
    var plainParent = -1

    /** Whether the last token was a whole node (a quoted scalar, an alias, a flow collection): a `:` after it is a key's. */
    var afterNode = false

    /** The column the node of this line begins at, with its properties: what a key is indented by; -1 for none. */
    var nodeColumn = -1

    /** A document marker ends everything open. */
    fun restart() {
        levels.clear()
        quote = NONE
        blockParent = NO_BLOCK
        plain = false
        afterNode = false
    }

    /** Where the node of this line begins, if it has no start yet (in a block, not a flow). */
    fun mark(p: Int) {
        if (levels.flow == 0 && nodeColumn < 0) nodeColumn = p - lineStart
    }

    fun merge() {
        if (++merges > limits.merges) throw Refused(limits.mergesReason)
    }

    /** Whether a `#` at [p] starts a comment: at the start of the line, or after a blank. */
    fun isSeparated(p: Int) = p == lineStart || isBlank(text[p - 1])

    /** A `:`, `-` or `?` that is a block indicator at [p] (or a `:` that follows a whole node, as in JSON). */
    fun isIndicator(p: Int, end: Int): Boolean {
        val c = text[p]
        return (c == ':' && afterNode) || (c in BLOCK_INDICATORS && endsWord(c, p, end))
    }

    /** Whether the `:`, `-` or `?` at [p] is followed by what makes it an indicator: a blank, the end, or (flow, a colon) `,[]{}`. */
    fun endsWord(c: Char, p: Int, end: Int): Boolean =
        p + 1 >= end || isBlank(text[p + 1]) || (c == ':' && levels.flow > 0 && isFlowIndicator(text[p + 1]))

    /** A key's `:` ends its node's line: a level at the column the node began. */
    fun pushKey() {
        if (levels.flow == 0 && nodeColumn >= 0) levels.push(2 * nodeColumn)
    }

    companion object {
        const val NONE = '\u0000'
        const val NO_BLOCK = -1
    }
}

/** One pass over the lines of [text]; throws [Refused] at the first thing over a limit. */
internal class YamlScan(private val text: String, private val limits: YamlLimits) {
    private val state = YamlState(text, limits)
    private val scalars = YamlScalars(state)
    private val nodes = YamlNodes(state, scalars)

    fun scan() {
        var start = if (text.startsWith(BOM)) 1 else 0
        while (true) {
            var end = start
            while (end < text.length && !isBreak(text[end])) {
                if (isOldBreak(text[end])) throw Refused(YamlGuard.BREAK)
                end++
            }
            line(start, end)
            if (end >= text.length) return budget()
            start = end + if (text.startsWith("\r\n", end)) 2 else 1
        }
    }

    /** What the merge keys and the aliases may cost, once the file is read: [YamlLimits.mergeWork] and [YamlLimits.aliasWork]. */
    private fun budget() {
        if (state.merges * state.entries * state.entries > limits.mergeWork) throw Refused(limits.mergeWorkReason)
        if (state.anchors * state.entries > limits.aliasWork) throw Refused(limits.aliasWorkReason)
    }

    private fun line(start: Int, end: Int) {
        state.lineStart = start
        state.nodeColumn = -1
        var content = start
        while (content < end && isBlank(text[content])) content++
        when {
            isMarker(start, end) -> {
                state.restart()
                lex(start + MARKER_LENGTH, end)
            }
            state.quote != YamlState.NONE -> lex(start, end)
            state.blockParent != YamlState.NO_BLOCK && (content == end || spaces(start) > state.blockParent) -> Unit
            else -> fresh(start, content, end)
        }
    }

    /** A document marker (`---`, `...`) at the first column ends everything open. */
    private fun isMarker(start: Int, end: Int): Boolean = end - start >= MARKER_LENGTH &&
        (text.startsWith("---", start) || text.startsWith("...", start)) &&
        (end - start == MARKER_LENGTH || isBlank(text[start + MARKER_LENGTH]))

    private fun spaces(start: Int): Int {
        var i = start
        // Only called on a line with content, so a character that is no space stops the loop within the line.
        while (text[i] == ' ') i++
        return i - start
    }

    /** A line that starts a node, or goes on in a plain scalar. */
    private fun fresh(start: Int, content: Int, end: Int) {
        state.blockParent = YamlState.NO_BLOCK
        if (start < end && text[start] == '%') throw Refused(YamlGuard.DIRECTIVE)
        if (content < end && state.levels.flow == 0 && text[content] != '#') {
            state.afterNode = false
            val column = content - start
            if (state.plain && column <= state.plainParent) state.plain = false
            if (!state.plain) state.levels.unwind(if (state.isIndicator(content, end)) 2 * column + 1 else 2 * column)
        }
        lex(start, end)
    }

    private fun lex(from: Int, end: Int) {
        var p = from
        while (p < end) {
            p = when {
                state.quote != YamlState.NONE -> scalars.quoted(p, end)
                state.plain -> scalars.plainText(p, end)
                else -> nodes.token(p, end)
            }
        }
    }
}
