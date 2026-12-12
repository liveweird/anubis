package ch.nokillswit.anubis.checks

/**
 * What a repo's YAML may hold before it is given to the parser (DESIGN.md M2-3b): a linear pass over the TEXT, before kaml builds
 * a tree. kaml builds the whole tree and every node keeps its path (one segment per level of nesting), it copies an anchored
 * node at the anchor and at every alias, a tag carries its expanded `%TAG` prefix, a `<<` merge is quadratic in the keys it
 * brings, and it ignores an interrupt: a file within a few hundred KiB took minutes or more than the runner's 512 MB, and
 * catching the `OutOfMemoryError` does not help (other threads fail first). Every bound here is a count of what the parser
 * would be given, so the parser's cost is bounded by the text's size and these limits, never by what the text can be made to
 * build. A file is refused whole, with a constant reason that never echoes its text.
 *
 * The limits, with what justifies each (the security audit's measurements, on the runner's `-Xmx512m -XX:+UseSerialGC`; the
 * family's compose files and workflows hold none of what is refused, and nest under 10 levels):
 * - a YAML directive (`%TAG`, `%YAML`): `%TAG` made 20,000 tags of 512 KiB each carry a 100 KB prefix (out of memory), and
 *   `%YAML 2.0` is an exception of the parser's own;
 * - an explicit tag (`!x`, `!!str`, `!<…>`), except compose's `!reset` and `!override`: the same, and nothing else needs one;
 * - more than [MAX_ANCHORS_AND_ALIASES] anchors and aliases together, or anchors and aliases that copy more than [MAX_ALIAS_WORK]
 *   nodes: 20 aliases of a 500 KiB node held 160 MB (of a 64 KiB one 80 MB), and a node anchored inside an anchored node is copied
 *   at each;
 * - more than [MAX_MERGES] merge keys (`<<`), or merges that cost more than [MAX_MERGE_WORK]: each is quadratic in what it
 *   merges, 130,000 keys in one took minutes, and 19 merges of a map of 15,000 keys 22 seconds;
 * - more than [MAX_DEPTH] levels of nesting, block and flow together: a node's path is a segment per level, so a deep and wide
 *   file (700 levels, 500 KiB) held a quarter of a gigabyte, and a few thousand levels overflow the parser's stack.
 *
 * The scan follows the parser's own tokens (what starts a node, a plain or quoted scalar, a block scalar, a comment), because
 * a shell script in a `run: |` holds `!`, `&`, `*`, `[` and `<<` that are no YAML, and a real workflow must not be refused for
 * them. Where it cannot tell, it counts: a quoted scalar that could decode to `<<` is a merge key. Where counting would let a
 * disagreement hide a token (a quote the parser does not see opens one the scan does), it refuses: the old line breaks (U+0085,
 * U+2028, U+2029), which the parser takes for breaks in some places and not in others. A scalar the scan takes for text is text
 * to the parser too: a node starts only where the scan has seen one end. `YamlGuardTest` holds the scan against the parser's own
 * tree for tens of thousands of generated and damaged documents: whatever the parser reads, the scan refuses at least as much.
 */
internal object YamlGuard {
    /** The most anchors and aliases a compose file or a workflow of the update-gap checks may have together. */
    const val MAX_ANCHORS_AND_ALIASES = 20

    /** The most merge keys (`<<`) a file may have. */
    const val MAX_MERGES = 20

    /** The most levels of nesting a file may have, block and flow together: a real compose file or workflow has under 10. */
    const val MAX_DEPTH = 32

    /**
     * The most a file's merge keys may cost: the number of merge keys times the square of the number of entries (keys, list items
     * and flow items) in the file, which bounds the entries a merge can bring. kaml merges in time quadratic in them (about 4 ns per
     * unit: 100,000,000 is about half a second), so 19 merges of a 15,000-key map, which fit in 64 KiB, took 22 seconds; a real
     * file with 20 merges has a few hundred entries (20 times 400 squared is 3,200,000).
     */
    const val MAX_MERGE_WORK = 100_000_000L

    /**
     * The most nodes the anchors and aliases may copy: their number times the entries in the file, which bounds what any one of
     * them names. kaml copies the anchored node at every alias, and a node keeps its path: 20 aliases of a node of 30,000 entries
     * held 80 MB, and a copy is about 120 bytes, so 250,000 holds about 30 MB; a real file with 20 anchors and aliases has a few
     * hundred entries (20 times 400 is 8,000).
     */
    const val MAX_ALIAS_WORK = 250_000L

    /** The limit of a reader that has its own (`ci-job-times` keeps kaml's own 100 aliases). */
    const val NO_LIMIT = Int.MAX_VALUE

    const val DIRECTIVE = "it has a YAML directive (%TAG or %YAML)"
    const val TAG = "it has an explicit YAML tag"
    const val BREAK = "it has a line break of an older YAML (U+0085, U+2028 or U+2029)"

    /** The reason [text] must not be given to the parser, or null when it may. [limits] are the reader's. */
    fun refusal(text: String, limits: YamlLimits = YamlLimits()): String? = try {
        YamlScan(text, limits).scan()
        null
    } catch (refused: Refused) {
        refused.reason
    }
}

/**
 * What a reader allows: the most anchors and aliases together, merge keys, and levels of nesting. Always the defaults but for a
 * reader that has its own limit on aliases ([YamlGuard.NO_LIMIT]: `ci-job-times`), and a test that probes a small one.
 */
internal data class YamlLimits(
    val anchorsAndAliases: Int = YamlGuard.MAX_ANCHORS_AND_ALIASES,
    val merges: Int = YamlGuard.MAX_MERGES,
    val depth: Int = YamlGuard.MAX_DEPTH,
    val mergeWork: Long = YamlGuard.MAX_MERGE_WORK,
    val aliasWork: Long = YamlGuard.MAX_ALIAS_WORK,
) {
    val aliasWorkReason get() = "its YAML anchors and aliases would copy too many nodes"
    val anchorsReason get() = "it has more than $anchorsAndAliases YAML anchors and aliases"
    val mergesReason get() = "it has more than $merges merge keys (<<)"
    val mergeWorkReason get() = "its merge keys (<<) would copy too many entries"
    val depthReason get() = "it is nested more than $depth levels deep"
}
