package ch.nokillswit.anubis.checks

/**
 * A line of a Dockerfile split into words the way a shell does, as far as BuildKit's heredoc detection needs: whitespace separates
 * words except inside `'...'` or `"..."`, a backslash outside single quotes takes the next character along. One pass, no regex,
 * so the work is linear in the text; an unclosed quote runs to the end of the text.
 */
internal object ShellWords {
    private const val ESCAPE = '\\'
    private const val SINGLE = '\''
    private const val DOUBLE = '"'

    /** The words of [text], each as written: quotes and escapes kept. */
    fun split(text: String): List<String> {
        val words = ArrayList<String>()
        var at = 0
        while (true) {
            while (at < text.length && text[at].isWhitespace()) at++
            if (at >= text.length) return words
            val end = end(text, at)
            words += text.substring(at, end)
            at = end
        }
    }

    /** [word] with its quotes removed and its escapes taken (a word as BuildKit's lexer reads it). */
    fun unquote(word: String): String {
        val plain = StringBuilder()
        var quote: Char? = null
        var at = 0
        while (at < word.length) {
            val c = word[at++]
            when {
                quote == null && (c == DOUBLE || c == SINGLE) -> quote = c
                c == quote -> quote = null
                c == ESCAPE && quote != SINGLE && at < word.length -> plain.append(word[at++])
                else -> plain.append(c)
            }
        }
        return plain.toString()
    }

    /** The index just after the word that begins at [from]. */
    private fun end(text: String, from: Int): Int {
        var at = from
        var quote: Char? = null
        while (at < text.length && (quote != null || !text[at].isWhitespace())) {
            val c = text[at]
            quote = when {
                quote == null && (c == DOUBLE || c == SINGLE) -> c
                c == quote -> null
                else -> quote
            }
            at += if (c == ESCAPE && quote != SINGLE) 2 else 1
        }
        return minOf(at, text.length)
    }
}
