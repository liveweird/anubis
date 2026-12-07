package ch.nokillswit.anubis.checks

import java.nio.charset.StandardCharsets

/** A Markdown link or reference definition on [line]: [target] as written, [path] what is left once the scheme-less target is decoded. */
internal data class DocLink(val line: Int, val target: String, val path: String)

/**
 * A code span on [line] that is shaped like a path of the repo (`src/main/Foo.kt`, `docs/`, `Foo.kt:12-20`): its [text] as
 * written, its [segments] (`...` and `…` are one [Markdown.ELISION] segment, zero or more directories), whether it [claimsFile]
 * (it names `stem.ext`, so it can be broken) and the last line it points at, when it has a `:N` or `:N-M` ([lastLine]).
 */
internal data class DocSpan(val line: Int, val text: String, val segments: List<String>, val claimsFile: Boolean, val lastLine: Int?)

/**
 * What a document refers to: its code spans, then its links, each in the order of the text; and how many lines outside code
 * blocks and comments were too long to be scanned ([Markdown.MAX_LINE_CHARS]).
 */
internal data class DocRefs(val spans: List<DocSpan>, val links: List<DocLink>, val skippedLines: Int)

/** A Claude Code `@path` import on [line]: the [target] without the `@`. */
internal data class DocImport(val line: Int, val target: String)

/**
 * A hand-written line scanner for the references a Markdown document makes to the files of its repo (DESIGN.md M2-6a): no
 * parser, no dependency. Fenced code blocks and HTML comments are skipped; what is read is what resolves exactly: relative
 * links, path-shaped code spans, `path:line`, never anchors, bare file names or external URLs.
 *
 * The fences follow CommonMark: a fence is three or more backticks or tildes, indented by up to three spaces (or, under a list
 * item, by up to three spaces more than its content starts); a backtick fence's info string has no backtick; a fence is closed
 * by a line of the same character, at least as long, with nothing after it (indented by up to three spaces more than the
 * opener), and an unclosed one runs to the end. An HTML comment is `<!-- … -->`, outside a code span; one that starts a line
 * and is not closed runs on until `-->` (or the end). A line over [MAX_LINE_CHARS] characters is not scanned (and counted).
 * Code spans and links are found by linear scanners ([Inline]), never by a backtracking regex over a whole line: no line, however
 * pathological, takes longer than its length (the regexes left run on one span or one target, both bounded).
 */
internal object Markdown {
    const val ELISION = "…"

    /** The longest line scanned for links and spans: 64 KiB (the longest line of the family's own docs is about 36,000). */
    const val MAX_LINE_CHARS = 64 * 1024

    /** The longest code span read as a path: a path is shorter than this on every system. */
    private const val MAX_PATH_CHARS = 4096

    /** The most elisions in a code span read as a path: more is no path anyone writes. */
    const val MAX_ELISIONS = 4

    /** `[label]: target`, then an optional title in `"…"`, `'…'` or `(…)`, and nothing else. */
    private val REFERENCE_DEFINITION =
        Regex("^ {0,3}\\[(?!\\^)[^\\]]+\\]:\\s*<?(\\S+?)>?(?:\\s+(?:\"[^\"]*\"|'[^']*'|\\([^)]*\\)))?\\s*$")
    private const val SEGMENT = "(?:[A-Za-z0-9_.@+-]+|…)"

    /** Up to nine digits: a line number that fits an [Int]. */
    private val PATH = Regex("^(?:\\./)?($SEGMENT(?:/$SEGMENT)+/?|$SEGMENT/)(?::(?<from>\\d{1,9})(?:-(?<to>\\d{1,9}))?)?$")
    private val SCHEME = Regex("^[A-Za-z][A-Za-z0-9+.-]*:")
    private val FILE_NAME = Regex("^.+\\.[A-Za-z0-9]+$")

