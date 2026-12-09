package ch.nokillswit.anubis.checks

/**
 * The anchors a Markdown document offers a link `file.md#fragment` (DESIGN.md M2-6c), the way GitHub makes them: the slug of each
 * heading (github-slugger's rule: lower case, then only letters, marks, digits, `_`, `-` and spaces are kept, and a space becomes
 * `-`), the first heading with a slug keeping it and each later one getting `-1`, `-2`, … (a slug already taken is skipped), and the
 * values of the `id=` and `name=` attributes of the HTML tags the document writes.
 *
 * The match is lenient, on purpose: a false break costs more than a missed one. The fragment is percent-decoded and lower-cased, and
 * `_` is ignored on both sides (`_emphasis_` and `snake_case` read the same in the heading's text as in the rendered page), so the
 * numbering of repeats counts slugs without their `_`. A heading is an ATX line (`## Text`, closing `#`s dropped) or a setext one (a
 * paragraph line over `===` or `---`; only its last line is read); its text is read without images, the target of a link (`[text](url)`,
 * `[text][ref]`), HTML tags and entities. Lines in fenced blocks and comments are not read ([Unfenced]); nothing here backtracks.
 */
internal class DocAnchors private constructor(private val known: Set<String>) {
    /** Whether [fragment], as written after the `#` of a link, names an anchor of the document. */
    fun has(fragment: String): Boolean = normal(PathText.percentDecoded(fragment)) in known

    companion object {
        private val KEPT = setOf(
            Character.UPPERCASE_LETTER, Character.LOWERCASE_LETTER, Character.TITLECASE_LETTER, Character.MODIFIER_LETTER,
            Character.OTHER_LETTER, Character.NON_SPACING_MARK, Character.COMBINING_SPACING_MARK, Character.ENCLOSING_MARK,
            Character.DECIMAL_DIGIT_NUMBER, Character.LETTER_NUMBER, Character.OTHER_NUMBER, Character.CONNECTOR_PUNCTUATION,
        ).map { it.toInt() }.toSet()

        private val ATTRIBUTES = listOf("id=", "name=")

        /** The anchors of a document whose lines outside fences and comments are [lines]. */
        fun of(lines: List<Line>): DocAnchors {
            val known = HashSet<String>()
            val taken = HashMap<String, Int>()
            Headings.of(lines).forEach { known += unique(normal(slug(plain(it))), taken) }
            lines.filter { '<' in it.text }.forEach { known += attributes(Inline.of(it.text).rest) }
            return DocAnchors(known)
        }

        /** [text] the way anchors are compared: lower case, without `_`. */
        private fun normal(text: String): String = text.lowercase().replace("_", "")

        /** The slug of a heading's [text] on GitHub. */
        fun slug(text: String): String {
            val slug = StringBuilder()
            text.lowercase().codePoints().forEach { code ->
                when {
                    code == ' '.code -> slug.append('-')
                    code == '-'.code || Character.getType(code) in KEPT -> slug.appendCodePoint(code)
                }
            }
            return slug.toString()
        }

        /** [base], or `base-1`, `base-2`, … when it is [taken] (counts per slug): the first free one, which is then taken too. */
        private fun unique(base: String, taken: MutableMap<String, Int>): String {
            var slug = base
            while (slug in taken) {
                val next = taken.getValue(base) + 1
                taken[base] = next
                slug = "$base-$next"
            }
            taken[slug] = 0
            return slug
        }

        /** The text a reader sees of a heading's source: no images, link targets, tags or entities (see [DocAnchors]). */
        fun plain(heading: String): String = HeadingText(heading).read()

        /** The values of the `id` and `name` attributes of the tags of [text], normalised. */
        private fun attributes(text: String): Set<String> {
            val values = HashSet<String>()
            var open = text.indexOf('<')
            while (open >= 0) {
                val isTag = text.getOrNull(open + 1)?.isLetter() ?: false
                val close = if (isTag) text.indexOf('>', open + 1) else -1
                if (isTag && close < 0) break
                if (isTag) ATTRIBUTES.forEach { values += valuesOf(text.substring(open + 1, close), it) }
                open = text.indexOf('<', if (isTag) close + 1 else open + 1)
            }
            return values
        }

        /** The quoted values of the attribute [key] (`id=`) in the tag text [tag]; only where a space comes before it. */
        private fun valuesOf(tag: String, key: String): List<String> {
            val values = mutableListOf<String>()
            var at = tag.indexOf(key)
            while (at >= 0) {
                if (at > 0 && tag[at - 1].isWhitespace()) quoted(tag, at + key.length)?.let { values += normal(it) }
                at = tag.indexOf(key, at + 1)
            }
            return values
        }

        private fun quoted(tag: String, from: Int): String? {
            val quote = tag.getOrNull(from)
            val close = if (quote == '"' || quote == '\'') tag.indexOf(quote, from + 1) else -1
            return if (close < 0) null else tag.substring(from + 1, close)
        }
    }
}

/**
 * A heading's source read as the text of the rendered heading: an image is dropped, a link keeps its text only (the `(target)` or
 * `[label]` after the `]` goes), a tag (`<code>`, `</a>`) and an entity (`&amp;`) are dropped. Each "find the end" looks only as far
 * as the last such character of the text, so a line of `](` or `<` cannot make it quadratic.
 */
