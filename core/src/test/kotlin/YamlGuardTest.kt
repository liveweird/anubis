package ch.nokillswit.anubis

import ch.nokillswit.anubis.checks.Refused
import ch.nokillswit.anubis.checks.YamlGuard
import ch.nokillswit.anubis.checks.YamlLimits
import ch.nokillswit.anubis.checks.YamlWalk
import java.util.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * What the guard lets through to kaml, and what it refuses: counted from the events of the parser kaml reads with, before any tree
 * is built (a hand scan of the text, which an earlier version was, took `,#` for a comment and hid an anchor, an alias, a merge key
 * and a closing bracket from itself while kaml read them).
 */
class YamlGuardTest {
    private fun refusal(text: String, limits: YamlLimits = YamlLimits()): String? = YamlGuard.refusal(text, limits)

    private val unbounded =
        YamlLimits(anchorsAndAliases = Int.MAX_VALUE, depth = Int.MAX_VALUE, bytes = Long.MAX_VALUE, mergeWork = Long.MAX_VALUE)

    private fun walk(text: String, limits: YamlLimits = unbounded): YamlWalk = YamlGuard.walk(text, limits)

    private val anchors = "it has more than 20 YAML anchors and aliases"
    private val depth = "it is nested more than 32 levels deep"
    private val tag = "it has an explicit YAML tag"
    private val directive = "it has a YAML directive (%TAG or %YAML)"
    private val notYaml = "it is not valid YAML"
    private val nodes = YamlLimits().bytesReason
    private val mergeWork = YamlLimits().mergeWorkReason

    /** [count] nodes anchored and aliased in all: one anchor, then aliases. */
    private fun aliased(count: Int) = "x: &a 1\n" + (1 until count).joinToString("") { "y$it: *a\n" }

    private fun keys(count: Int) = (0 until count).joinToString(",") { "k$it" }

    /** What a run of generated documents came to: the ones kaml reads, the ones the guard refused, the ones that merge. */
    private class Tally(var read: Int = 0, var refused: Int = 0, var merged: Int = 0)

    private fun shown(text: String) =
        text.map { if (it in ' '..'~' || it == '\n') it.toString() else "\\u%04x".format(it.code) }.joinToString("")

    /** What the guard counted of a document against kaml's tree of it: the same, never fewer where a merge copies entries. */
    private fun assertCounts(text: String, counted: YamlWalk, truth: YamlFuzz.Truth, tally: Tally) {
        // An anchor on a node that is nothing (`&x: y`) is one the tree does not keep: never fewer than the tree holds.
        assertTrue(counted.anchorCount >= truth.anchors.size, "anchors in:\n${shown(text)}")
        if (truth.merges.isNotEmpty() || counted.mergeKeys > 0) {
            tally.merged++
            // A merge copies entries the tree then overrides, or the guard counts the merged map itself too: never fewer.
            assertTrue(counted.root.nodes >= truth.nodes, "nodes ${counted.root.nodes} < ${truth.nodes} in:\n${shown(text)}")
            assertTrue(counted.aliasCount >= truth.aliases.size, "aliases in:\n${shown(text)}")
        } else {
            assertEquals(truth.nodes, counted.root.nodes, "nodes in:\n${shown(text)}")
            assertEquals(truth.aliases.size, counted.aliasCount, "aliases in:\n${shown(text)}")
            if (truth.aliases.isEmpty()) assertEquals(truth.depth, counted.maxDepth, "depth in:\n${shown(text)}")
        }
    }

    /** A document kaml reads: what the guard counts of it, and that it refuses what a random limit is passed by. */
    private fun assertHeld(text: String, truth: YamlFuzz.Truth, random: Random, tally: Tally) {
        val counted = try {
            walk(text)
        } catch (expected: Refused) {
            tally.refused++
            assertTrue(expected.reason == tag || expected.reason == directive, "${expected.reason} in:\n${shown(text)}")
            return
        }
        assertCounts(text, counted, truth, tally)
        val limits =
            YamlLimits(anchorsAndAliases = random.nextInt(4), depth = 1 + random.nextInt(6), mergeWork = random.nextInt(30).toLong())
        val reason = refusal(text, limits)
        if (reason != null) tally.refused++
        val found = counted.anchorCount + counted.aliasCount
        if (found > limits.anchorsAndAliases) assertNotNull(reason, "$found anchors, aliases not refused by $limits in:\n${shown(text)}")
        if (counted.maxDepth > limits.depth) assertNotNull(reason, "depth ${counted.maxDepth} not refused by $limits in:\n${shown(text)}")
        if (truth.tags.any { it != "!reset" && it != "!override" }) assertNotNull(reason, "a tag not refused in:\n${shown(text)}")
    }

