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
