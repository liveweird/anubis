package ch.nokillswit.anubis.checks

/** One instruction of a Dockerfile as the file has it once its continuations are joined, and the line it starts at (1-based). */
internal data class Instruction(val text: String, val line: Int)

/** A Dockerfile BuildKit would refuse to read, so that nothing in it can be taken for what it names: one line, the [reason]. */
internal class UnreadableDockerfile(val reason: String) : IllegalArgumentException(reason)

/**
 * A Dockerfile's text cut into instructions as BuildKit's parser cuts it (DESIGN.md M2-3b), never run:
 * - a leading U+FEFF is dropped, `\r\n` ends a line and a lone `\r` does not (it is whitespace, like any other);
 * - the parser directive `# escape=` (a backslash or a backtick) at the top of the file picks the continuation character; any other
 *   value is one BuildKit refuses, and so is the file unreadable;
 * - comment lines and blank lines are dropped, also inside a continuation; a line ending in the escape character (and spaces or
 *   tabs) joins the next one with nothing between;
 * - a `RUN`, `COPY` or `ADD` (after `ONBUILD`, and not in its JSON form) opens a heredoc for every word `<<WORD`, `<<-WORD`, with
 *   an optional file descriptor in front and the quotes of the word removed, outside quotes only (`RUN echo "a <<EOF b"` opens
 *   none); its body, up to a line that is the word (with its leading tabs dropped for `<<-`), is no instruction. A heredoc never
 *   closed is an [UnreadableDockerfile].
 * Linear in the text: no pattern here backtracks over more than one word.
 */
internal object DockerfileText {
    private const val BOM = "﻿"
    private const val BACKSLASH = '\\'
    private const val BACKTICK = '`'
    private const val ESCAPE_DIRECTIVE = "escape"
    private val DIRECTIVES = setOf(ESCAPE_DIRECTIVE, "syntax", "check")
    private val DIRECTIVE_KEY = Regex("[A-Za-z][A-Za-z0-9]*")
    private val HEREDOC = Regex("^[0-9]*<<(-?)([^<]*)$")
    private val HEREDOC_INSTRUCTIONS = setOf("RUN", "COPY", "ADD")

    private const val DASH = 1
    private const val WORD = 2

    private data class Heredoc(val name: String, val chomp: Boolean)

    fun instructions(source: String): List<Instruction> {
        val lines = source.removePrefix(BOM).replace("\r\n", "\n").split('\n')
        val escape = escapeToken(lines)
        val found = ArrayList<Instruction>()
        var at = 0
        while (at < lines.size) {
            if (isSkippable(lines[at])) {
                at++
                continue
            }
            val (text, next) = join(lines, at, escape)
            found += Instruction(text, at + 1)
            at = afterHeredocs(text, lines, next)
        }
        return found
    }

    private fun isSkippable(line: String): Boolean = line.isBlank() || line.trimStart().startsWith('#')

    /** The instruction that starts at line [from], with the index of the line after it. */
    private fun join(lines: List<String>, from: Int, escape: Char): Pair<String, Int> {
        val joined = StringBuilder()
        var at = from
        while (at < lines.size) {
            val line = lines[at++].trimEnd(' ', '\t')
            if (!line.endsWith(escape)) {
                joined.append(line)
                break
            }
            joined.append(line, 0, line.length - 1)
            // A comment or a blank line inside a continuation is dropped, as Docker drops it.
            while (at < lines.size && isSkippable(lines[at])) at++
        }
        return joined.toString().trim() to at
    }

    /** The continuation character: the `escape` directive among the directives at the top of the file, else a backslash. */
    private fun escapeToken(lines: List<String>): Char {
        var token = BACKSLASH
        var seen = false
        for (line in lines) {
            val (key, value) = directive(line) ?: break
            if (key == ESCAPE_DIRECTIVE) {
                // BuildKit refuses a file that gives the directive twice.
                if (seen) throw UnreadableDockerfile("the escape directive is given twice")
                seen = true
                token = when (value) {
                    BACKSLASH.toString() -> BACKSLASH
                    BACKTICK.toString() -> BACKTICK
                    else -> throw UnreadableDockerfile("the escape directive is neither a backslash nor a backtick")
                }
            }
        }
        return token
    }

    /** The key (in lower case) and the value of a parser directive line (`# escape=\``), or null for any other line. */
    private fun directive(line: String): Pair<String, String>? {
        val equals = line.indexOf('=')
        if (!line.startsWith('#') || equals < 0) return null
        val key = line.substring(1, equals).trim().lowercase()
        val value = line.substring(equals + 1).trim()
        return if (DIRECTIVE_KEY.matches(key) && key in DIRECTIVES && value.isNotEmpty()) key to value else null
    }

    /** The index of the line after the heredoc bodies [instruction] opens, starting at [from]. */
    private fun afterHeredocs(instruction: String, lines: List<String>, from: Int): Int =
        heredocs(instruction).fold(from) { at, heredoc -> afterBody(lines, at, heredoc) }

    private fun heredocs(instruction: String): List<Heredoc> {
        val all = ShellWords.split(instruction)
        val words = if (all.firstOrNull().equals("ONBUILD", ignoreCase = true)) all.drop(1) else all
        val opens = words.firstOrNull()?.uppercase() in HEREDOC_INSTRUCTIONS
        val json = words.getOrNull(1)?.startsWith('[') == true && instruction.endsWith(']')
        return if (opens && !json) words.drop(1).mapNotNull(::heredoc) else emptyList()
    }

    private fun heredoc(word: String): Heredoc? {
        val match = HEREDOC.matchEntire(word) ?: return null
        val name = ShellWords.unquote(match.groupValues[WORD])
        return if (name.isEmpty()) null else Heredoc(name, chomp = match.groupValues[DASH].isNotEmpty())
    }

    /** The index after the line from [from] on that closes [heredoc]; a heredoc nothing closes is [UnreadableDockerfile]. */
    private fun afterBody(lines: List<String>, from: Int, heredoc: Heredoc): Int {
        val closes = { line: String -> (if (heredoc.chomp) line.trimStart('\t') else line) == heredoc.name }
        val end = (from until lines.size).firstOrNull { closes(lines[it]) }
        return (end ?: throw UnreadableDockerfile("a heredoc is never closed")) + 1
    }
}
