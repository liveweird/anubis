package ch.nokillswit.anubis.checks

import java.nio.charset.StandardCharsets

/**
 * The text of the paths a document writes, read by hand: a regex that repeats a group recurses once per repetition, and a path of
 * 2,000 segments (or a link of 700 escapes) would overflow the stack of a small thread.
 */
internal object PathText {
    /** What follows the colon of `path:line`: up to nine digits (a line number that fits an [Int]), and `-` and as many for the last. */
    private val LINE_NUMBERS = Regex("^(\\d{1,9})(?:-(\\d{1,9}))?$")
    private const val SEGMENT_CHARS = "_.@+-"
    private const val HEX_DIGITS = 16
    private const val ESCAPE_LENGTH = 3

    /** The line numbers of `12` or `12-20`; null when [text] is neither. */
    fun lineNumbers(text: String): List<Int>? {
        val match = LINE_NUMBERS.matchEntire(text) ?: return null
        return match.groupValues.drop(1).filter { it.isNotEmpty() }.map { it.toInt() }
    }

    /** [text] without a leading `./` when what is left is a path: `a/b`, `a/b/` or `a/`, of segments and elisions; null if it is none. */
    fun body(text: String): String? = listOf(text.removePrefix("./"), text).firstOrNull { isPath(it) }

    private fun isPath(text: String): Boolean {
        val parts = text.removeSuffix("/").split('/')
        return (parts.size >= 2 || text.endsWith("/")) && parts.all { isSegment(it) }
    }

    private fun isSegment(part: String): Boolean = part == Markdown.ELISION || (part.isNotEmpty() && part.all { isSegmentChar(it) })

    private fun isSegmentChar(c: Char): Boolean = c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c in SEGMENT_CHARS

    private fun isHex(c: Char): Boolean = c in '0'..'9' || c in 'a'..'f' || c in 'A'..'F'

    /** `%XX` runs as UTF-8 (a malformed run becomes U+FFFD); a `%` that is no escape and a `+` stay as they are. */
    fun percentDecoded(path: String): String {
        val decoded = StringBuilder()
        var at = 0
        while (at < path.length) {
            val end = escapesEnd(path, at)
            if (end == at) {
                decoded.append(path[at++])
            } else {
                val escapes = path.substring(at, end).chunked(ESCAPE_LENGTH)
                val bytes = ByteArray(escapes.size) { escapes[it].substring(1).toInt(HEX_DIGITS).toByte() }
                decoded.append(String(bytes, StandardCharsets.UTF_8))
                at = end
            }
        }
        return decoded.toString()
    }

    /** Where the run of `%XX` escapes that starts at [from] ends; [from] itself when there is none. */
    private fun escapesEnd(path: String, from: Int): Int {
        var at = from
        while (isEscape(path, at)) at += ESCAPE_LENGTH
        return at
    }

    private fun isEscape(path: String, at: Int): Boolean {
        val escape = path.substring(at, minOf(at + ESCAPE_LENGTH, path.length))
        return escape.length == ESCAPE_LENGTH && escape[0] == '%' && escape.drop(1).all { isHex(it) }
    }
}