    @Test
    fun `the guard counts what kaml's own tree holds, for tens of thousands of generated and damaged documents`() {
        val random = Random(20261212)
        val tally = Tally()
        repeat(40_000) {
            // Most documents have no tag or directive, which the guard refuses before it has counted all: those it is held against.
            val text = YamlFuzz.document(random, tagged = it % 4 == 0)
            val truth = YamlFuzz.truth(text) ?: return@repeat
            tally.read++
            assertHeld(text, truth, random, tally)
        }
        // The generator makes documents the parser reads, a good share of them refused for what they hold, not only for being damaged.
        val shape = "read ${tally.read}, refused ${tally.refused}, merging ${tally.merged}"
        assertTrue(tally.read > 5_000 && tally.refused > 1_000 && tally.merged > 300, shape)
    }

    @Test
    fun `what real compose files and workflows hold is let through, shell scripts and expressions included`() {
        val compose = """
            name: stack
            x-common: &common   # shared by the services
              restart: always
              logging: {driver: json-file, options: {max-size: "10m"}}
            services:
              db:
                <<: *common
                image: postgres:18.2-alpine@sha256:abc
                ports: ["5432:5432"]
                environment:
                  POSTGRES_PASSWORD: ${'$'}{PASSWORD:-changeme}
                healthcheck:
                  test: ["CMD-SHELL", "pg_isready -U postgres"]
              web:
                build: .
                command: >-
                  sh -c "exec app
                  --flag"
                depends_on: [db]
              mail: { image: 'axllent/mailpit:v1.29', ports: ["8025:8025"] }
            volumes:
              data:
        """.trimIndent()
        assertNull(refusal(compose))
        val workflow = """
            name: ci
            on:
              push: {branches: [master]}
              pull_request:
            jobs:
              build:
                runs-on: ${'$'}{{ matrix.os }}
                if: ${'$'}{{ !cancelled() && !contains(github.ref, 'x') }}
                timeout-minutes: 20 # *not* an alias, & not an anchor, !not a tag, <<not a merge
                strategy:
                  matrix: { os: [ubuntu-latest, macos-latest], java: [21] }
                steps:
                  - uses: actions/checkout@v6 # v6.0.1
                  - name: "Say hi! & bye *"
                    run: |
                      set -e
                      ! grep -q '&&' file || exit 1
                      [[ -f x ]] && echo "done!" > /dev/null
                      cat <<EOF
                      %TAG !e! tag:x,y
                      *.txt  &x  !y  [[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[
                      EOF
                      # a comment line of the script
                  - run: echo it's ${'$'}{{ github.sha }} ... 'x
                  - run: >
                      folded text with ! and & and *
                      and a second line
            ...
        """.trimIndent()
        assertNull(refusal(workflow))
        assertNull(refusal(workflow.replace("\n", "\r\n")))
        assertNull(refusal(workflow.replace("\n", "\r")))
        assertNull(refusal("\uFEFF" + workflow))
        // Block scalars, comments and quoted scalars hold what is not YAML.
        assertNull(refusal("a: |\n  !x &y *z <<\n\n  %TAG [[[[\n      deeper: !x\n"))
        assertNull(refusal("a: b # !x &y *z <<\n# !x\n  # !x\nc: d\t# !x\n"))
        assertNull(refusal("a: \"x !y &z \\\" *w\\\\\"\nb: 'it''s !y'\nc: \"over\n  !x &y\n  lines\"\nd: 'over\n  !x\n  lines'\n"))
        assertNull(refusal("a: x&b *c&d\n" + "y: \"&a *b\"\n".repeat(30) + "z: '&a *b'\n".repeat(30)))
        assertNull(refusal("a: 100%\nb: |\n  %TAG\nc: \"%YAML\"\nd: e%\n"))
        assertNull(refusal("a: [x|, y>]\nb: -x\nc: ?x\nd: :x\ne: http://x/y?z=1&w=2 !x\n"))
    }

