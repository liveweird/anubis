package ch.nokillswit.anubis.checks

import it.krzeminski.snakeyaml.engine.kmp.api.LoadSettings
import it.krzeminski.snakeyaml.engine.kmp.parser.ParserImpl
import it.krzeminski.snakeyaml.engine.kmp.scanner.StreamReader

/** The guard's refusal: no stack trace, since it is the control flow of a file that is over a limit. */
internal class Refused(val reason: String) : RuntimeException(reason, null, false, false)

/**
 * What a repo's YAML may hold before kaml reads it (DESIGN.md M2-3b): one streaming pass over the EVENTS of the parser kaml itself
 * uses (`snakeyaml-engine-kmp`, the same version, declared for this), so it counts exactly what kaml will build, never what a hand
 * scan of the text took for a token. No tree is built here: the parser keeps a stack of states, not recursion, and the guard keeps one
 * small frame per open collection (at most [MAX_DEPTH]) and one record per anchor (at most the reader's limit).
 *
 * kaml builds the whole tree, every node keeps its path (a segment per level of nesting), it copies an anchored node at every
 * alias, a `<<` merge copies the merged entries again and is quadratic in the entries of the map, and it ignores an interrupt: a file
 * within a few hundred KiB took minutes or more than the runner's 512 MB, and catching the `OutOfMemoryError` does not help (other
 * threads fail first). A file is refused whole, with a constant reason that never echoes its text:
 * - a YAML directive (`%TAG`, `%YAML`): a tag carries its expanded prefix (20,000 tags of 512 KiB each carried a 100 KB prefix);
 * - an explicit tag (`!x`, `!!str`, `!<…>`), except compose's `!reset` and `!override`: the same, and nothing else needs one;
 * - more than [MAX_ANCHORS_AND_ALIASES] anchors and aliases together (a reader may have its own limit);
 * - more than [MAX_DEPTH] levels of nesting, block and flow together (a deep and wide file held a quarter of a gigabyte);
 * - more than [MAX_BYTES] of nodes: what the tree would hold, estimated in bytes ([NODE_BYTES] a node and [PATH_BYTES] a level of
 *   its path, from the measurements in `ComposeFilesTest`), with every anchor counted as a copy of its node (kaml keeps one until it
 *   has read the file), every alias as the whole node it copies, anchors inside anchors expanded, and every merged map copied once
 *   more, as kaml does: the nodes the text writes plus the nodes it copies;
 * - merge keys that cost more than [MAX_MERGE_WORK]: for each map with a `<<`, the square of its entries (its own and every merged
 *   map's, a list of maps merged all counted), which bounds kaml's quadratic merge (about 4 to 10 ns a unit).
 *
 * A file of several documents is read up to the first: kaml reads exactly one and fails at the second, so nothing after the first
 * document's end is read here either. Whatever the engine throws on the way (a character no YAML has, an unknown version, a quoted
 * scalar cut short) is [NOT_YAML], whatever the engine calls it, and none of its message.
 */
internal object YamlGuard {
    /** The most anchors and aliases a compose file or a workflow of the update-gap checks may have together. */
    const val MAX_ANCHORS_AND_ALIASES = 20

    /** The most anchors and aliases `ci-job-times` (a released check) may have: kaml's own 100 aliases is the limit it keeps. */
    const val MAX_ANCHORS_AND_ALIASES_OF_JOBS = 200

    /** The most levels of nesting a file may have, block and flow together: a real compose file or workflow has under 10. */
    const val MAX_DEPTH = 32

    /** What a node of kaml's tree costs, measured: 115 to 200 bytes for a scalar or a collection, the entries of a map the most. */
    const val NODE_BYTES = 200L

    /** What a level of a node's path costs, measured: 4 bytes in the path's list, so this is twice that. */
    const val PATH_BYTES = 8L

    /**
     * The most the tree of a file may be estimated to hold. The runner's heap is 512 MB and its hourly run reads many files in
     * turn: 64 MiB is a few hundred thousand nodes, a real compose file or workflow is a few thousand.
     */
    const val MAX_BYTES = 64L * 1024 * 1024

    /**
     * The most the merge keys of a file may cost: the sum over its maps with a `<<` of the square of their entries. kaml merges in
     * time quadratic in them, 4 ns a unit measured (10 at worst, over distinct maps), so 100,000,000 is about half a second and at
     * most a second; a real map that merges has a few dozen entries (30 squared is 900).
     */
    const val MAX_MERGE_WORK = 100_000_000L

    const val DIRECTIVE = "it has a YAML directive (%TAG or %YAML)"
    const val TAG = "it has an explicit YAML tag"
    const val NOT_YAML = "it is not valid YAML"

    /** The reason [text] must not be given to kaml, or null when it may. [limits] are the reader's. */
    fun refusal(text: String, limits: YamlLimits = YamlLimits()): String? = try {
        walk(text, limits)
        null
    } catch (refused: Refused) {
        refused.reason
    } catch (expected: RuntimeException) {
        // The engine's own exceptions (a reader exception, a version exception, a scanner or a parser exception): one reason.
        NOT_YAML
    }

    /** The message of a reader that read [path] and was refused for [reason]: a file that is not YAML says only that. */
    fun unreadable(path: String, reason: String): String =
        if (reason == NOT_YAML) "$path is not valid YAML" else "$path cannot be read ($reason)"

    /** The pass over [text]'s events, with what it counted; [Refused] when a limit is passed, the engine's exception when it is no YAML. */
    internal fun walk(text: String, limits: YamlLimits): YamlWalk {
        // The code point limit is the text itself (the bound the caller read within); marks are not read, so none are made.
        val settings = LoadSettings(codePointLimit = maxOf(text.length, 1), useMarks = false)
        val parser = ParserImpl(settings, StreamReader(settings, text))
        val walk = YamlWalk(limits)
        while (parser.hasNext()) {
            if (!walk.accept(parser.next())) break
        }
        return walk
    }
}

/**
 * What a reader allows: the most anchors and aliases together, levels of nesting, bytes of tree and merge work. Always the
 * defaults but for a reader that has its own limit on aliases (`ci-job-times`), and a test that probes a small one.
 */
internal data class YamlLimits(
    val anchorsAndAliases: Int = YamlGuard.MAX_ANCHORS_AND_ALIASES,
    val depth: Int = YamlGuard.MAX_DEPTH,
    val bytes: Long = YamlGuard.MAX_BYTES,
    val mergeWork: Long = YamlGuard.MAX_MERGE_WORK,
) {
    val anchorsReason get() = "it has more than $anchorsAndAliases YAML anchors and aliases"
    val depthReason get() = "it is nested more than $depth levels deep"
    val bytesReason get() = "its YAML would build too many nodes, counting what its anchors, aliases and merge keys copy"
    val mergeWorkReason get() = "its merge keys (<<) would copy too many entries"
}
