package ch.nokillswit.anubis.checks

import com.charleskorn.kaml.AnchorsAndAliases
import com.charleskorn.kaml.Yaml
import com.charleskorn.kaml.YamlConfiguration
import com.charleskorn.kaml.YamlException
import com.charleskorn.kaml.YamlMap
import com.charleskorn.kaml.YamlNode
import com.charleskorn.kaml.YamlNull
import com.charleskorn.kaml.YamlScalar

/**
 * A compose file read: the images its services run ([BaseImage.Named] for one it can name, [BaseImage.Unknown] for one it cannot),
 * or the [problem] that kept it from being read, with no image at all: nothing in a file that does not parse can be told from
 * what it is not.
 */
internal data class ComposeFile(val images: List<BaseImage>, val problem: String? = null)

/**
 * The images a compose file's services run (DESIGN.md M2-3b, `compose-image-gap`): the `image:` of every entry of `services:`, read
 * as YAML, never run. A service with a `build:` names the image it BUILDS (a tag of its own), so it is not measured, whether or
 * not it has an `image:` too; a service with no `image:` is skipped. `extends`, `include` and `profiles` are not followed (a file
 * that only includes others names no image), nor is a `.env` or the environment read: every variable is unset here. The value is
 * substituted as compose does ([Substitution.COMPOSE]: `$VAR`, `${VAR}`, `${VAR:-d}`, `${VAR-d}`, `${VAR:?e}`, `${VAR?e}`, `$$`): a
 * variable with a default takes it, one without leaves the image unknown. An image that is not text, is empty, holds white space
 * (after the substitution) or is over 1 KiB is unknown too, the last unread.
 *
 * Bounded: YAML aliases are at most [MAX_ALIASES] (kaml copies the node an alias names, so a repo's own text cannot make this
 * read build a large tree: "billion laughs" in a smaller form), the caller has refused a file over its byte bound, and a nesting
 * so deep that the parser's stack overflows is a problem too, not a crash. A file that is not YAML, or whose top level is not a
 * mapping, or whose `services` is not one, is a [ComposeFile.problem].
 */
internal object ComposeFiles {
    /** The most aliases a compose file may have here (kaml's own limit is 100). */
    private const val MAX_ALIASES = 20u

    private val yaml = Yaml(configuration = YamlConfiguration(anchorsAndAliases = AnchorsAndAliases.Permitted(maxAliasCount = MAX_ALIASES)))

    private val NO_IMAGES = ComposeFile(emptyList())

    fun parse(text: String): ComposeFile = try {
        read(yaml.parseToYamlNode(text))
    } catch (ignored: YamlException) {
        problem("it is not valid YAML, or has more than $MAX_ALIASES aliases")
    } catch (ignored: StackOverflowError) {
        // The parser recurses once per level of nesting, so `[[[[…` in a file within its byte bound is as deep as the file is long.
        problem("it is nested too deeply to read")
    }

    private fun read(root: YamlNode): ComposeFile = when (root) {
        !is YamlMap -> problem("its top level is not a mapping")
        else -> when (val services = root.member("services")) {
            null, is YamlNull -> NO_IMAGES
            is YamlMap -> ComposeFile(services.entries.values.filterIsInstance<YamlMap>().mapNotNull(::image))
            else -> problem("its services are not a mapping")
        }
    }

    private fun problem(reason: String) = ComposeFile(emptyList(), reason)

    /** The image a service runs; null for a service that builds its own or names none. */
    private fun image(service: YamlMap): BaseImage? {
        val members = service.entries.mapKeys { it.key.content }
        val node = members["image"]
        return if ("build" in members || node == null) null else reference(node)
    }

    private fun reference(node: YamlNode): BaseImage {
        val line = node.location.line
        val written = (node as? YamlScalar)?.content
        return when {
            written == null -> BaseImage.Unknown("", "the image is not text", line)
            written.isBlank() -> BaseImage.Unknown(written.take(BuildArgs.MAX_WORD), "the image is empty", line)
            else -> BuildArgs(Substitution.COMPOSE).reference(written, line).let { base ->
                if (base is BaseImage.Named && base.reference.any(::isOdd)) {
                    BaseImage.Unknown(written, "the image holds white space", line)
                } else {
                    base
                }
            }
        }
    }

    /** A character no image name has: white space (a trailing blank, a block scalar's line break) or a control character. */
    private fun isOdd(c: Char) = c.isWhitespace() || c.isISOControl()

    private fun YamlMap.member(name: String): YamlNode? = entries.entries.firstOrNull { it.key.content == name }?.value
}
