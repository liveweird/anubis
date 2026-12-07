package ch.nokillswit.anubis.checks

/** A line of a document with its 1-based number. */
internal data class Line(val number: Int, val text: String)

/** The lines of a document that are outside fenced blocks and HTML comments, and how many were too long to keep. */
internal class Unfenced private constructor(val lines: List<Line>, val skipped: Int) {
    /** An open fenced block: its marker character, its length and its indentation in columns. */
    private class Fence(val marker: Char, val length: Int, val indent: Int)

    /** The state of one pass over a document (see [Markdown] for the rules). */
    private class Pass {
        private var fence: Fence? = null
        private var inComment = false

        private val lists = Lists()
        var skipped = 0
            private set

        /** What is left of [line] outside fences and comments, or null when nothing is. */
        fun next(line: String): String? {
            val open = fence
            return when {
                open != null -> inFence(open, line)
                inComment -> afterComment(line)
                else -> outside(line)
            }
        }

        private fun inFence(open: Fence, line: String): String? {
            if (closes(open, line)) fence = null
            return null
        }

        private fun outside(line: String): String? {
            val rest = line.substring(afterQuotes(line))
            if (rest.isNotBlank()) {
                lists.leave(columns(rest))
                lists.enter(rest)
            }
            val opener = opener(line)
            if (opener != null) {
                fence = opener
                return null
            }
            return visible(line)
        }

        private fun afterComment(line: String): String? {
            val end = line.indexOf(COMMENT_END)
            if (end < 0) return null
            inComment = false
            return visible(line.substring(end + COMMENT_END.length))
        }

        /** [text] without its comments, or null when it is too long (counted) or nothing is left of it. */
        private fun visible(text: String): String? {
            if (text.length > Markdown.MAX_LINE_CHARS) {
                skipped++
                if (text.trimStart().startsWith(COMMENT_START) && COMMENT_END !in text) inComment = true
                return null
            }
            return withoutComments(text)
        }

        /**
         * [line] without its comments (each is one space). A `<!--` counts only outside a code span (an even number of backticks
         * before it); a comment that is not closed on the line opens a multi-line one when only blanks come before it, and is
         * text otherwise.
         */
        private fun withoutComments(line: String): String {
            val kept = StringBuilder()
            var copied = 0
            for (start in commentStarts(line)) {
                if (start < copied) continue
                val end = line.indexOf(COMMENT_END, start + COMMENT_START.length)
                if (end < 0) return unclosed(line, start, copied, kept)
                kept.append(line, copied, start).append(' ')
                copied = end + COMMENT_END.length
            }
            return kept.append(line, copied, line.length).toString()
        }

        /** The text of [line] when its comment at [start] is not closed on it: [kept], then the rest, or the part before it. */
        private fun unclosed(line: String, start: Int, copied: Int, kept: StringBuilder): String {
            if (line.substring(0, start).isBlank()) {
                inComment = true
                return kept.append(line, copied, start).toString()
            }
            return kept.append(line, copied, line.length).toString()
        }

        /** Where a `<!--` is in [line], outside its code spans. One pass. */
        private fun commentStarts(line: String): List<Int> {
            val starts = mutableListOf<Int>()
            var ticks = 0
            for (at in line.indices) {
                if (line[at] == '`') {
                    ticks++
                } else if (ticks % 2 == 0 && line.startsWith(COMMENT_START, at)) {
                    starts += at
                }
            }
            return starts
        }

        /** The fence [line] opens: in a block quote or not, on its own or right after a list marker (`- ```sh`). */
        private fun opener(line: String): Fence? {
            val body = container(line, items = true)
            val match = FENCE.find(body.text) ?: return null
            val (marker, info) = match.destructured
            val allowed = body.inItem || body.indent <= MAX_INDENT || lists.hold(body.indent)
            val infoOk = marker.first() == '~' || '`' !in info
            return if (allowed && infoOk) Fence(marker.first(), marker.length, body.indent) else null
        }

