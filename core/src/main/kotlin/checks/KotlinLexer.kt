package ch.nokillswit.anubis.checks

import java.util.BitSet

/** One `@Suppress` or `@SuppressWarnings` the lexer found: the 1-based [line] it starts on and the [text] that names it. */
internal class KotlinAnnotation(val line: Int, val text: String)

/**
 * What one pass over a Kotlin file saw: its [annotations], and per 1-based line whether it holds code (any non-blank character
 * outside a comment; the text of a string counts) and whether it holds a comment. [code] is the text with only its code left.
 */
internal class KotlinLexing(
    val annotations: List<KotlinAnnotation>,
    private val codeLines: BitSet,
    private val commentLines: BitSet,
    private val text: String,
    private val codeChars: BitSet,
    private val nameChars: BitSet,
) {
    fun hasCode(line: Int): Boolean = codeLines[line]

    fun hasComment(line: Int): Boolean = commentLines[line]

    /**
     * The file with everything that is not code blanked out, character for character: a comment, the text of a string, a raw
     * string or a character literal, and a template's `${` and its closing `}`, become blanks (a line break stays), so every
     * offset and line is the file's. The opening quote of a string or character stays, as the mark that something is there; a
     * backtick name becomes underscores, so it reads as one identifier whose text is the file's at the same offsets.
     */
    fun code(): String {
        val blanked = CharArray(text.length) {
            when {
                text[it] == '\n' -> '\n'
                codeChars[it] -> text[it]
                nameChars[it] -> '_'
                else -> ' '
            }
        }
        return String(blanked)
    }
}

/** Where a template expression `${ … }` of a string was opened, and how deep its braces are: a stack of at most [MAX_FRAMES]. */
internal class TemplateFrames {
    private val inRaw = BooleanArray(MAX_FRAMES)
    private val depth = IntArray(MAX_FRAMES)
    private var size = 0

    val isOpen: Boolean get() = size > 0
    val canOpen: Boolean get() = size < MAX_FRAMES

    /** Opens an expression of a raw string when [raw], else of a string. */
    fun open(raw: Boolean) {
        inRaw[size] = raw
        depth[size] = 0
        size++
    }

    /** A `{` inside the open expression. */
    fun deepen() {
        depth[size - 1]++
    }

    /** A `}` inside the open expression: null while it closes a brace of the expression, else whether the string it ends in is raw. */
    fun closeBrace(): Boolean? {
        if (depth[size - 1] > 0) {
            depth[size - 1]--
            return null
        }
        size--
        return inRaw[size]
    }

    companion object {
        /** Deeper than this, a `${` is text: the stack is a bound, not a limit of the language. */
        const val MAX_FRAMES = 32
    }
}

private enum class Mode { CODE, STRING, RAW }

/**
 * Reads a Kotlin file once, front to back, without recursion: comments (nested), strings, raw strings with their template
 * expressions, character literals and backtick names are told apart so that an annotation is only found in code. Every step
 * moves forward and every look-ahead either consumes what it reads or is capped; a line is counted at each `\n`.
 */
internal class KotlinLexer(private val text: String) {
    private val codeLines = BitSet()
    private val commentLines = BitSet()
    private val codeChars = BitSet()
    private val nameChars = BitSet()
    private val found = mutableListOf<KotlinAnnotation>()
    private val frames = TemplateFrames()
    private var line = 1
    private var mode = Mode.CODE

    fun lex(): KotlinLexing {
        var at = 0
        while (at < text.length) {
            at = if (text[at] == '\n') endOfLine(at) else step(at)
        }
        return KotlinLexing(found, codeLines, commentLines, text, codeChars, nameChars)
    }

    private fun step(at: Int): Int = when {
        mode == Mode.CODE -> code(at)
        mode == Mode.STRING -> string(at)
        else -> raw(at)
    }

    /** A string that is not closed ends with its line (a raw string does not). */
    private fun endOfLine(at: Int): Int {
        if (mode == Mode.STRING) mode = Mode.CODE
        line++
        return at + 1
    }

    private fun code(at: Int): Int = when {
        text.startsWith("//", at) -> lineComment(at)
        text.startsWith("/*", at) -> blockComment(at)
        text.startsWith(RAW_QUOTE, at) -> {
            codeLines.set(line)
            codeChars.set(at)
            mode = Mode.RAW
            at + RAW_QUOTE.length
        }
        text[at] == '"' -> {
            codeLines.set(line)
            codeChars.set(at)
            mode = Mode.STRING
            at + 1
        }
        text[at] == '\'' -> {
            codeLines.set(line)
            codeChars.set(at)
            KotlinTokens.charEnd(text, at)
        }
        text[at] == '`' -> {
            codeLines.set(line)
            KotlinTokens.quotedNameEnd(text, at).also { nameChars.set(at, it) }
        }
        else -> other(at)
    }

    private fun lineComment(at: Int): Int {
        commentLines.set(line)
        val end = text.indexOf('\n', at)
        return if (end < 0) text.length else end
    }

    /** A block comment nests; every line it touches holds a comment, one that is not closed runs to the end of the file. */
    private fun blockComment(at: Int): Int {
        commentLines.set(line)
        var depth = 1
        var i = at + 2
        while (i < text.length && depth > 0) {
            when {
                text.startsWith("/*", i) -> {
                    depth++
                    i += 2
                }
                text.startsWith("*/", i) -> {
                    depth--
                    i += 2
                }
                else -> {
                    if (text[i] == '\n') commentLines.set(++line)
                    i++
                }
            }
        }
        return i
    }

