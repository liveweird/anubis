package ch.nokillswit.anubis.checks

/** What one `FROM` of a Dockerfile (or one `image:` of a compose file) names, when it is an image and not an earlier stage or `scratch`. */
internal sealed interface BaseImage {
    /** The line the `FROM` (or the `image:`) starts at. */
    val line: Int

    /** The image reference the `FROM` names, with the build arguments substituted (`node:24-alpine@sha256:...`). */
    data class Named(val reference: String, override val line: Int) : BaseImage

    /** A `FROM` that names an image the check cannot know: [written] as the file has it (cut at 1 KiB), and why. */
    data class Unknown(val written: String, val reason: String, override val line: Int) : BaseImage
}

/**
 * The image [written] names (at [line]) once its variables are substituted: [BaseImage.Named], or [BaseImage.Unknown] with the
 * reason when it is over [BuildArgs.MAX_WORD], needs a value nothing gives, is empty or (for a Dockerfile) partly empty, or is still an
 * expression.
 */
internal fun BuildArgs.reference(written: String, line: Int): BaseImage {
    val unknown = { reason: String -> BaseImage.Unknown(written.take(BuildArgs.MAX_WORD), reason, line) }
    if (written.length > BuildArgs.MAX_WORD) return unknown(BuildArgs.OVER_BOUND)
    return when (val expansion = expand(written)) {
        is Expansion.Refused -> unknown(expansion.reason)
        is Expansion.Text -> when {
            '$' in expansion.text -> unknown("the reference is an expression")
            expansion.emptied && (substitution.refusesPartial || expansion.text.isEmpty()) -> unknown("the reference is empty or partial")
            else -> BaseImage.Named(expansion.text, line)
        }
    }
}

/**
 * A Dockerfile read: how many `FROM`s it has, and the images among them. A file with no `FROM` is no Dockerfile that builds, and
 * one BuildKit would refuse to read has a [problem] and no images at all, since nothing in it can be told from what it is not.
 */
internal data class Dockerfile(val froms: Int, val bases: List<BaseImage>, val problem: String? = null)

/**
 * A Dockerfile's base images (DESIGN.md M2-3b), read as text and never run, the way BuildKit reads it ([DockerfileText]: its lines,
 * continuations, directives and heredocs). The `ARG`s before the first `FROM` are the defaults a `FROM` may use ([BuildArgs]); a
 * name that is a stage, or `scratch`, is told AFTER the substitution (`FROM build_${TARGET}`, `ARG BASE=scratch` / `FROM $BASE`),
 * as BuildKit does. An argument with no default leaves the reference [BaseImage.Unknown], since the build argument that fills it
 * is not in the file, as does an empty or partly empty reference, a word over 1 KiB and a reference that is still an expression.
 * `--platform=` and the like are skipped.
 */
internal object Dockerfiles {
    private val WHITESPACE = Regex("\\s+")
    private const val STAGE_NAME_AT = 2
    private const val AS_AT = 1
    private const val SCRATCH = "scratch"

    fun parse(text: String): Dockerfile {
        val reader = Reader()
        return try {
            DockerfileText.instructions(text).forEach(reader::read)
            Dockerfile(reader.froms, reader.bases)
        } catch (e: UnreadableDockerfile) {
            Dockerfile(0, emptyList(), e.reason)
        }
    }

    /** The state of one file's reading: the build arguments declared before the first `FROM`, the stages named so far, the images. */
    private class Reader {
        private val args = BuildArgs()
        private val stages = HashSet<String>()
        val bases = mutableListOf<BaseImage>()
        var froms = 0
            private set

        fun read(instruction: Instruction) {
            val words = instruction.text.split(WHITESPACE)
            when (words.first().uppercase()) {
                "ARG" -> if (froms == 0) words.drop(1).forEach(args::declare)
                "FROM" -> {
                    froms++
                    from(words.drop(1), instruction.line)?.let(bases::add)
                }
            }
        }

        /** The image a `FROM`'s words name; null for a stage reference, `scratch` or a `FROM` with no image. */
        private fun from(words: List<String>, line: Int): BaseImage? {
            val rest = words.filterNot { it.startsWith("--") }
            val written = rest.firstOrNull() ?: return null
            val alias = rest.getOrNull(STAGE_NAME_AT)?.takeIf { rest[AS_AT].equals("as", ignoreCase = true) }?.lowercase()
            val base = args.reference(written, line)
            alias?.let(stages::add)
            return base.takeUnless { it is BaseImage.Named && (it.reference == SCRATCH || it.reference.lowercase() in stages) }
        }
    }
}
