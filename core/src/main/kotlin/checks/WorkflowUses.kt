package ch.nokillswit.anubis.checks

import ch.nokillswit.anubis.registry.MavenVersion
import com.charleskorn.kaml.AnchorsAndAliases
import com.charleskorn.kaml.Yaml
import com.charleskorn.kaml.YamlConfiguration
import com.charleskorn.kaml.YamlList
import com.charleskorn.kaml.YamlMap
import com.charleskorn.kaml.YamlNode
import com.charleskorn.kaml.YamlScalar

/** What a `uses:` reference of a workflow points at, when it is not a file of the repo itself. */
internal sealed interface Target {
    /** Not a GitHub release this check can look up: a Docker image, a branch, an expression, a SHA with no version comment. */
    data class Unplaced(val reason: String) : Target

    /** The action in repository `owner/name`, pinned at [pin]. */
    data class Action(val owner: String, val name: String, val pin: Pin) : Target
}

/** One `uses:` of a workflow: its [value] as written, the trailing [comment] on its line (null: none), and where it is. */
internal data class Use(val value: String, val comment: String?, val path: String, val line: Int) {
    /** What the reference points at (see [WorkflowUses.target]); null for a file of the repo itself. */
    val target: Target? get() = WorkflowUses.target(value, comment)
}

/**
 * The actions and reusable workflows a workflow file uses (DESIGN.md M2-3, `deps.v2`): the `uses:` of every job and of every step,
 * read as YAML without running anything, with the comment that follows each (`uses: actions/checkout@<sha> # v6.0.1`), which only
 * the raw line has. A reference is classified by [target], never fetched.
 */
internal object WorkflowUses {
    /** The most aliases kaml may resolve in a workflow file here (its own limit is 100; `ci-job-times`, a released check, keeps that). */
    private const val MAX_ALIASES = 20u

    /**
     * Anchors and aliases are YAML a workflow may use: kaml resolves an alias to its node, copying it. [YamlGuard] refuses a file
     * with more than 20 anchors and aliases or 32 levels of nesting, with a directive or with a tag, with a map of over 1,000
     * entries or a line over 64 KiB, that kaml would build into more than 64 MiB of nodes (aliases and merges copy) or build its
     * maps at too great a cost, before kaml builds anything, so a repo's own text cannot make this check copy a large node many
     * times ("billion laughs" in a smaller form), build a deep and wide tree or fill a hash map with colliding keys;
     * [MAX_ALIASES] is the second wall.
     */
    private val yaml = Yaml(configuration = YamlConfiguration(anchorsAndAliases = AnchorsAndAliases.Permitted(maxAliasCount = MAX_ALIASES)))

    private const val LOCAL = "./"
    private const val DOCKER = "docker://"
    private const val EXPRESSION = "\${{"

    /** The length of a git commit id, and of a SHA-256 one. */
    private const val SHA1_LENGTH = 40
    private const val SHA256_LENGTH = 64
    private val SHA_LENGTHS = setOf(SHA1_LENGTH, SHA256_LENGTH)

    /** The numbers from which a reference names one release: `v6` is the newest 6.x, `v6.0.1` is that release. */
    private const val EXACT_FROM = 3
    private val SHA = Regex("[0-9a-fA-F]+")
    private val VERSION = Regex("v?([0-9]+(?:\\.[0-9]+)*)")
    private val COMMENT = Regex("^[\"']?\\s*#\\s*(.*)$")
    private val WORD_END = Regex("[\\s,;(]")

    /**
     * The `uses:` of the workflow at [path] with the YAML [text]; a file that is not YAML, is refused by [YamlGuard] or has no jobs
     * is [UnreadableManifest], with a reason that never holds the file's own text.
     */
    fun parse(path: String, text: String): List<Use> {
        val jobs = (root(path, text) as? YamlMap)?.member("jobs") as? YamlMap ?: throw UnreadableManifest("$path has no jobs")
        // Indexed once: a lookup of a use's line must not walk the file again (a file of thousands of uses is quadratic that way).
        val lines = text.lines().withIndex().associate { it.index + 1 to it.value }
        return jobs.entries.values.filterIsInstance<YamlMap>().flatMap { job ->
            val steps = (job.member("steps") as? YamlList)?.items.orEmpty().filterIsInstance<YamlMap>()
            (listOf(job) + steps).mapNotNull { node -> (node.member("uses") as? YamlScalar)?.let { use(path, lines, it) } }
        }
    }

    /** The tree of the YAML [text] of the workflow at [path], once [YamlGuard] has let it through. */
    private fun root(path: String, text: String): YamlNode {
        YamlGuard.refusal(text)?.let { throw UnreadableManifest(YamlGuard.unreadable(path, it)) }
        return try {
            yaml.parseToYamlNode(text)
        } catch (expected: Exception) {
            // kaml's own exceptions and the engine's: one reason, whatever the parser calls it, and none of the text it quotes.
            throw UnreadableManifest("$path is not valid YAML")
        }
    }

    /**
     * What [value], the text of a `uses:`, points at; [comment] is what follows it on its line (it names a SHA's version). Null for
     * a local action or workflow (`./.github/actions/x`): it is the repo's own, no dependency.
     */
    fun target(value: String, comment: String?): Target? {
        val at = value.lastIndexOf('@')
        val parts = value.substring(0, maxOf(at, 0)).split('/')
        return when {
            value.startsWith(LOCAL) -> null
            value.startsWith(DOCKER) -> Target.Unplaced("a Docker image is not measured")
            EXPRESSION in value -> Target.Unplaced("the reference is an expression")
            at < 0 || parts.size < 2 -> Target.Unplaced("the reference is not owner/repo@version")
            else -> pinned(parts[0], parts[1], value.substring(at + 1), comment)
        }
    }

    private fun pinned(owner: String, name: String, ref: String, comment: String?): Target {
        val sha = ref.length in SHA_LENGTHS && SHA.matches(ref)
        val pin = (if (sha) comment?.let { it.trim().split(WORD_END, limit = 2).first() } else ref)?.let(::pinOf)
        return when {
            pin != null -> Target.Action(owner, name, pin)
            sha -> Target.Unplaced("a commit SHA with no version comment")
            else -> Target.Unplaced("$ref is a branch or a tag that is no version")
        }
    }

    /** The pin [text] writes (`v6`, `6.0.1`), or null when it is no version. */
    private fun pinOf(text: String): Pin? = VERSION.matchEntire(text)?.let { MavenVersion.parse(it.groupValues[1]) }
        ?.let { Pin(it, it.numbers.size >= EXACT_FROM, text) }

    private fun use(path: String, lines: Map<Int, String>, scalar: YamlScalar): Use {
        val line = scalar.location.line
        // Empty when the parser counts a line the split does not: no comment is read then.
        val raw = lines.getOrDefault(line, "")
        val start = raw.indexOf(scalar.content, scalar.location.column - 1)
        val rest = if (start < 0) null else raw.substring(start + scalar.content.length)
        return Use(scalar.content, rest?.let { COMMENT.matchEntire(it) }?.let { it.groupValues[1].trim() }, path, line)
    }

    private fun YamlMap.member(name: String): YamlNode? = entries.entries.firstOrNull { it.key.content == name }?.value
}
