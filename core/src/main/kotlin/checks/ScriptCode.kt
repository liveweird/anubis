package ch.nokillswit.anubis.checks

private enum class ScriptMode { CODE, TEMPLATE }

/**
 * A TypeScript or JavaScript file with only its code left (DESIGN.md M2-6b): [mask] blanks out every comment, the text of a string
 * or a template, and a regular expression, character for character, so every offset and line of what is left is the file's.
 * What stays is the mark that something was there, which a reader of the code needs: a string keeps its two quotes, a template its
 * two backticks (its `${` and the `}` that closes it are blanked, the expression between them is code), a regular expression
 * becomes a `_`.
 *
 * Read once, front to back, without recursion; a template inside a template expression is told apart by [TemplateFrames] (at most
 * [TemplateFrames.MAX_FRAMES] deep, then a `${` is text). Every step consumes what it reads, and a look-ahead stops at the end of its
 * line (a string, a regular expression); a regular expression's look-ahead that finds no closing `/` is not made again on that line,
 * so the scan is linear in the file whatever one line holds (`(/[/[/[…`).
 *
 * Known errors, accepted: a `/` is a regular expression where it follows `(`, `,`, `=`, `:`, `[`, `!`, `&`, `|`, `?`, `{`, `}`, `;`,
 * `return` or the start of a line, and has a closing `/` on its line (`/>` never is one), so a division that starts a line or follows
 * `}` and closes later on its line is read as a regular expression; after one `/` on a line that has no closing `/`, no later `/` of
 * that line starts a regular expression; a quote in JSX text starts a string that ends with its line; a `//` in JSX text blanks the
 * rest of its line; a line break inside a string after a backslash continues the string.
 */
internal object ScriptCode {
    /** Where a `/` can start a regular expression, apart from `return` and the start of a line. */
    private const val REGEX_PRECEDERS = "(,=:[!&|?{};"
    private const val LINE_START = '\n'
    private const val QUOTES = "'\""
    private const val RETURN = "return"

    fun mask(text: String): String = Masker(text).run()

    /** Blanks [from] up to [to] of [out] (a line break stays) and returns [to]. */
    private fun blank(out: CharArray, from: Int, to: Int): Int {
        for (i in from until to) if (out[i] != '\n') out[i] = ' '
        return to
    }

    private fun lineEnd(text: String, at: Int): Int = text.indexOf('\n', at).let { if (it < 0) text.length else it }

    private fun blockEnd(text: String, at: Int): Int = text.indexOf("*/", at + 2).let { if (it < 0) text.length else it + 2 }

    /** The `/` that closes the regular expression opened at [at], or -1 when its line has none. A `/` inside `[…]` does not. */
    private fun regexEnd(text: String, at: Int): Int {
        var i = at + 1
        var inClass = false
        while (i < text.length && text[i] != '\n') {
            val c = text[i]
            if (c == '\\' && i + 1 < text.length && text[i + 1] != '\n') {
                i++
            } else if (c == '/' && !inClass) {
                return i
            } else if (c == '[' || c == ']') {
                inClass = c == '['
            }
            i++
        }
        return -1
    }

    /** The end of the string opened at [at] by [quote]: its closing quote or, unclosed, its line's end. A backslash skips a character. */
    private fun stringEnd(text: String, at: Int, quote: Char): Int {
        var i = at + 1
        while (i < text.length && text[i] != '\n' && text[i] != quote) {
            i += if (text[i] == '\\' && i + 1 < text.length) 2 else 1
        }
        return minOf(i, text.length)
    }

    private class Masker(private val text: String) {
        private val out = text.toCharArray()
        private val frames = TemplateFrames()
        private var mode = ScriptMode.CODE
        private var last = LINE_START
        private var lastWordIsReturn = false

        /** A regular expression's look-ahead found no closing `/` before this offset, the end of its line: none is tried before it. */
        private var noRegexBefore = 0

        fun run(): String {
            var at = 0
            while (at < text.length) {
                at = if (mode == ScriptMode.TEMPLATE) template(at) else code(at)
            }
            return String(out)
        }

        private fun code(at: Int): Int {
            val c = text[at]
            return when {
                c == '\n' -> {
                    last = LINE_START
                    at + 1
                }
                c.isWhitespace() -> at + 1
                text.startsWith("//", at) -> blank(out, at, lineEnd(text, at))
                text.startsWith("/*", at) -> blank(out, at, blockEnd(text, at))
                c == '/' && startsRegex(at) -> regex(at)
                c in QUOTES -> string(at, c)
                c == '`' -> {
                    mode = ScriptMode.TEMPLATE
                    mark('`')
                    at + 1
                }
                frames.isOpen && c in "{}" -> templateBrace(at, c)
                else -> other(at, c)
            }
        }

        /** A `{` in a template expression is code, and so is a `}` that closes one of its own; the `}` that closes it is blanked. */
        private fun templateBrace(at: Int, c: Char): Int {
            if (c == '{') {
                frames.deepen()
                mark(c)
            } else if (frames.closeBrace() == null) {
                mark(c)
            } else {
                mode = ScriptMode.TEMPLATE
                out[at] = ' '
            }
            return at + 1
        }

        /** An identifier or number is one step, so `return` is told from a longer word; any other character is one step. */
        private fun other(at: Int, c: Char): Int {
            var end = at + 1
            while (isWordPart(c) && end < text.length && isWordPart(text[end])) end++
            mark(c)
            lastWordIsReturn = end - at == RETURN.length && text.startsWith(RETURN, at)
            return end
        }

        private fun mark(c: Char) {
            last = c
            lastWordIsReturn = false
        }

        private fun startsRegex(at: Int): Boolean {
            val possible = !text.startsWith("/>", at) && (last == LINE_START || last in REGEX_PRECEDERS || lastWordIsReturn)
            val tried = possible && at >= noRegexBefore
            val found = tried && regexEnd(text, at) >= 0
            if (tried && !found) noRegexBefore = lineEnd(text, at)
            return found
        }

        private fun regex(at: Int): Int {
            val end = regexEnd(text, at)
            blank(out, at, end + 1)
            out[at] = '_'
            mark('_')
            return end + 1
        }

        private fun string(at: Int, quote: Char): Int {
            val end = stringEnd(text, at, quote)
            blank(out, at + 1, end)
            mark(quote)
            return if (end < text.length && text[end] == quote) end + 1 else end
        }

        /** Inside a template: a backslash skips a character, a backtick ends it, `${` opens an expression, the rest is text. */
        private fun template(at: Int): Int = when {
            text[at] == '\\' -> blank(out, at, minOf(at + 2, text.length))
            text[at] == '`' -> {
                mode = ScriptMode.CODE
                mark('`')
                at + 1
            }
            text.startsWith("\${", at) && frames.canOpen -> {
                frames.open(raw = false)
                mode = ScriptMode.CODE
                blank(out, at, at + 2)
            }
            else -> blank(out, at, at + 1)
        }
    }
}
