package ch.nokillswit.anubis.model

/**
 * [text] made plain: every control character (C0 including NUL and ESC, DEL, C1), the Unicode line and paragraph separators and
 * every format character (category Cf: the bidirectional controls U+202A to U+202E and U+2066 to U+2069, U+200E and U+200F, the
 * zero-width ones, the soft hyphen, the BOM, and the tag characters of the supplementary planes) becomes a space. What a repo
 * holds (a path, a package name, a `uses:`) goes on to a terminal, a log, a report and a store, where such a character would move
 * a cursor, reorder what is read or hide text, so a finding, an error and a report row are made plain where they are built.
 */
fun plainText(text: String): String {
    val plain = StringBuilder(text.length)
    text.codePoints().forEach { plain.appendCodePoint(if (isOdd(it)) ' '.code else it) }
    return plain.toString()
}

private fun isOdd(codePoint: Int) = Character.isISOControl(codePoint) || codePoint == LINE_SEPARATOR || codePoint == PARAGRAPH_SEPARATOR ||
    Character.getType(codePoint) == Character.FORMAT.toInt()

private const val LINE_SEPARATOR = 0x2028
private const val PARAGRAPH_SEPARATOR = 0x2029
