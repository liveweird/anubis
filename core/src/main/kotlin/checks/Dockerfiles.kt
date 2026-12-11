package ch.nokillswit.anubis.checks

/** What one `FROM` of a Dockerfile names, when it is an image and not an earlier stage or `scratch`. */
internal sealed interface BaseImage {
    /** The line the `FROM` starts at. */
    val line: Int

    /** The image reference the `FROM` names, with the build arguments substituted (`node:24-alpine@sha256:...`). */
    data class Named(val reference: String, override val line: Int) : BaseImage

    /** A `FROM` that names an image the check cannot know: [written] as the file has it, and why. */
    data class Unknown(val written: String, val reason: String, override val line: Int) : BaseImage
}

/** A Dockerfile read: how many `FROM`s it has, and the images among them. A file with no `FROM` is no Dockerfile that builds. */
internal data class Dockerfile(val froms: Int, val bases: List<BaseImage>)

/**
 * A Dockerfile's base images (DESIGN.md M2-3b), read as text and never run: instruction names in any case, comment lines dropped,
 * `\` continuations joined, the bodies of heredocs (`RUN <<EOF`) skipped so that a line in one (`FROM users` in an SQL script) is
 * not an instruction. The `ARG`s before the first `FROM` are the defaults a `FROM` may use (`$X`, `${X}`, `${X:-default}`); an
 * argument with no default leaves the reference [BaseImage.Unknown], since the build argument that fills it is not in the file.
 * `--platform=` and the like are skipped; an earlier stage's name and `scratch` are no image.
 */
internal object Dockerfiles {
    private val WHITESPACE = Regex("\\s+")
    private val ARG_NAME = Regex("[A-Za-z_][A-Za-z0-9_]*")
    private val VARIABLE = Regex("\\$(?:\\{([A-Za-z_][A-Za-z0-9_]*)(?::?-([^}]*))?}|([A-Za-z_][A-Za-z0-9_]*))")

    /** Where [VARIABLE] captures a braced name, its default, and a bare name. */
    private const val BRACED = 1
    private const val DEFAULT = 2
    private const val BARE = 3

    /** A heredoc word of BuildKit: `<<EOF`, `<<-EOF`, `<<"EOF"`, `<<'EOF'`, with an optional file descriptor in front. */
    private val HEREDOC = Regex("^[0-9]*<<(-?)(?:\"([^\"]+)\"|'([^']+)'|([A-Za-z0-9_]+))$")
    private val HEREDOC_INSTRUCTIONS = setOf("RUN", "COPY", "ADD")

    private const val CONTINUATION = '\\'
    private const val STAGE_NAME_AT = 2
    private const val AS_AT = 1
    private const val HEREDOC_DASH = 1
    private const val HEREDOC_WORD_FIRST = 2

    /** One instruction as the file has it after its continuations are joined, and the line it starts at. */
    private data class Instruction(val text: String, val line: Int)

    fun parse(text: String): Dockerfile {
        val reader = Reader()
        instructions(text).forEach(reader::read)
        return Dockerfile(reader.froms, reader.bases)
    }

    /** The state of one file's reading: the build arguments declared before the first `FROM`, the stages named so far, the images. */
    private class Reader {
        private val args = HashMap<String, String?>()
        private val stages = HashSet<String>()
        val bases = mutableListOf<BaseImage>()
        var froms = 0
            private set

        fun read(instruction: Instruction) {
            val words = instruction.text.split(WHITESPACE)
            when (words.first().uppercase()) {
                "ARG" -> if (froms == 0) words.drop(1).forEach(::declare)
                "FROM" -> {
                    froms++
                    from(words.drop(1), instruction.line)?.let(bases::add)
                }
            }
        }

        /** `NAME=default` gives NAME a default, a bare `NAME` declares one with none (and keeps an earlier default). */
        private fun declare(word: String) {
            val name = word.substringBefore('=')
            if (!ARG_NAME.matches(name)) return
            if ('=' in word) args[name] = word.substringAfter('=').trim('"', '\'') else args.putIfAbsent(name, null)
        }

        /** The image a `FROM`'s words name; null for a stage reference, `scratch` or a `FROM` with no image. */
        private fun from(words: List<String>, line: Int): BaseImage? {
            val rest = words.filterNot { it.startsWith("--") }
            val written = rest.firstOrNull() ?: return null
            val alias = rest.getOrNull(STAGE_NAME_AT)?.takeIf { rest[AS_AT].equals("as", ignoreCase = true) }?.lowercase()
            val isStage = written.lowercase() in stages
            alias?.let(stages::add)
            return if (isStage || written == "scratch") null else base(written, line)
        }

        private fun base(written: String, line: Int): BaseImage {
            var reason: String? = null
            val resolved = VARIABLE.replace(written) { match ->
                val name = match.groupValues[BRACED].ifEmpty { match.groupValues[BARE] }
                val value = args[name]?.takeIf { it.isNotEmpty() } ?: match.groups[DEFAULT]?.value
                if (value == null && reason == null) reason = "the build argument $name has no default"
                value.orEmpty()
            }
            val failure = reason
            return when {
                failure != null -> BaseImage.Unknown(written, failure, line)
                '$' in resolved -> BaseImage.Unknown(written, "the reference is an expression", line)
                resolved.isEmpty() -> BaseImage.Unknown(written, "the reference is empty", line)
                else -> BaseImage.Named(resolved, line)
            }
        }
    }

    /** The instructions of [text]: comments and blank lines dropped, continuations joined, heredoc bodies skipped. */
    private fun instructions(text: String): List<Instruction> {
        val lines = text.lines()
        val found = mutableListOf<Instruction>()
        var at = 0
        while (at < lines.size) {
            if (isSkippable(lines[at])) {
                at++
                continue
            }
            val start = at
            val joined = StringBuilder()
            while (at < lines.size) {
                val line = lines[at++].trimEnd()
                if (!line.endsWith(CONTINUATION)) {
                    joined.append(line)
                    break
                }
                joined.append(line.dropLast(1)).append(' ')
                // A comment or a blank line inside a continuation is dropped, as Docker drops it.
                while (at < lines.size && isSkippable(lines[at])) at++
            }
            val instruction = joined.toString().trim()
            found += Instruction(instruction, start + 1)
            at = afterHeredocs(instruction, lines, at)
        }
        return found
    }

    private fun isSkippable(line: String): Boolean = line.isBlank() || line.trimStart().startsWith('#')

    /** The index of the line after the heredoc bodies [instruction] opens (a `RUN`, `COPY` or `ADD` only), starting at [from]. */
    private fun afterHeredocs(instruction: String, lines: List<String>, from: Int): Int {
        val words = instruction.split(WHITESPACE)
        if (words.first().uppercase() !in HEREDOC_INSTRUCTIONS) return from
        val heredocs = words.drop(1).mapNotNull(HEREDOC::matchEntire)
        return heredocs.fold(from) { at, heredoc ->
            val delimiter = heredoc.groupValues.drop(HEREDOC_WORD_FIRST).first { it.isNotEmpty() }
            afterBody(lines, at, delimiter, dash = heredoc.groupValues[HEREDOC_DASH].isNotEmpty())
        }
    }

    /** The index after the line from [from] on that is [delimiter] (with its leading tabs dropped for a `<<-` heredoc). */
    private fun afterBody(lines: List<String>, from: Int, delimiter: String, dash: Boolean): Int {
        val closes = { line: String -> line.trimEnd('\r').let { if (dash) it.trimStart('\t') else it } == delimiter }
        val end = (from until lines.size).firstOrNull { closes(lines[it]) }
        return if (end == null) lines.size else end + 1
    }
}