    @Test
    fun `only the first document is read, as kaml reads exactly one`() {
        assertNull(refusal("---\na: b\n---\nother: !x doc\n"))
        assertNull(refusal("a: b\n...\n%TAG !e! tag:x,\n---\nc: d\n"))
        assertEquals(tag, refusal("a: !x b\n---\nc: d\n"))
        // A document that is one scalar has no collection around it.
        assertNull(refusal("just text\n"))
        assertEquals(tag, refusal("!x just text\n"))
        // Nothing, or a comment, is no document: kaml reports it.
        assertNull(refusal(""))
        assertNull(refusal("# only a comment\n"))
        assertNull(refusal("\n\n\n"))
        assertNull(refusal("\uFEFF"))
    }

    @Test
    fun `at twenty anchors and aliases together the file is read, at twenty-one it is refused`() {
        assertNull(refusal(aliased(20)))
        assertEquals(anchors, refusal(aliased(21)))
        assertEquals(anchors, refusal("x: [&a 1, &b 2, &c 3]\ny: [" + "*a, ".repeat(18) + "]\n"))
        assertNull(refusal("x: [&a 1, &b 2]\ny: [" + "*a, ".repeat(18) + "]\n"))
        assertEquals("it has more than 3 YAML anchors and aliases", refusal(aliased(4), YamlLimits(anchorsAndAliases = 3)))
        assertNull(refusal(aliased(150), YamlLimits(anchorsAndAliases = YamlGuard.MAX_ANCHORS_AND_ALIASES_OF_JOBS)))
        assertEquals(
            "it has more than 200 YAML anchors and aliases",
            refusal(aliased(201), YamlLimits(anchorsAndAliases = YamlGuard.MAX_ANCHORS_AND_ALIASES_OF_JOBS)),
        )
        // An anchor on a collection, a key or a scalar counts as one, and so does an alias of any of them.
        assertEquals(anchors, refusal("x: &a0 [&a1 b, &a2 {&a3 c: &a4 d}]\ny: [" + (5..20).joinToString(",") { "&a$it x" } + "]\n"))
        val counted = walk("x: &a0 [&a1 b, &a2 {&a3 c: &a4 d}]\ny: [*a0, *a1, *a2]\n")
        assertEquals(5 to 3, counted.anchorCount to counted.aliasCount)
        // An alias of an anchor not defined is kaml's error to report: here it is a node.
        assertNull(refusal("x: *nowhere\n"))
    }

    @Test
    fun `a billion laughs of any shape is refused before kaml copies anything`() {
        val laughs = buildString {
            append("l0: &l0 [lol, lol, lol, lol, lol, lol, lol, lol, lol]\n")
            (1..9).forEach { n -> append("l$n: &l$n [${(1..9).joinToString(", ") { "*l${n - 1}" }}]\n") }
        }
        assertEquals(anchors, refusal(laughs))
        // Within 20 anchors and aliases: 4 levels of 3, over a base of 6,000 entries, copies 6,000 times 120 nodes.
        val small = buildString {
            append("l0: &l0 [" + "a,".repeat(6_000) + "a]\n")
            (1..4).forEach { n -> append("l$n: &l$n [*l${n - 1}, *l${n - 1}, *l${n - 1}]\n") }
        }
        assertEquals(nodes, refusal(small))
        assertNull(refusal(small.replace("a,".repeat(6_000), "a,".repeat(40))))
    }