private class HeadingText(private val text: String) {
    private val out = StringBuilder()
    private var at = 0
    private val lastParenthesis = text.lastIndexOf(')')
    private val lastBracket = text.lastIndexOf(']')
    private val lastAngle = text.lastIndexOf('>')

    fun read(): String {
        while (at < text.length) {
            val next = when (text[at]) {
                '!' -> afterImage()
                ']' -> afterBracket(at)
                '<' -> afterTag()
                '&' -> afterEntity()
                else -> null
            }
            if (next == null) out.append(text[at++]) else at = next
        }
        return out.toString()
    }

    /** Where the image that starts at [at] ends, or null when it is no image. */
    private fun afterImage(): Int? {
        val close = if (text.startsWith("![", at)) indexOfClose(']', at + 2, lastBracket) else -1
        return if (close < 0) null else afterBracket(close)
    }

    /** Where the destination of the link whose text ends at the `]` at [close] ends: `(…)` or `[…]`, else the `]` alone. */
    private fun afterBracket(close: Int): Int {
        val end = when (text.getOrNull(close + 1)) {
            '(' -> indexOfClose(')', close + 2, lastParenthesis)
            '[' -> indexOfClose(']', close + 2, lastBracket)
            else -> -1
        }
        return (if (end < 0) close else end) + 1
    }

    /** Where a tag that starts at [at] ends: a `<` and a letter or `/`, up to the next `>`; null when it is no tag. */
    private fun afterTag(): Int? {
        val starts = text.getOrNull(at + 1)?.let { it.isLetter() || it == '/' } ?: false
        val close = if (starts) indexOfClose('>', at + 1, lastAngle) else -1
        return if (close < 0) null else close + 1
    }

    /** Where an entity (`&amp;`, `&#38;`) that starts at [at] ends; null when it is none. */
    private fun afterEntity(): Int? {
        val limit = minOf(text.length, at + MAX_ENTITY)
        val end = (at + 1 until limit).firstOrNull { !text[it].isLetterOrDigit() && text[it] != '#' }
        return if (end != null && end > at + 1 && text[end] == ';') end + 1 else null
    }

    /** The index of the first [close] from [from], looking only when one can come at or before [last]; -1 when there is none. */
    private fun indexOfClose(close: Char, from: Int, last: Int): Int = if (from > last) -1 else text.indexOf(close, from)

    private companion object {
        const val MAX_ENTITY = 12
    }
}

/** The headings of a document, as the text after their markers, in order (ATX lines and setext paragraphs). */
internal object Headings {
    private const val MAX_LEVEL = 6
    private const val MAX_INDENT = 3
    private const val CODE_INDENT = 4

    /** The text of each heading among [lines] (a document's lines outside fences and comments). */
    fun of(lines: List<Line>): List<String> {
        val found = mutableListOf<String>()
        var previous: Line? = null
        for (line in lines) {
            val atx = atx(line.text)
            val under = underline(line.text)
            val paragraph = previous?.takeIf { under && it.number == line.number - 1 }
            when {
                atx != null -> found += atx
                paragraph != null -> found += paragraph.text.trim()
            }
            previous = line.takeIf { atx == null && !under && isParagraph(it.text) }
        }
        return found
    }

    /** The content of an ATX heading line (up to three spaces, one to six `#`, a space or the end), without a closing run of `#`. */
    private fun atx(text: String): String? {
        val start = text.indexOfFirst { it != ' ' }
        if (start !in 0..MAX_INDENT) return null
        var end = start
        while (end < text.length && text[end] == '#') end++
        val marked = end - start in 1..MAX_LEVEL && (end == text.length || text[end] == ' ' || text[end] == '\t')
        return if (marked) withoutClosing(text.substring(end).trim()) else null
    }

    private fun withoutClosing(content: String): String {
        val kept = content.trimEnd('#')
        val closed = kept.length < content.length && (kept.isEmpty() || kept.last().isWhitespace())
        return if (closed) kept.trim() else content
    }

    /** Whether [text] is a setext underline: up to three spaces, then only `=`, or only `-`, then blanks. */
    private fun underline(text: String): Boolean {
        val body = text.trimEnd(' ', '\t')
        val start = body.indexOfFirst { it != ' ' }
        val rest = if (start in 0..MAX_INDENT) body.substring(start) else ""
        return rest.isNotEmpty() && (rest.all { it == '=' } || rest.all { it == '-' })
    }

    /** Whether [text] can be the line a setext underline underlines: not blank, not code, not a list item, a quote or a table row. */
    private fun isParagraph(text: String): Boolean {
        val body = text.trimStart(' ', '\t')
        val code = text.takeWhile { it == ' ' }.length >= CODE_INDENT || text.startsWith("\t")
        return body.isNotEmpty() && !code && body[0] !in LEADERS && !isOrderedItem(body)
    }

    private val LEADERS = setOf('-', '*', '+', '>', '|')
    private val ORDERED_MARKS = setOf('.', ')')

    /** Whether [body] starts with digits and then `.` or `)`: an ordered list item. */
    private fun isOrderedItem(body: String): Boolean {
        val digits = body.takeWhile { it.isDigit() }.length
        return digits > 0 && body.getOrNull(digits) in ORDERED_MARKS
    }
}