    /** The first token of a line that starts with `@`. */
    private val IMPORT = Regex("^@(\\S+)(?:\\s|$)")
    private val IMPORT_CHARS = Regex("[A-Za-z0-9_.~/@+-]+")
    private val DOC_EXTENSIONS = setOf("md", "mdx", "txt")
    private const val TRAILING_PUNCTUATION = ".,;:"
    private val PERCENT_RUN = Regex("(?:%[0-9A-Fa-f]{2})+")
    private const val HEX_DIGITS = 16
    private const val ESCAPE_LENGTH = 3

    /** The spans and the links of [text], outside fenced blocks and comments. */
    fun references(text: String): DocRefs {
        val spans = mutableListOf<DocSpan>()
        val links = mutableListOf<DocLink>()
        val scanned = Unfenced.of(text)
        for (line in scanned.lines) {
            val inline = Inline.of(line.text)
            spans += inline.codeSpans.mapNotNull { span(line.number, it.trim()) }
            val definition = REFERENCE_DEFINITION.find(inline.rest)?.let { it.groupValues[1] }
            val targets = Inline.linkTargets(inline.rest) + listOfNotNull(definition)
            links += targets.mapNotNull { link(line.number, it) }
        }
        return DocRefs(spans, links, scanned.skipped)
    }

    /**
     * The `@path` imports of [text], outside fenced blocks and comments, at the start of a line (Claude Code reads them
     * elsewhere too; this is the line-start form the family writes). The token is path characters, less one trailing `.`, `,`,
     * `;` or `:`; it needs a `/` or a document extension (`.md`, `.mdx`, `.txt`), so `@name.surname` is no import.
     */
    fun imports(text: String): List<DocImport> = Unfenced.of(text).lines.mapNotNull { line ->
        IMPORT.find(line.text)?.let { importTarget(it.groupValues[1]) }?.let { DocImport(line.number, it) }
    }

    private fun importTarget(token: String): String? {
        val target = if (token.last() in TRAILING_PUNCTUATION) token.dropLast(1) else token
        val extension = target.substringAfterLast('.', "").lowercase()
        return target.takeIf { IMPORT_CHARS.matches(it) && ("/" in it || extension in DOC_EXTENSIONS) }
    }

    private fun span(line: Int, text: String): DocSpan? = if (text.length > MAX_PATH_CHARS) null else pathSpan(line, text)

    private fun pathSpan(line: Int, text: String): DocSpan? {
        val match = PATH.matchEntire(text.replace("...", ELISION)) ?: return null
        val written = match.groupValues[1]
        val segments = written.split('/').filter { it.isNotEmpty() }
        val last = (match.groups["to"] ?: match.groups["from"])?.let { it.value.toInt() }
        val claimsFile = !written.endsWith("/") && FILE_NAME.matches(segments.last())
        val tooElided = segments.first() == ELISION || segments.count { it == ELISION } > MAX_ELISIONS
        return if (tooElided) null else DocSpan(line, text, segments, claimsFile, last)
    }

    /** A link to a file: not a scheme, an anchor or a `/route` (an absolute link whose last segment has no extension). */
    private fun link(line: Int, target: String): DocLink? {
        if (SCHEME.containsMatchIn(target) || target.startsWith("#") || target.startsWith("//")) return null
        val path = percentDecoded(target.substringBefore('#').substringBefore('?'))
        val route = path.startsWith("/") && !FILE_NAME.matches(path.substringAfterLast('/'))
        return if (path.isEmpty() || route) null else DocLink(line, target, path)
    }

    /** `%XX` runs as UTF-8 (a malformed run becomes U+FFFD); a `%` that is no escape and a `+` stay as they are. */
    private fun percentDecoded(path: String): String = PERCENT_RUN.replace(path) { run ->
        val escapes = run.value.chunked(ESCAPE_LENGTH)
        String(ByteArray(escapes.size) { escapes[it].substring(1).toInt(HEX_DIGITS).toByte() }, StandardCharsets.UTF_8)
    }
}