    @Test
    fun `the reviewer's bypasses, a comment glued to a flow token, are counted as the parser reads them`() {
        // `,#` and `[#` and `]#` and `{#` and `}#` and `"q"#` start a comment to the end of the line, so what follows it is the next
        // line's: the anchor, the alias and the merge key written there are read by kaml, and counted here.
        val glued = listOf(
            "x: [a,#\n  &m b,#\n  *m]\n",
            "x: [#\n  &m b, *m]\n",
            "x: [[a]#\n, &m b, *m]\n",
            "x: {#\n  a: &m b, c: *m}\n",
            "x: [{a: &m b}#\n, *m]\n",
            "x: [\"q\"#\n, &m b, *m]\n",
            "x: ['q'#\n, &m b, *m]\n",
        )
        glued.forEach { text ->
            assertEquals(2, walk(text).let { it.anchorCount + it.aliasCount }, text)
            assertEquals("it has more than 1 YAML anchors and aliases", refusal(text, YamlLimits(anchorsAndAliases = 1)), text)
        }
        // A glued comment that hides closing brackets from a hand scan: the parser never sees them, so the levels stay open.
        val unclosed = "x: " + "[".repeat(15) + "#" + "]".repeat(15) + "\n"
        assertEquals(depth, refusal("a:\n  b:\n    " + unclosed.trim() + "\n    " + unclosed.trim() + "\n    " + unclosed.trim() + "\n"))
        assertEquals(notYaml, refusal(unclosed))
        // 19 aliases of a node of many items, each many levels deep, behind a glued comment: expanded, not counted once.
        val item = "[".repeat(14) + "]".repeat(14)
        val base = { items: Int -> "x0: &a0 [" + List(items) { item }.joinToString(",") + "]\nx1: [" + "*a0,#\n".repeat(19) + " z]\n" }
        assertNull(refusal(base(300)))
        assertEquals(nodes, refusal(base(1_200)))
        // `<<: [*m, ...]` a list of the same map 19 times is 19 merges, not one: its entries are every map's.
        val listed = { size: Int -> "x: &m {${keys(size)}}\ny:\n  <<: [" + "*m, ".repeat(18) + "*m]\n" }
        assertNull(refusal(listed(520)))
        assertEquals(mergeWork, refusal(listed(530)))
        assertEquals(mergeWork, refusal("x: &m {${keys(530)}}\ny: {<<: [*m,#\n" + "*m,#\n".repeat(17) + "*m]}\n"))
    }

    @Test
    fun `the merge keys' work is the square of the entries of each map that merges`() {
        // A map's entries: its own pairs, `<<` included, and the entries of every map merged into it, one list or several.
        val merged = { count: Int -> "x:\n  <<: {${keys(count)}}\n" }
        assertNull(refusal(merged(9_999)))
        assertEquals(mergeWork, refusal(merged(10_000)))
        assertEquals(100_000_000L, walk(merged(9_999)).mergeWork)
        // Own keys after the merge count too.
        assertEquals(mergeWork, refusal("x:\n  <<: {${keys(9_000)}}\n  " + (0 until 1_000).joinToString("\n  ") { "o$it: 1" } + "\n"))
        // No merge, no work: a map of any width is only nodes.
        assertNull(refusal("x: {${keys(9_000)}}\n"))
        assertEquals(0L, walk("x: {a, b}\n").mergeWork)
        // The sum of every map that merges: two of 6,000 entries are 72,000,000, three are over the bound.
        val maps = { count: Int -> (1..count).joinToString("") { "m$it:\n  <<: {${keys(6_000)}}\n" } }
        assertNull(refusal(maps(2)))
        assertEquals(mergeWork, refusal(maps(3)))
        // Several levels: a map that merges a map that merges one counts for both, as kaml copies the first one's entries again.
        val chain = "a: &a {${keys(70)}}\nb: &b {<<: *a, ${keys(30)}}\nc: {<<: *b}\n"
        assertEquals(101 * 101L + 102 * 102L, walk(chain).mergeWork)
        // A key that spells the merge key another way is the same key, whatever its style; a merge of what is no map is kaml's error.
        listOf("<<", "\"<<\"", "'<<'", "\"\\x3c\\x3c\"", "\"\\u003c<\"", "\"<\\u003c\"").forEach { key ->
            assertEquals(1, walk("k: {$key: {a: b}}\n").mergeKeys, key)
        }
        assertEquals(0, walk("k: [\"a\\n\", 'x', \"\", \"a b\", \"\\\\\", \"<\", \"<<<\", <<x]\n").mergeKeys)
        assertEquals(0, walk("k: {a: <<, b: [<<]}\n").mergeKeys)
    }