    /** Braces of a template expression, annotations, and any other character of code (which [KotlinLexing.code] keeps). */
    private fun other(at: Int): Int {
        val c = text[at]
        if (!c.isWhitespace()) {
            codeLines.set(line)
            codeChars.set(at)
        }
        return when {
            c == '{' && frames.isOpen -> {
                frames.deepen()
                at + 1
            }
            c == '}' && frames.isOpen -> {
                frames.closeBrace()?.let {
                    codeChars.clear(at)
                    mode = if (it) Mode.RAW else Mode.STRING
                }
                at + 1
            }
            c == '@' -> {
                val end = KotlinTokens.annotationNameEnd(text, at + 1)
                codeChars.set(at, end)
                KotlinTokens.suppressText(text, at, end)?.let { found += KotlinAnnotation(line, it) }
                end
            }
            else -> at + 1
        }
    }

    /** A backslash skips the next character unless that ends the line; a quote ends the string; `${` opens an expression. */
    private fun string(at: Int): Int {
        codeLines.set(line)
        return when {
            text[at] == '\\' && !text.startsWith("\n", at + 1) -> at + 2
            text[at] == '"' -> {
                mode = Mode.CODE
                at + 1
            }
            text.startsWith(TEMPLATE, at) && frames.canOpen -> {
                frames.open(raw = false)
                mode = Mode.CODE
                at + TEMPLATE.length
            }
            else -> at + 1
        }
    }

    /** A raw string ends at three quotes and every quote that follows them. */
    private fun raw(at: Int): Int {
        if (!text[at].isWhitespace()) codeLines.set(line)
        return when {
            text.startsWith(RAW_QUOTE, at) -> {
                mode = Mode.CODE
                var end = at + RAW_QUOTE.length
                while (end < text.length && text[end] == '"') end++
                end
            }
            text.startsWith(TEMPLATE, at) && frames.canOpen -> {
                frames.open(raw = true)
                mode = Mode.CODE
                at + TEMPLATE.length
            }
            else -> at + 1
        }
    }

    private companion object {
        const val RAW_QUOTE = "\"\"\""
        const val TEMPLATE = "\${"
    }
}

/** The stateless looks of the lexer at what follows a character: each returns where the token ends, and none reads past a cap. */
internal object KotlinTokens {
    /** How far from its opening quote the closing quote of an escaped character literal (`'"'`) may be. */
    const val CHAR_LOOKAHEAD = 9

    /** An annotation's text reaches at most this far from its `@`: to the first `)` within it, else the name alone. */
    const val ANNOTATION_REACH = Suppression.MAX_TEXT_CHARS

    private const val QUOTED_CHAR_LENGTH = 3
    private const val NAME_PUNCTUATION = "_.:["
    private val SEGMENT_BREAKS = charArrayOf('.', ':', '[')
    private val SUPPRESS_NAMES = setOf("Suppress", "SuppressWarnings")

    /**
     * The end of the character literal that opens at [at]: `'x'` (x is not a newline), or `'\` and a character with its closing
     * quote within [CHAR_LOOKAHEAD] characters on the same line; otherwise the quote is one character of code.
     */
    fun charEnd(text: String, at: Int): Int = when {
        text.startsWith("\\", at + 1) && !text.startsWith("\n", at + 2) -> escapedCharEnd(text, at)
        text.startsWith("'", at + 2) && text[at + 1] != '\n' -> at + QUOTED_CHAR_LENGTH
        else -> at + 1
    }

    private fun escapedCharEnd(text: String, at: Int): Int {
        val limit = minOf(text.length, at + CHAR_LOOKAHEAD)
        var i = at + QUOTED_CHAR_LENGTH
        while (i < limit && text[i] != '\'' && text[i] != '\n') i++
        return if (i < limit && text[i] == '\'') i + 1 else at + 1
    }

    /** The end of the backtick name that opens at [at]: its pair on the same line; without one the backtick is one character. */
    fun quotedNameEnd(text: String, at: Int): Int {
        var i = at + 1
        while (i < text.length && text[i] != '`' && text[i] != '\n') i++
        return if (i < text.length && text[i] == '`') i + 1 else at + 1
    }

    /** Where the name that starts at [from] ends: letters, digits and `_ . : [` (`kotlin.Suppress`, `file:Suppress`, `[Suppress`). */
    fun annotationNameEnd(text: String, from: Int): Int {
        var i = from
        while (i < text.length && (text[i].isLetterOrDigit() || text[i] in NAME_PUNCTUATION)) i++
        return i
    }

    /** The last segment of the annotation name that runs from [from] to [nameEnd], split at `. : [` (`kotlin.test.Test` is `Test`). */
    fun simpleName(text: String, from: Int, nameEnd: Int): String {
        val name = text.substring(from, nameEnd)
        return name.substring(name.lastIndexOfAny(SEGMENT_BREAKS) + 1)
    }

    /**
     * The text of the annotation `@` at [at] whose name ends at [nameEnd], or null when it is not `Suppress` or
     * `SuppressWarnings` (the last segment of the name, split at `. : [`). The text runs from the `@` through the first `)`
     * within [ANNOTATION_REACH] characters and on the line; without one it is the name.
     */
    fun suppressText(text: String, at: Int, nameEnd: Int): String? {
        if (simpleName(text, at + 1, nameEnd) !in SUPPRESS_NAMES) return null
        val limit = minOf(text.length, at + ANNOTATION_REACH)
        var i = nameEnd
        while (i < limit && text[i] != ')' && text[i] != '\n') i++
        val end = if (i < limit && text[i] == ')') i + 1 else nameEnd
        return text.substring(at, end).take(ANNOTATION_REACH)
    }
}
