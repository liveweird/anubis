package ch.nokillswit.anubis.checks

/**
 * A link of a document with a fragment (`docs/a.md#usage`, `#usage`) on [line]: its [target] as written, the [path] it names
 * decoded (`""` for the document itself) and its [fragment] as written.
 */
internal data class FragmentLink(val line: Int, val target: String, val path: String, val fragment: String)

/**
 * The links of a document that name an anchor (DESIGN.md M2-6c): inline links and reference definitions, read from a line with its
 * code spans cut out ([Inline.rest]). Not read: external links (a scheme or `//`), an empty fragment, `#top` and GitHub's line
 * anchors (`#L12`, `#L12-L20`, `#L12C3`), which name no heading. Hand-written, linear, no regex over a line.
 */
internal object DocLinks {
    private const val MAX_INDENT = 3
    private const val LINE_ANCHOR_CHARS = "0123456789lc-"
    private const val ASCII_LIMIT = 128
    private const val TITLE_STARTS = "\"'("

    /** The links with a fragment on [line] number [number], whose text outside code spans is [rest]. */
    fun of(number: Int, rest: String): List<FragmentLink> =
        (Inline.linkTargets(rest) + listOfNotNull(definition(rest))).mapNotNull { link(number, it) }

    private fun link(number: Int, target: String): FragmentLink? {
        val hash = target.indexOf('#')
        val fragment = target.substring(hash + 1)
        val external = hasScheme(target) || target.startsWith("//")
        return if (hash < 0 || external || isNoHeading(fragment)) {
            null
        } else {
            FragmentLink(number, target, PathText.percentDecoded(target.substring(0, hash).substringBefore('?')), fragment)
        }
    }

    /** Whether [fragment] can name no heading: empty, `top`, or a line anchor of a file view. */
    private fun isNoHeading(fragment: String): Boolean {
        val lower = fragment.lowercase()
        val lines = lower.length > 1 && lower[0] == 'l' && lower[1].isDigit() && lower.all { it in LINE_ANCHOR_CHARS }
        return lower.isEmpty() || lower == "top" || lines
    }

    /** Whether [target] starts with a URI scheme (`https:`, `mailto:`): a letter, then letters, digits, `+`, `.` or `-`, then `:`. */
    private fun hasScheme(target: String): Boolean {
        val end = target.indexOfFirst { !(isAscii(it) || it in '0'..'9' || it == '+' || it == '.' || it == '-') }
        return end > 0 && target[end] == ':' && isAscii(target[0])
    }

    private fun isAscii(c: Char): Boolean = c.isLetter() && c.code < ASCII_LIMIT

    /** The target of the reference definition `[label]: target "title"` that [text] is, or null. */
    private fun definition(text: String): String? {
        val open = text.indexOfFirst { it != ' ' }
        val close = if (open in 0..MAX_INDENT && text[open] == '[' && !text.startsWith("[^", open)) text.indexOf(']', open + 1) else -1
        val after = if (close > open + 1 && text.startsWith(":", close + 1)) text.substring(close + 2).trim() else ""
        val token = after.takeWhile { !it.isWhitespace() }
        val title = after.substring(token.length).trim()
        val target = token.removePrefix("<").removeSuffix(">")
        return target.takeIf { it.isNotEmpty() && (title.isEmpty() || title[0] in TITLE_STARTS) }
    }
}
