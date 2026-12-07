package ch.nokillswit.anubis.checks

/** What one line holds: the text of its code spans, and the line with the spans (backticks included) cut out. */
internal class Inline(val codeSpans: List<String>, val rest: String) {
    companion object {
        /** The longest link target read: a longer one is no path of a repo, and a scan never goes further than this. */
        const val MAX_TARGET_CHARS = 2048

        /**
         * The code spans of [text], by the CommonMark rule: a run of backticks is closed by the next run of the same length,
         * and one that is not closed is just backticks. One pass over the text, plus a lookup per run: linear, never recursive.
         */
        fun of(text: String): Inline {
            val runs = backtickRuns(text)
            val nextSame = IntArray(runs.size) { NONE }
            val last = HashMap<Int, Int>()
            for (index in runs.indices.reversed()) {
                nextSame[index] = last[runs[index].length] ?: NONE
                last[runs[index].length] = index
            }
            val spans = mutableListOf<String>()
            val rest = StringBuilder()
            var copied = 0
            var index = 0
            while (index < runs.size) {
                val closer = nextSame[index]
                if (closer == NONE) {
                    index++
                } else {
                    val open = runs[index]
                    spans += text.substring(open.start + open.length, runs[closer].start)
                    rest.append(text, copied, open.start)
                    copied = runs[closer].start + runs[closer].length
                    index = closer + 1
                }
            }
            return Inline(spans, rest.append(text, copied, text.length).toString())
        }

        /**
         * The targets of the inline links `[text](target "title")` and images of [text]: one pass, a bracket depth, and a bounded
         * look past each `](`. The target holds no whitespace, and one level of balanced parentheses (`docs/a(1).md`); a title
         * in `"…"` or `'…'` may follow; `<…>` around the target is dropped.
         */
        fun linkTargets(text: String): List<String> {
            val targets = mutableListOf<String>()
            var depth = 0
            for (at in text.indices) {
                when {
                    text[at] == '[' -> depth++
                    text[at] == ']' && depth > 0 -> {
                        depth--
                        targets += listOfNotNull(afterBracket(text, at))
                    }
                }
            }
            return targets
        }

        /** The target of the link whose text ends with the `]` at [at], when a well-formed `(target)` follows. */
        private fun afterBracket(text: String, at: Int): String? = if (text.startsWith("(", at + 1)) destination(text, at + 2) else null

        private fun destination(text: String, from: Int): String? {
            val spaced = skipSpaces(text, from)
            val start = if (text.startsWith("<", spaced)) spaced + 1 else spaced
            val end = targetEnd(text, start)
            return if (end > start && endsLink(text, end)) text.substring(start, end) else null
        }

        /** Where the target that starts at [start] ends (at a space, a `>` or the `)` that closes the link), or -1 when it is none. */
        private fun targetEnd(text: String, start: Int): Int {
            val limit = minOf(text.length, start + MAX_TARGET_CHARS + 1)
            var parens = 0
            var at = start
            while (at < limit && !text[at].isWhitespace() && text[at] != '>') {
                when {
                    text[at] == '(' -> parens++
                    text[at] == ')' && parens == 0 -> break
                    text[at] == ')' -> parens--
                }
                if (parens > 1) return -1
                at++
            }
            return if (parens == 0 && at - start <= MAX_TARGET_CHARS) at else -1
        }

        /** Whether the destination that ended at [from] is followed by an optional title and then the `)`. */
        private fun endsLink(text: String, from: Int): Boolean {
            val afterTarget = if (text.startsWith(">", from)) from + 1 else from
            var at = skipSpaces(text, afterTarget)
            if (at > afterTarget && (text.startsWith("\"", at) || text.startsWith("'", at))) {
                val close = text.indexOf(text[at], at + 1)
                if (close < 0) return false
                at = skipSpaces(text, close + 1)
            }
            return text.startsWith(")", at)
        }

        private fun skipSpaces(text: String, from: Int): Int {
            var at = from
            while (at < text.length && text[at].isWhitespace()) at++
            return at
        }

        /** A maximal run of backticks. */
        private class Run(val start: Int, val length: Int)

        private fun backtickRuns(text: String): List<Run> {
            val runs = mutableListOf<Run>()
            var at = 0
            while (at < text.length) {
                if (text[at] == '`') {
                    val start = at
                    while (at < text.length && text[at] == '`') at++
                    runs += Run(start, at - start)
                } else {
                    at++
                }
            }
            return runs
        }

        private const val NONE = -1
    }
}
