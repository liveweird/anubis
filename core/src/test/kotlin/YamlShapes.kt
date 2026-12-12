package ch.nokillswit.anubis

import java.lang.management.ManagementFactory

/**
 * The hostile YAML of the review of `YamlGuard`, as the readers of workflows and compose files are given it, and what reading it costs.
 * Every shape is valid YAML that kaml reads, within a few hundred KiB, with one anchor and at most 19 aliases.
 */
internal object YamlShapes {
    /** The time (ms) and the megabytes a thread allocated to do something; allocation is two to three times what a tree holds. */
    class Cost(val millis: Long, val megabytes: Long)

    private val threads = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean

    fun <T> measured(block: () -> T): Pair<T, Cost> {
        val before = threads.getThreadAllocatedBytes(Thread.currentThread().id)
        val started = System.nanoTime()
        val result = block()
        val millis = (System.nanoTime() - started) / 1_000_000
        return result to Cost(millis, (threads.getThreadAllocatedBytes(Thread.currentThread().id) - before) / (1024 * 1024))
    }

    /** An anchored list of [items], each [depth] brackets deep, and 19 aliases of it: 20 copies of the nodes of every item. */
    fun deepAliased(items: Int, depth: Int = 14): String {
        val item = "[".repeat(depth) + "]".repeat(depth)
        return "x0: &a0 [" + List(items) { item }.joinToString(",") + "]\nx1: [" + "*a0,".repeat(19) + "]\n"
    }

    /** The same, with a comment glued to every comma: `,#` is a comment to the parser and a word to a scan of the text. */
    fun hiddenAliases(items: Int): String =
        "x: [z,#\n  &m [" + List(items) { "a" }.joinToString(",") + "],#\n" + "  *m,#\n".repeat(19) + "  z]\n"

    /**
     * A block map [name] with a flow map of [entries] keys that all have the same hash code in kaml's tree (`YamlScalar.hashCode` is
     * `62 * content.hashCode() + 31 * line + column + …`, so each key is chosen for its line and column: the keys are one to a line,
     * the first on line [firstKeyLine], 0-based), anchored as [anchor] when it is not null. A hash map of them is a bin that costs the
     * square of its entries, and each copy of the map (an alias, a merge) pays it again.
     */
    fun collidingMap(name: String, entries: Int, firstKeyLine: Int, anchor: String? = null): String {
        // The inverse of 31 modulo 2^32, by Newton's iteration (3 bits right to begin with, doubled each round).
        var inverse = 31
        repeat(5) { inverse *= 2 - 31 * inverse }
        val keys = (0 until entries).joinToString("") { i ->
            val line = firstKeyLine + i
            val column = if (line % 2 == 0) 2 else 3
            // 62 * hash + 31 * line + column must come to 0: the hash is half of what is left, divided by 31.
            val hash = ((-31 * line - column) shr 1) * inverse
            " ".repeat(column) + keyHashing(hash) + ": 1,\n"
        }
        return "$name: ${anchor?.let { "&$it " }.orEmpty()}{\n$keys  }\n"
    }

    /** `k` and seven characters of `0`..`N`: a text whose `hashCode` is [hash]. */
    private fun keyHashing(hash: Int): String {
        var base = 'k'.code.toLong()
        repeat(7) { base = base * 31 + '0'.code }
        var rest = ((hash - base) % (1L shl 32) + (1L shl 32)) % (1L shl 32)
        val digits = CharArray(7)
        for (at in 6 downTo 0) {
            digits[at] = '0' + (rest % 31).toInt()
            rest /= 31
        }
        return ("k" + String(digits)).also { check(it.hashCode() == hash) }
    }

    /** A map of [size] keys, anchored, merged 19 times in one list: one `<<`, 19 maps. */
    fun mergedList(size: Int): String =
        "x: &m {" + (0 until size).joinToString(",") { "k$it" } + "}\ny:\n  <<: [" + "*m, ".repeat(18) + "*m]\n"

    /** The same, with the merge key and every alias behind glued comments. */
    fun hiddenMerges(size: Int): String =
        "x: [z,#\n  &m {" + (0 until size).joinToString(",") { "k$it" } + "}]\n" +
            "y: {z: 1,#\n  <<: [{},#\n" + "   *m,#\n".repeat(19) + "   {}]}\n"

    /** Lines of [open] brackets and a glued comment before as many closers, the closers the parser never sees, then a wide list. */
    fun unseenClosers(lines: Int, width: Int): String {
        val line = "[".repeat(15) + "#" + "]".repeat(15) + "\n"
        return "x: " + line + "  $line".repeat(lines - 1) + "  " + "a,".repeat(width) + "a" + "]".repeat(15 * lines) + "\n"
    }
}