    @Test
    fun `what the nodes of the tree are estimated to hold follows kaml's own copies`() {
        // Bytes: 200 a node and 8 a level of its path, the node itself at the depth of the collections open around it.
        assertEquals(200 + 2 * 208L, walk("a: b\n").bytes)
        // `x: &a [1, 2]` is a map, a key, a list and two items; the anchor keeps a copy of the list and `y: *a` (a key) another: 3
        // nodes, one level each below it.
        assertEquals(200 + 208 + 208 + 2 * 216 + 2 * (3 * 208 + 8 * 2) + 208L, walk("x: &a [1, 2]\ny: *a\n").bytes)
        // A merged map is copied once more into the map that merges it, and the alias that names it is copied first.
        // Here: the map 200, `x` 208, the flow map 208 and its two scalars 2 * 216 and the anchor's copy of it (3 nodes at 1 level and
        // 2 levels of their own paths: 3 * 208 + 2 * 8); `y` 208 and its map 208, `<<` 216, and the alias, 3 nodes at 2 levels
        // (3 * 216) and 2 levels of their own paths, counted for the alias and again for the merge.
        assertEquals(
            200 + 208 + 208 + 2 * 216 + (3 * 208 + 2 * 8) + 208 + 208 + 216 + 2 * (3 * 216 + 2 * 8L),
            walk("x: &m {a: 1}\ny:\n  <<: *m\n").bytes,
        )
        // An anchor inside an anchor is expanded with the one that holds it: 4 copies of 1,000 nodes is 4 times as many as 1.
        val inner = { aliases: Int -> "x: &o [&i [" + "a,".repeat(1_000) + "a]]\ny: [" + "*o,".repeat(aliases) + "]\n" }
        assertTrue(walk(inner(4)).bytes > 4 * walk(inner(0)).bytes / 2)
        // A node a limit above its estimate is read and a limit below it refuses, whatever the reader's other limits.
        val text = "x: &a [1, 2, 3]\ny: [*a, *a]\n"
        val bytes = walk(text).bytes
        assertNull(refusal(text, YamlLimits(bytes = bytes)))
        assertEquals(nodes, refusal(text, YamlLimits(bytes = bytes - 1)))
    }

    @Test
    fun `at 32 levels of nesting the file is read, at 33 it is refused, block and flow alike`() {
        val blockMaps = { levels: Int -> (0 until levels).joinToString("") { " ".repeat(it) + "k$it:\n" } }
        assertNull(refusal(blockMaps(32)))
        assertEquals(depth, refusal(blockMaps(33)))
        assertNull(refusal("- ".repeat(32) + "x\n"))
        assertEquals(depth, refusal("- ".repeat(33) + "x\n"))
        // A sequence at the key's own column is a level of its own.
        val sameColumn = { levels: Int -> (0 until levels).joinToString("") { " ".repeat(it) + "k$it:\n" + " ".repeat(it) + "- \n" } }
        assertNull(refusal(sameColumn(16)))
        assertEquals(depth, refusal(sameColumn(17)))
        assertNull(refusal("x: " + "[".repeat(31) + "]".repeat(31) + "\n"))
        assertEquals(depth, refusal("x: " + "[".repeat(32) + "]".repeat(32) + "\n"))
        assertEquals(depth, refusal("x: " + "{a: ".repeat(32) + "b" + "}".repeat(32) + "\n"))
        // A flow sequence of single pairs is a level of the pair too: `[a: b]` is a sequence of a mapping.
        assertNull(refusal("x: " + "[a: ".repeat(15) + "b" + "]".repeat(15) + "\n"))
        assertEquals(depth, refusal("x: " + "[a: ".repeat(16) + "b" + "]".repeat(16) + "\n"))
        // The two kinds add up: the 2 block maps and 30 brackets are 32.
        assertNull(refusal("a:\n  b: " + "[".repeat(30) + "]".repeat(30) + "\n"))
        assertEquals(depth, refusal("a:\n  b: " + "[".repeat(31) + "]".repeat(31) + "\n"))
        // Closing a level frees it.
        assertNull(refusal("x: [" + "[a], ".repeat(40) + "]\n"))
        assertNull(refusal((1..50).joinToString("") { "k$it:\n  a:\n    b:\n" }))
        assertEquals("it is nested more than 2 levels deep", refusal("a:\n  b:\n    c:\n", YamlLimits(depth = 2)))
        // The parser refuses the text before the guard has gone further than a level past the limit: the rest is never read.
        assertEquals(depth, refusal("[".repeat(3_000_000)))
        assertEquals(3, walk("[[[x]]]\n").maxDepth)
    }

