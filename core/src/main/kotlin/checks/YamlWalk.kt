package ch.nokillswit.anubis.checks

import it.krzeminski.snakeyaml.engine.kmp.common.Anchor
import it.krzeminski.snakeyaml.engine.kmp.events.AliasEvent
import it.krzeminski.snakeyaml.engine.kmp.events.CollectionEndEvent
import it.krzeminski.snakeyaml.engine.kmp.events.CollectionStartEvent
import it.krzeminski.snakeyaml.engine.kmp.events.DocumentEndEvent
import it.krzeminski.snakeyaml.engine.kmp.events.DocumentStartEvent
import it.krzeminski.snakeyaml.engine.kmp.events.Event
import it.krzeminski.snakeyaml.engine.kmp.events.MappingStartEvent
import it.krzeminski.snakeyaml.engine.kmp.events.ScalarEvent

/** The tags a compose file may use (its merge tags). */
private val ALLOWED_TAGS = setOf("!reset", "!override")

/** The key that merges the map it is a value of into the map it is in. */
private const val MERGE_KEY = "<<"

/**
 * What a node and everything below it come to once kaml has built it: [nodes] of the tree (the node itself, its keys and values),
 * the sum of their [depths] below the node (the node itself 0), the [entries] of its maps (a list: of the maps it holds) and the
 * [work] of building its maps: the square of the entries of each map in it, which is what kaml pays to put them in a hash map whose
 * keys all collide (a copy of the node, by an alias or a merge key, pays it again).
 */
internal class TreeShape(val nodes: Long, val depths: Long, val entries: Long, val work: Long)

private val LEAF = TreeShape(1, 0, 0, 0)

/** A collection that is open: what it holds so far, and where it stands in its map (key or value, a `<<` key's value). */
private class Frame(val map: Boolean, val anchor: String?) {
    var nodes = 1L
    var depths = 0L
    var entries = 0L
    var work = 0L
    private var expectKey = true
    private var mergeKey = false

    /** Whether the next child is a key of a map. */
    val keyNext get() = map && expectKey

    /**
     * A child is complete: [child], which is the scalar `<<` when [merge]. Returns whether it is the value of a merge key, whose
     * entries kaml copies into this map (a list of maps: every one of them) and whose maps count as entries here.
     */
    fun take(child: TreeShape, merge: Boolean): Boolean {
        nodes += child.nodes
        depths += child.depths + child.nodes
        work += child.work
        val wasKey = keyNext
        val merged = map && !wasKey && mergeKey
        if (!map || merged) entries += child.entries
        if (wasKey) entries++
        if (map) {
            mergeKey = wasKey && merge
            expectKey = !wasKey
        }
        return merged
    }
}

/**
 * The guard's pass over one document's events ([YamlGuard.walk]): what is open, the anchors seen, and what the tree kaml builds
 * would cost, in bytes and in map work, as of now. [accept] throws [Refused] at the first limit passed.
 */
internal class YamlWalk(private val limits: YamlLimits) {
    private val frames = ArrayList<Frame>()
    private val anchors = HashMap<String, TreeShape>()

    /** What the pass has seen, for the tests that hold it against kaml's own tree. */
    var anchorCount = 0
        private set
    var aliasCount = 0
        private set
    var mergeKeys = 0
        private set
    var maxDepth = 0
        private set

    /** The most entries any map of the document holds, a merge key's entries counted (the cap is [YamlLimits.mapEntries]). */
    var maxEntries = 0L
        private set
    var root = LEAF
        private set

    /**
     * The estimate of the bytes kaml's tree holds, and of the work of building its maps (the square of the entries of every map,
     * paid again by every copy of it), so far.
     */
    var bytes = 0L
        private set
    var mapWork = 0L
        private set

    /** Takes the next [event]; false when the document is over. */
    fun accept(event: Event): Boolean {
        when (event) {
            is DocumentStartEvent -> if (event.specVersion != null || event.tags.isNotEmpty()) throw Refused(YamlGuard.DIRECTIVE)
            is DocumentEndEvent -> return false
            is AliasEvent -> alias(event.alias)
            is ScalarEvent -> scalar(event)
            is CollectionStartEvent -> open(event)
            is CollectionEndEvent -> close()
            else -> Unit
        }
        return true
    }

    private fun alias(name: Anchor) {
        aliasCount++
        counted()
        // An alias of an anchor not seen is kaml's error, which it reports: here it is a node like any other.
        val shape = anchors[name.value] ?: LEAF
        charge(shape)
        work(shape.work)
        deliver(shape, null, false)
    }

    private fun scalar(event: ScalarEvent) {
        properties(event.tag, event.anchor)
        charge(LEAF)
        val key = frames.lastOrNull()?.keyNext == true && event.value == MERGE_KEY
        if (key) mergeKeys++
        deliver(LEAF, event.anchor?.value, key)
    }

    private fun open(event: CollectionStartEvent) {
        properties(event.tag, event.anchor)
        if (frames.size >= limits.depth) throw Refused(limits.depthReason)
        charge(LEAF)
        frames += Frame(event is MappingStartEvent, event.anchor?.value)
        maxDepth = maxOf(maxDepth, frames.size)
    }

    private fun close() {
        val frame = frames.removeAt(frames.lastIndex)
        if (frame.map) {
            // kaml puts the entries of a map in a hash map: quadratic in them when their keys collide, a merge key's included.
            val own = frame.entries * frame.entries
            frame.work += own
            work(own)
        }
        deliver(TreeShape(frame.nodes, frame.depths, frame.entries, frame.work), frame.anchor, false)
    }

    private fun properties(tag: String?, anchor: Anchor?) {
        if (tag != null && tag !in ALLOWED_TAGS) throw Refused(YamlGuard.TAG)
        if (anchor != null) {
            anchorCount++
            counted()
        }
    }

    private fun counted() {
        if (anchorCount + aliasCount > limits.anchorsAndAliases) throw Refused(limits.anchorsReason)
    }

    /**
     * A node is complete: the anchor it carries names it from now on (charged as a copy of the node, which is conservative: kaml
     * keeps the node itself in its alias map), and its parent takes it. A merged value is copied once more, in bytes and in work.
     */
    private fun deliver(shape: TreeShape, anchor: String?, merge: Boolean) {
        if (anchor != null) {
            anchors[anchor] = shape
            charge(shape)
        }
        val parent = frames.lastOrNull()
        if (parent == null) {
            root = shape
        } else {
            val merged = parent.take(shape, merge)
            if (parent.map) {
                maxEntries = maxOf(maxEntries, parent.entries)
                if (parent.entries > limits.mapEntries) throw Refused(limits.mapEntriesReason)
            }
            if (merged) {
                charge(shape)
                work(shape.work)
            }
        }
    }

    /** Adds [units] of the work of building maps; the guard refuses when it is over the limit. */
    private fun work(units: Long) {
        mapWork += units
        if (mapWork > limits.mapWork) throw Refused(limits.mapWorkReason)
    }

    /** Adds what [shape] costs in kaml's tree, at the depth of the open collections: a node, and a segment of path for each level. */
    private fun charge(shape: TreeShape) {
        bytes += shape.nodes * (YamlGuard.NODE_BYTES + YamlGuard.PATH_BYTES * frames.size) + YamlGuard.PATH_BYTES * shape.depths
        if (bytes > limits.bytes) throw Refused(limits.bytesReason)
    }
}
