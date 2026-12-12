package ch.nokillswit.anubis.checks

import com.charleskorn.kaml.AnchorsAndAliases
import com.charleskorn.kaml.Yaml
import com.charleskorn.kaml.YamlConfiguration
import com.charleskorn.kaml.YamlMap
import com.charleskorn.kaml.YamlNode
import com.charleskorn.kaml.YamlNull
import com.charleskorn.kaml.YamlScalar
import com.charleskorn.kaml.YamlTaggedNode

/** The image [base] one service of a compose file runs; [service] is the service's name. */
internal data class ComposeImage(val service: String, val base: BaseImage)

/**
 * A compose file read: the images its services run ([BaseImage.Named] for one it can name, [BaseImage.Unknown] for one it cannot),
 * the names of the services that [builders] build their image or take it from another service (they are not measured, and nor is a
 * service of that name in another file of the directory), or the [problem] that kept it from being read, with no image at all:
 * nothing in a file that does not parse can be told from what it is not.
 */
internal data class ComposeFile(
    val images: List<ComposeImage>,
    val builders: Set<String> = emptySet(),
    val problem: String? = null,
) {
    /** The images alone, in the order of the file. */
    val bases: List<BaseImage> get() = images.map { it.base }
}

/**
 * The images a compose file's services run (DESIGN.md M2-3b, `compose-image-gap`): the `image:` of every entry of `services:`, read
 * as YAML, never run. A service with a `build:` names the image it BUILDS (a tag of its own), so it is not measured, whether or
 * not it has an `image:` too, and a service with an `extends:` takes its image or its build from another service (or file), so it
 * is not measured either; both are [ComposeFile.builders], which the check also uses to skip a service of the same name in an
 * override file of the same directory. A service with no `image:` is skipped. Compose's merge tags are read: a node tagged
 * `!override` is the node, one tagged `!reset` is nothing (`build: !reset null` is NO build, so the service's image is measured);
 * any other tag, and a YAML directive, refuses the file ([YamlGuard]). `include` and `profiles` are not followed, nor is a `.env` or
 * the environment read: every variable is unset here. The value is substituted as compose does ([Substitution.COMPOSE]: `$VAR`,
 * `${VAR}`, `${VAR:-d}`, `${VAR-d}`, `${VAR:?e}`, `${VAR?e}`, `$$`): a variable with a default takes it (an empty one too:
 * `${REGISTRY:-}postgres:16` is `postgres:16`), one without leaves the image unknown. An image that is not text, is empty, holds
 * white space (after the substitution) or is over 1 KiB is unknown too, the last unread. A file of several documents (`---` between
 * them) is a problem: kaml reads exactly one (a known limit).
 *
 * Bounded: the text goes through [YamlGuard] first, one pass over the events of kaml's own parser that refuses a file with a
 * directive, a tag, a line over 64 KiB, more than 20 anchors and aliases, more than 32 levels of nesting, a map of over 1,000
 * entries, a tree estimated over 64 MiB (what the nodes written and the nodes the aliases and merges copy come to) or maps that
 * cost too much to build (their entries squared, a copy paying again), so what kaml builds is at most what the caller's byte bound
 * (64 KiB) and these limits allow: [ComposeFilesTest] measures the worst shapes that pass, in time and heap. Whatever else the
 * parser or its engine throws (an invalid character, an unknown YAML version, a quoted scalar cut by the end of a flow collection)
 * is the same problem, never a crash; so is a stack overflow, should a build ever lift the nesting limit. A file that
 * is not YAML, or whose top level is not a mapping, or whose `services` is not one, is a [ComposeFile.problem].
 */
internal object ComposeFiles {
    /** The most aliases kaml may resolve in a compose file: [YamlGuard] allows fewer, so this is a second wall, not the first. */
    private const val MAX_ALIASES = 20u

    private val yaml = Yaml(configuration = YamlConfiguration(anchorsAndAliases = AnchorsAndAliases.Permitted(maxAliasCount = MAX_ALIASES)))

    private const val RESET = "!reset"
    private const val NOT_YAML = "it is not valid YAML"
    private const val TOO_DEEP = "it is nested too deeply to read"
    private const val NOT_TEXT = "(not text)"

    private val NO_IMAGES = ComposeFile(emptyList())

    /** The compose file in [text]; its problem, and no image, when it cannot be read. */
    fun parse(text: String): ComposeFile = parse(text, yaml::parseToYamlNode)

    /** [parse] with the parser as an argument, so a test can make it throw what a parser may. */
    fun parse(text: String, parser: (String) -> YamlNode): ComposeFile {
        YamlGuard.refusal(text)?.let { return problem(it) }
        return try {
            read(parser(text))
        } catch (ignored: Exception) {
            // kaml's own exceptions, and the engine's (a reader exception for a character no YAML has, a version exception for
            // `%YAML 2.0`, an engine exception for a quoted scalar cut short): one problem, whatever the parser calls it.
            problem(NOT_YAML)
        } catch (ignored: StackOverflowError) {
            // The parser recurses once per level of nesting; the guard's limit is far under what overflows it.
            problem(TOO_DEEP)
        }
    }

    private fun read(root: YamlNode): ComposeFile = when (root) {
        !is YamlMap -> problem("its top level is not a mapping")
        else -> when (val services = root.member("services")) {
            null, is YamlNull -> NO_IMAGES
            is YamlMap -> services(services)
            else -> problem("its services are not a mapping")
        }
    }

    private fun problem(reason: String) = ComposeFile(emptyList(), problem = reason)

    private fun services(services: YamlMap): ComposeFile {
        val images = mutableListOf<ComposeImage>()
        val builders = mutableSetOf<String>()
        services.entries.forEach { (name, node) ->
            val service = untagged(node) as? YamlMap ?: return@forEach
            val image = service.member("image")
            when {
                service.member("build") != null || service.member("extends") != null -> builders += name.content
                image != null -> images += ComposeImage(name.content, reference(image))
            }
        }
        return ComposeFile(images, builders)
    }

    private fun reference(node: YamlNode): BaseImage {
        val line = node.location.line
        val written = (node as? YamlScalar)?.content
        return when {
            written == null -> BaseImage.Unknown(NOT_TEXT, "the image is not text", line)
            written.isBlank() -> BaseImage.Unknown("\"${written.take(BuildArgs.MAX_WORD)}\"", "the image is empty", line)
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

    /** What compose's merge tags make of [node]: the node itself under `!override` (or none), nothing under `!reset`. */
    private fun untagged(node: YamlNode): YamlNode? = when {
        node !is YamlTaggedNode -> node
        node.tag == RESET -> null
        else -> node.innerNode
    }

    private fun YamlMap.member(name: String): YamlNode? = entries.entries.firstOrNull { it.key.content == name }?.let { untagged(it.value) }
}
