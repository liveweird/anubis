package ch.nokillswit.anubis

import com.charleskorn.kaml.AnchorsAndAliases
import com.charleskorn.kaml.Location
import com.charleskorn.kaml.Yaml
import com.charleskorn.kaml.YamlConfiguration
import com.charleskorn.kaml.YamlList
import com.charleskorn.kaml.YamlMap
import com.charleskorn.kaml.YamlNode
import com.charleskorn.kaml.YamlPathSegment
import com.charleskorn.kaml.YamlTaggedNode
import java.util.Random

/**
 * The YAML that [YamlGuardTest] throws at the guard: documents of random shape (block and flow, plain, quoted and block
 * scalars, anchors, aliases, merge keys, tags, comments, multi-line scalars), then damaged by a few random edits, and what kaml's
 * own tree holds of each that it could read. The guard walks the events of the parser kaml reads with, so it must count what the
 * tree holds: the same anchors, aliases, depth and nodes, and never fewer where a merge copies entries the tree then overrides.
 */
internal object YamlFuzz {
    /** What kaml's tree of a text holds: the anchors, aliases and merges (by where they are written), the tags, the depth, the nodes. */
    class Truth(
        val anchors: Set<Location>,
        val aliases: Set<Location>,
        val merges: Set<Location>,
        val tags: List<String>,
        /** The levels of collections open at the deepest node: the guard's depth. */
        val depth: Int,
        /** Every node of the tree, the copies of aliases and merges included; a tag is not a node of its own. */
        val nodes: Long,
    )

    private val reader = Yaml(configuration = YamlConfiguration(anchorsAndAliases = AnchorsAndAliases.Permitted(maxAliasCount = 100_000u)))

    /** What the tree of [text] holds; null when kaml does not read it (an error of any kind). */
    fun truth(text: String): Truth? {
        val root = try {
            reader.parseToYamlNode(text)
        } catch (ignored: Exception) {
            return null
        }
        val anchors = HashSet<Location>()
        val aliases = HashSet<Location>()
        val merges = HashSet<Location>()
        val tags = mutableListOf<String>()
        var depth = 0
        fun visit(node: YamlNode, level: Int): Long {
            node.path.segments.forEach { segment ->
                when (segment) {
                    is YamlPathSegment.AliasDefinition -> anchors += segment.location
                    is YamlPathSegment.AliasReference -> aliases += segment.location
                    is YamlPathSegment.Merge -> merges += segment.location
                    else -> Unit
                }
            }
            return when (node) {
                is YamlMap -> {
                    depth = maxOf(depth, level + 1)
                    1 + node.entries.entries.sumOf { (key, value) -> visit(key, level + 1) + visit(value, level + 1) }
                }
                is YamlList -> {
                    depth = maxOf(depth, level + 1)
                    1 + node.items.sumOf { visit(it, level + 1) }
                }
                is YamlTaggedNode -> {
                    tags += node.tag
                    visit(node.innerNode, level)
                }
                else -> 1L
            }
        }
        val nodes = visit(root, 0)
        return Truth(anchors, aliases, merges, tags, depth, nodes)
    }

    private val WORDS = listOf(
        "a", "b", "key", "x y", "a:b", "#x", "a#b", "-x", "?x", ":x", "1", "true", "null", "~", "<<", "<<x", "!x", "&x", "*x", "[x", "x]",
        "{x", "x}", "it's", "say \"hi\"", "a, b", "node:24", "\${X:-y}", "|x", ">x", "%x", "@x", "`x`", "é", " ",
    )

    private val QUOTED = listOf("a", "<<", "\\x3c\\x3c", "\\u003c<", "<\\",
        "a, b", "x: y", "# x", "[x", "'", "\\\"", "&x", "*x", "!x", "- x", "a\\nb")

    private val COMMENTS = listOf("", "", "", " # c", " # &x *x !t <<", " # |", " # '", " # \"", " #")

    private val BLOCK_LINES = listOf("echo hi", "! grep x", "a && b", "* glob", "[[ -f x ]]", "cat <<EOF",
        "# c", "&x", "*x", "!!str", "'", "\"", "- x", "k: v", "%TAG")

    private val TAGS = listOf("!!str", "!x", "!<tag:x>", "!reset", "!override", "!", "!!map", "!!seq")

    private class Writer(private val random: Random, private val tagged: Boolean) {
        val out = StringBuilder()
        private val anchors = mutableListOf<String>()
        private var next = 0

        private fun pick(items: List<String>) = items[random.nextInt(items.size)]

        private fun chance(percent: Int) = random.nextInt(100) < percent

        private fun indent(n: Int) = " ".repeat(n)

