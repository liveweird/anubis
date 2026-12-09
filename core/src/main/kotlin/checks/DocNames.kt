package ch.nokillswit.anubis.checks

/**
 * The bare file names a document writes in code spans (DESIGN.md M2-6c): `Main.kt`, `build.gradle.kts`, `Foo.kt:12`, one segment
 * (no `/`) of `[A-Za-z0-9_.@+-]` that does not start with a dot and ends in `.ext` (letters and digits), with an optional `:N` or
 * `:N-M`. What the name's extension says about whether the repo's own sources have it is the caller's: [extension]. A span is
 * read by hand, never by a regex, and is no name when it is over [Markdown.MAX_PATH_CHARS] or holds an elision (`...`).
 */
internal object DocNames {
    private const val SEGMENT_CHARS = "_.@+-"

    /** The file name the (trimmed) code span [span] is, without its line numbers; null when it is none. */
    fun of(span: String): String? {
        val colon = span.indexOf(':')
        val name = if (colon < 0) span else span.substring(0, colon)
        val lines = colon < 0 || PathText.lineNumbers(span.substring(colon + 1)) != null
        return name.takeIf { span.length <= Markdown.MAX_PATH_CHARS && lines && isFileName(it) }
    }

    /** The text after the last dot of [name]: `kt` for `Main.kt`. */
    fun extension(name: String): String = name.substringAfterLast('.')

    private fun isFileName(name: String): Boolean {
        val dot = name.lastIndexOf('.')
        val extension = name.substring(dot + 1)
        return dot > 0 && name[0] != '.' && extension.isNotEmpty() && extension.all { isAlphanumeric(it) } && "..." !in name &&
            name.all { isAlphanumeric(it) || it in SEGMENT_CHARS }
    }

    private fun isAlphanumeric(c: Char): Boolean = c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9'
}
