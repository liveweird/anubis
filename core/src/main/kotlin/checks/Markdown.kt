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

/** What a document refers to: its code spans, then its links, each in the order of the text. */
internal data class DocRefs(val spans: List<DocSpan>, val links: List<DocLink>)

/** A Claude Code `@path` import on [line]: the [target] without the `@`. */
internal data class DocImport(val line: Int, val target: String)

/**
 * A hand-written line scanner for the references a Markdown document makes to the files of its repo (DESIGN.md M2-6a): no
 * parser, no dependency. Fenced code blocks (``` and ~~~, an unclosed one runs to the end) are skipped; what is read is what
 * resolves exactly: relative links, path-shaped code spans, `path:line`, never anchors, bare file names or external URLs.
 */
internal object Markdown {
    const val ELISION = "…"

    private val FENCE = Regex("^ {0,3}(`{3,}|~{3,})")
    private val SPAN = Regex("(`+)(.+?)\\1", RegexOption.DOT_MATCHES_ALL)

    /** `[text](target "title")` and `![alt](target)`; the text may nest one level of brackets (unrolled: no deep recursion). */
    private val LINK = Regex(
        "!?\\[[^\\]\\[]*(?:\\[[^\\]]*\\][^\\]\\[]*)*\\]\\(\\s*<?([^)\\s>]+)>?(?:\\s+(?:\"[^\"]*\"|'[^']*'))?\\s*\\)",
    )
    private val REFERENCE_DEFINITION = Regex("^ {0,3}\\[(?!\\^)[^\\]]+\\]:\\s*<?(\\S+?)>?(?:\\s+.*)?$")
    private const val SEGMENT = "(?:[A-Za-z0-9_.@+-]+|…)"

    /** Up to nine digits: a line number that fits an [Int]. */
    private val PATH = Regex("^(?:\\./)?($SEGMENT(?:/$SEGMENT)+/?|$SEGMENT/)(?::(?<from>\\d{1,9})(?:-(?<to>\\d{1,9}))?)?$")
    private val SCHEME = Regex("^[A-Za-z][A-Za-z0-9+.-]*:")
    private val FILE_NAME = Regex("^.+\\.[A-Za-z0-9]+$")
    /** A token of path characters with a `/` or a `.` in it (the lookahead), alone up to the next whitespace. */
    private val IMPORT = Regex("^@((?=\\S*[/.])[A-Za-z0-9_.~/@+-]+)(?:\\s|$)")
    private val PERCENT_RUN = Regex("(?:%[0-9A-Fa-f]{2})+")
    private const val HEX_DIGITS = 16
    private const val ESCAPE_LENGTH = 3

    /** A line of the text outside any fenced block, with its 1-based number. */
    private data class Line(val number: Int, val text: String)

    /** The spans and the links of [text], outside fenced blocks. */
    fun references(text: String): DocRefs {
        val spans = mutableListOf<DocSpan>()
        val links = mutableListOf<DocLink>()
        for (line in unfenced(text)) {
            spans += SPAN.findAll(line.text).mapNotNull { span(line.number, it.groupValues[2].trim()) }
            val rest = SPAN.replace(line.text, "")
            val definition = REFERENCE_DEFINITION.find(rest)?.let { it.groupValues[1] }
            val targets = LINK.findAll(rest).map { it.groupValues[1] } + listOfNotNull(definition)
            links += targets.mapNotNull { link(line.number, it) }
        }
        return DocRefs(spans, links)
    }

    /** The `@path` imports of [text], outside fenced blocks: a token of path characters with a `/` or a `.` in it. */
    fun imports(text: String): List<DocImport> = unfenced(text).mapNotNull { line ->
        IMPORT.find(line.text)?.let { DocImport(line.number, it.groupValues[1]) }
    }

    private fun span(line: Int, text: String): DocSpan? {
        val match = PATH.matchEntire(text.replace("...", ELISION)) ?: return null
        val written = match.groupValues[1]
        val segments = written.split('/').filter { it.isNotEmpty() }
        val last = (match.groups["to"] ?: match.groups["from"])?.let { it.value.toInt() }
        val claimsFile = !written.endsWith("/") && FILE_NAME.matches(segments.last())
        return if (segments.first() == ELISION) null else DocSpan(line, text, segments, claimsFile, last)
    }

    private fun link(line: Int, target: String): DocLink? {
        if (SCHEME.containsMatchIn(target) || target.startsWith("#") || target.startsWith("//")) return null
        val path = percentDecoded(target.substringBefore('#').substringBefore('?'))
        return if (path.isEmpty()) null else DocLink(line, target, path)
    }

    /** `%XX` runs as UTF-8 (a malformed run becomes U+FFFD); a `%` that is no escape and a `+` stay as they are. */
    private fun percentDecoded(path: String): String = PERCENT_RUN.replace(path) { run ->
        val escapes = run.value.chunked(ESCAPE_LENGTH)
        String(ByteArray(escapes.size) { escapes[it].substring(1).toInt(HEX_DIGITS).toByte() }, StandardCharsets.UTF_8)
    }

    private fun unfenced(text: String): List<Line> {
        var fence: Char? = null
        val kept = mutableListOf<Line>()
        text.split('\n').forEachIndexed { index, raw ->
            val line = raw.trimEnd('\r')
            val marker = FENCE.find(line)?.let { it.groupValues[1].first() }
            when {
                marker == null -> if (fence == null) kept += Line(index + 1, line)
                fence == null -> fence = marker
                fence == marker -> fence = null
            }
        }
        return kept
    }
}