        /** Properties before a node: an anchor, a tag. */
        private fun properties(): String {
            val anchor = if (chance(15)) "&a${next++} ".also { anchors += it.trim().drop(1) } else ""
            val tag = if (tagged && chance(8)) pick(TAGS) + " " else ""
            return if (chance(50)) anchor + tag else tag + anchor
        }

        private fun scalar(flow: Boolean): String = when (random.nextInt(8)) {
            0 -> if (anchors.isNotEmpty()) "*" + anchors[random.nextInt(anchors.size)] else "v"
            1 -> "\"" + pick(QUOTED) + "\""
            2 -> "'" + pick(QUOTED).replace("'", "''") + "'"
            else -> pick(WORDS).let { if (flow) it.filter { c -> c !in ",[]{}" } else it }.ifEmpty { "w" }
        }

        private fun key() = scalar(false).let { if (it.startsWith("*")) "k${next++}" else it }

        fun flow(depth: Int) {
            val open = chance(50)
            out.append(if (open) "[" else "{")
            repeat(random.nextInt(4)) { n ->
                if (n > 0) out.append(", ")
                if (!open) out.append(scalar(true)).append(if (chance(80)) ": " else "")
                out.append(properties())
                if (depth > 0 && chance(35)) flow(depth - 1) else out.append(scalar(true))
            }
            out.append(if (open) "]" else "}")
        }

        private fun inline(depth: Int) {
            out.append(properties())
            if (depth > 0 && chance(30)) flow(depth - 1) else out.append(scalar(false))
        }

        /** A block node as the value of a key or entry at [column]: [depth] more levels at most. */
        fun block(column: Int, depth: Int) {
            if (depth <= 0 || chance(30)) {
                inline(depth)
                out.append(pick(COMMENTS)).append('\n')
                if (chance(10)) out.append(indent(column + 2)).append(pick(WORDS)).append('\n')
                return
            }
            if (chance(15)) {
                out.append(if (chance(50)) "|" else ">").append(if (chance(30)) "-" else "").append(pick(COMMENTS)).append('\n')
                repeat(random.nextInt(4)) { out.append(indent(column + 2)).append(pick(BLOCK_LINES)).append('\n') }
                if (chance(30)) out.append('\n')
                return
            }
            while (out.endsWith(" ")) out.setLength(out.length - 1)
            out.append(pick(COMMENTS)).append('\n')
            if (chance(50)) map(column + 2, depth - 1) else seq(column + 2, depth - 1)
        }

        fun map(column: Int, depth: Int) {
            repeat(1 + random.nextInt(3)) {
                out.append(indent(column))
                if (chance(12)) {
                    val merged = if (anchors.isNotEmpty() && chance(60)) "*" + anchors[random.nextInt(anchors.size)] else "{a: b}"
                    out.append("<<: ").append(merged).append('\n')
                } else {
                    out.append(properties().takeIf { chance(10) }.orEmpty()).append(key()).append(":")
                    out.append(if (chance(15)) "\n" + indent(column + 1) else " ")
                    block(column, depth)
                }
            }
        }

        fun seq(column: Int, depth: Int) {
            repeat(1 + random.nextInt(3)) {
                out.append(indent(column)).append("- ")
                if (depth > 0 && chance(25)) {
                    if (chance(50)) out.append("- ") else out.append(key()).append(": ")
                    block(column + 2, depth - 1)
                } else {
                    block(column, depth)
                }
            }
        }
    }

    private val DICTIONARY = listOf(
        "&a ", "*a", "<<: ", "!!str ", "!x ", "!reset ", "%TAG ! tag:z,\n", "%YAML 1.2\n", "---\n",
        "...\n", "|\n", ">-\n", "'", "\"", "\\", "[",
        "]", "{", "}", ": ", "- ", "? ", "#", " #", "\t", "\n",
        "\r", "\u2028", "\u0085", ",", "  ", "    ", "\n  ", "\n    ", "<<", "\\x3c",
        "&b [", "*b", "!<x> ", "\uFEFF",
    )

    /** A document of random shape, with tags in it or not, damaged by up to four random edits. */
    fun document(random: Random, tagged: Boolean = true): String {
        val writer = Writer(random, tagged)
        if (random.nextInt(10) == 0) writer.out.append("--- ")
        when (random.nextInt(3)) {
            0 -> writer.map(0, 4)
            1 -> writer.seq(0, 4)
            else -> writer.flow(4).also { writer.out.append('\n') }
        }
        val text = StringBuilder(writer.out)
        repeat(random.nextInt(5)) {
            val at = random.nextInt(text.length + 1)
            when (random.nextInt(3)) {
                0 -> text.insert(at, DICTIONARY[random.nextInt(DICTIONARY.size)])
                1 -> if (at < text.length) text.deleteCharAt(at)
                else -> if (at < text.length) text.replace(at, at + 1, DICTIONARY[random.nextInt(DICTIONARY.size)])
            }
        }
        return text.toString()
    }
}