        private fun closes(open: Fence, line: String): Boolean {
            val body = container(line, items = false)
            val match = FENCE.find(body.text) ?: return false
            val (marker, info) = match.destructured
            return marker.first() == open.marker && marker.length >= open.length && info.isBlank() &&
                body.indent <= open.indent + MAX_INDENT
        }
    }

    /** The content columns of the list items the line being read is inside of, outermost first. */
    private class Lists {
        private val starts = ArrayDeque<Int>()

        /**
         * Whether a fence indented by [indent] columns sits in a list item's content (up to three columns past its start); the
         * items that start further right have been [leave]d by then.
         */
        fun hold(indent: Int): Boolean = starts.any { indent - it <= MAX_INDENT }

        /** A line indented less than a list item's content ends that item. */
        fun leave(indent: Int) {
            while (starts.isNotEmpty() && indent < starts.last()) starts.removeLast()
        }

        /** A line that is a list item opens one. */
        fun enter(line: String) {
            val match = ITEM.find(line) ?: return
            val (space, marker, gapText) = match.destructured
            val spaces = columns(gapText)
            val gap = if (spaces in 1..MAX_ITEM_GAP) spaces else 1
            starts.addLast(columns(space) + marker.length + gap)
        }
    }

    companion object {
        private const val COMMENT_START = "<!--"
        private const val COMMENT_END = "-->"
        private const val MAX_INDENT = 3
        private const val MAX_ITEM_GAP = 4
        private const val TAB_COLUMNS = 4

        /** A fence marker and its info string, at the start of a line's text (`[^\n]`: no line terminator ends a line early). */
        private val FENCE = Regex("^(`{3,}|~{3,})([^\n]*)$")
        private val ITEM = Regex("^([ \t]*)([-*+]|\\d{1,9}[.)])([ \t]+|$)")

        /** A list item with content on its line: the indentation, the marker, one to four spaces, and the content. */
        private val ITEM_CONTENT = Regex("^([ \t]*)([-*+]|\\d{1,9}[.)])([ \t]{1,4})(\\S[^\n]*)$")

        /** How many `>` block quote prefixes are stripped before a fence is looked for. */
        private const val MAX_QUOTE_DEPTH = 8

        /** What a line holds inside its containers: its [text] from the content on, [indent] columns in, and whether a list marker led. */
        private class Container(val indent: Int, val text: String, val inItem: Boolean)

        /** Where the text of [line] starts once its block quote prefixes (`> `, up to three spaces before each `>`) are gone. */
        private fun afterQuotes(line: String): Int {
            var at = 0
            repeat(MAX_QUOTE_DEPTH) {
                var marker = at
                while (marker < line.length && line[marker] == ' ' && marker - at < MAX_INDENT) marker++
                if (marker < line.length && line[marker] == '>') at = if (line.startsWith("> ", marker)) marker + 2 else marker + 1
            }
            return at
        }

        /** [line] without its block quote prefixes, and, with [items], without a list marker that has content after it. */
        private fun container(line: String, items: Boolean): Container {
            val rest = line.substring(afterQuotes(line))
            val item = if (items) ITEM_CONTENT.find(rest) else null
            if (item == null) return Container(columns(rest), rest.trimStart(' ', '\t'), false)
            val (space, marker, gap) = item.destructured
            return Container(columns(space) + marker.length + columns(gap), item.groupValues.last(), true)
        }

        private fun columns(text: String): Int =
            text.takeWhile { it == ' ' || it == '\t' }.sumOf { if (it == '\t') TAB_COLUMNS else 1 }

        /** The lines of [text] that are outside fenced blocks and comments, CR dropped. */
        fun of(text: String): Unfenced {
            val pass = Pass()
            val kept = mutableListOf<Line>()
            text.split('\n').forEachIndexed { index, raw ->
                pass.next(raw.trimEnd('\r'))?.let { kept += Line(index + 1, it) }
            }
            return Unfenced(kept, pass.skipped)
        }
    }
}
