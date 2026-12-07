package ch.nokillswit.anubis.checks

/** A directive that opens a comment: its [kind] (null for the closer `eslint-enable`), its [marker] and the [rest] of the comment. */
internal class ScriptDirective(val kind: SuppressionKind?, val marker: String, val rest: String)

/** What the comments of one line of TypeScript or JavaScript say, read by hand and without lexing the file. */
internal object ScriptComments {
    private class Marker(val text: String, val kind: SuppressionKind?)

    /** In the order they are tried: a longer name before the name it starts with. */
    private val MARKERS = listOf(
        Marker("eslint-disable-next-line", SuppressionKind.ESLINT),
        Marker("eslint-disable-line", SuppressionKind.ESLINT),
        Marker("eslint-disable", SuppressionKind.ESLINT),
        Marker("@ts-expect-error", SuppressionKind.TS),
        Marker("@ts-ignore", SuppressionKind.TS),
        Marker("@ts-nocheck", SuppressionKind.TS),
        Marker("eslint-enable", null),
    )
    private val COMMENT_STARTS = listOf("//", "/*", "*", "{/*")

    /**
     * The directives that open a comment on [line], in order. At each `/` followed by `/` or `*`, further `/` and `*` and then
     * blanks are skipped and a marker must start there and end at the end of the line, a blank, `*` or `:`. The rest of a `//`
     * comment is the rest of the line (nothing after it is another comment); of a block comment, up to its closer or the line's end,
     * and the scan goes on after it. Every step consumes what it reads: linear in the line.
     */
    fun directivesIn(line: String): List<ScriptDirective> {
        val found = mutableListOf<ScriptDirective>()
        var at = 0
        while (at < line.length - 1) {
            at = if (line[at] == '/' && line[at + 1] in "/*") opening(line, at, found) else at + 1
        }
        return found
    }

    /** Reads the comment that opens at [at]; returns where the scan of the line goes on. */
    private fun opening(line: String, at: Int, found: MutableList<ScriptDirective>): Int {
        val start = textStart(line, at + 2)
        val marker = markerAt(line, start)
        return if (marker == null) {
            start
        } else {
            val after = start + marker.text.length
            val end = if (line[at + 1] == '*') line.indexOf("*/", after) else -1
            found += ScriptDirective(marker.kind, marker.text, line.substring(after, if (end < 0) line.length else end))
            if (end < 0) line.length else end + 2
        }
    }

    /** Past the `/` and `*` that follow an opener, then past blanks and tabs. */
    private fun textStart(line: String, from: Int): Int {
        var i = from
        while (i < line.length && line[i] in "/*") i++
        while (i < line.length && line[i] in " \t") i++
        return i
    }

    private fun markerAt(line: String, at: Int): Marker? =
        MARKERS.firstOrNull { line.startsWith(it.text, at) && endsWord(line, at + it.text.length) }

    private fun endsWord(line: String, end: Int): Boolean = end == line.length || line[end] in " \t*:"

    /** Whether [line] opens as a comment after its indentation (a line comment, a block opener, a star, or a brace and a block opener). */
    fun isCommentShaped(line: String): Boolean {
        var from = 0
        while (from < line.length && line[from] in " \t") from++
        return COMMENT_STARTS.any { line.startsWith(it, from) }
    }
}

/**
 * The suppressions of a TypeScript or JavaScript file: ESLint `eslint-disable`, `eslint-disable-line` and
 * `eslint-disable-next-line`, and TypeScript `@ts-expect-error`, `@ts-ignore` and `@ts-nocheck`, where a comment opens with the
 * directive ([ScriptComments.directivesIn]); the closer `eslint-enable` is never counted. The file is not lexed.
 *
 * A suppression says why when its own comment does (ESLint: `--` and text after it; TypeScript: any character beyond blanks,
 * `-` and `:`), or when the line directly above or below opens as a comment and holds no directive. One flag per line, computed
 * once, so a long run of directives is linear.
 *
 * Known errors, accepted: a string or template that holds `// eslint-disable…` counts; a directive on a later line of its
 * block comment is missed; a line of code that starts with `*` reads as a comment line.
 */
internal object ScriptSuppressions {
    fun find(text: String): List<Suppression> {
        val lines = text.split('\n').map { it.removeSuffix("\r") }
        val directives = lines.map { ScriptComments.directivesIn(it) }
        val prose = lines.indices.map { ScriptComments.isCommentShaped(lines[it]) && directives[it].isEmpty() }
        val found = mutableListOf<Suppression>()
        for (index in directives.indices) {
            val near = prose.at(index - 1) || prose.at(index + 1)
            directives[index].mapNotNullTo(found) { suppression(it, index + 1, near) }
        }
        return found
    }

    private fun List<Boolean>.at(index: Int): Boolean = index in indices && this[index]

    private fun suppression(directive: ScriptDirective, line: Int, near: Boolean): Suppression? = directive.kind?.let {
        Suppression(line, it, Suppression.shown(directive.marker + directive.rest), explains(it, directive.rest) || near)
    }

    private fun explains(kind: SuppressionKind, rest: String): Boolean = when (kind) {
        SuppressionKind.ESLINT -> rest.indexOf("--").let { it >= 0 && rest.substring(it + 2).isNotBlank() }
        else -> rest.any { it !in " \t-:" }
    }
}