    @Test
    fun `a directive or a tag is refused, a merge tag of compose is not`() {
        listOf("%TAG !e! tag:x,\n---\na: b\n", "%YAML 1.2\n---\na: b\n", "%TAG !e! tag:x,\n---\na: !e!y b\n").forEach {
            assertEquals(directive, refusal(it), it)
        }
        listOf(
            "a: !x b\n", "a: !!str b\n", "a: !<tag:x> b\n", "a: [!x b]\n", "!x\na: b\n", "a: !\n", "a: !resetx null\n", "a: !overrid b\n",
            "a: ! b\n", "a: !" + "x".repeat(70_000) + " b\n", "a: !!map {b: c}\n", "a: !!seq [b]\n", "!!str a\n",
        ).forEach { assertEquals(tag, refusal(it), it.take(20)) }
        assertNull(refusal("a: !reset null\nb: !override\n  c: d\ne: [!reset null, !override x]\nf: !reset\n"))
        assertNull(refusal("g: !override {h: i}\nj: !reset [k]\n"))
        // A tag glued to a comment is still a tag, and one in a comment or a scalar is text.
        assertEquals(tag, refusal("a: [b,#\n !x c]\n"))
        assertNull(refusal("a: b # !x\nc: 'd !x'\ne: |\n  !x\n"))
    }

    @Test
    fun `what is not YAML to the engine is one constant reason, whatever the engine says`() {
        listOf(
            "a: [", "a: {b", "a: \"b\nc: d\n", "a: 'b", "a: b\n\tc: d\n", "\u0000", "a: \u0001\n", "%YAML 2.0\n---\na: b\n", "a: *\n",
            "a: &\n", "[a, b\n", "a: b: c\n", "a: |\n b\nc\n  d\n", "? - a\n  - b\n: [c\n", "a:\n - b\n c: d\n", "\"\\q\"\n",
        ).forEach { assertEquals(notYaml, refusal(it), it.take(20)) }
        // The reader that read it names the file, never what the engine said.
        assertEquals("ci.yml is not valid YAML", YamlGuard.unreadable("ci.yml", notYaml))
        assertEquals("ci.yml cannot be read ($anchors)", YamlGuard.unreadable("ci.yml", anchors))
    }

    @Test
    fun `the walk keeps nothing a refused file could grow, a bomb of any shape is refused in a fraction of a second`() {
        val shapes = mapOf(
            "a wide list" to "x: [" + "a,".repeat(500_000) + "]\n",
            "a long list of lines" to "x:\n" + "  - a\n".repeat(160_000),
            "a map of keys" to (1..100_000).joinToString("") { "k$it: v\n" },
            "a long quoted scalar" to "x: '" + "a ".repeat(500_000) + "'\n",
            "a long block scalar" to "x: |\n" + "  line !x &y *z\n".repeat(60_000),
            "a long comment" to "# " + "!x ".repeat(300_000) + "\n",
            "a long anchor name" to "x: &" + "a".repeat(500_000) + " b\n",
            "a line of ampersands" to "x: " + "&".repeat(500_000) + "\n",
            "a cut flow list" to "x: [" + "!".repeat(500_000),
            "line feeds" to "\n".repeat(900_000),
            "a chain of keys" to "x: " + "a: ".repeat(300_000) + "\n",
            "an unclosed bracket per line" to "x: [\n".repeat(300_000),
            "a million openers" to "[".repeat(1_000_000),
            "a million block indicators" to "- ".repeat(1_000_000),
            "complex keys" to "? a\n: b\n".repeat(100_000),
            "glued comments" to "x: [a,#\n" + "b,#\n".repeat(150_000) + "c]\n",
            "an anchor on each of many nodes" to "x: [" + (0 until 100_000).joinToString(",") { "&a$it b" } + "]\n",
        )
        shapes.forEach { (label, text) ->
            val started = System.nanoTime()
            refusal(text)
            assertTrue((System.nanoTime() - started) / 1_000_000 < 5_000, label)
        }
    }

    @Test
    fun `the limits a reader may give are the defaults but for its own`() {
        val limits = YamlLimits()
        assertEquals(20, limits.anchorsAndAliases)
        assertEquals(32, limits.depth)
        assertEquals(64L * 1024 * 1024, limits.bytes)
        assertEquals(100_000_000L, limits.mergeWork)
    }
}
