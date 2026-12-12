package ch.nokillswit.anubis

import ch.nokillswit.anubis.checks.YamlGuard
import ch.nokillswit.anubis.checks.YamlLimits
import java.util.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What the guard lets through to the parser, and what it refuses: counted in the text, before any tree is built. */
class YamlGuardTest {
    private fun refusal(text: String, limits: YamlLimits = YamlLimits()): String? = YamlGuard.refusal(text, limits)

    private val anchors = "it has more than 20 YAML anchors and aliases"
    private val merges = "it has more than 20 merge keys (<<)"
    private val depth = "it is nested more than 32 levels deep"
    private val tag = "it has an explicit YAML tag"
    private val directive = "it has a YAML directive (%TAG or %YAML)"
    private val oldBreak = "it has a line break of an older YAML (U+0085, U+2028 or U+2029)"

    /** [count] nodes anchored and aliased in all: one anchor, then aliases. */
    private fun aliased(count: Int) = "x: &a 1\n" + (1 until count).joinToString("") { "y$it: *a\n" }

    @Test
    fun `the scan holds against what the parser builds, for tens of thousands of generated and damaged documents`() {
        val random = Random(20261212)
        var read = 0
        var refused = 0
        repeat(40_000) {
            val text = YamlFuzz.document(random)
            val truth = YamlFuzz.truth(text) ?: return@repeat
            read++
            val limits = YamlLimits(anchorsAndAliases = random.nextInt(4), merges = random.nextInt(3), depth = 1 + random.nextInt(6))
            val reason = YamlGuard.refusal(text, limits)
            if (reason != null) refused++
            val shown = text.map { if (it in ' '..'~' || it == '\n') it.toString() else "\\u%04x".format(it.code) }.joinToString("")
            val found = truth.anchors.size + truth.aliases.size
            if (found > limits.anchorsAndAliases) assertNotNull(reason, "$found anchors and aliases not refused by $limits in:\n$shown")
            if (truth.merges.size > limits.merges) assertNotNull(reason, "${truth.merges.size} merges not refused by $limits in:\n$shown")
            if (truth.aliases.isEmpty() && truth.depth > limits.depth) {
                assertNotNull(reason, "depth ${truth.depth} not refused by $limits in:\n$shown")
            }
            if (truth.tags.any { it != "!reset" && it != "!override" }) assertNotNull(reason, "a tag not refused in:\n$shown")
        }
        // The generator makes documents the parser reads, a good share of them refused for what they hold, not only for being damaged.
        assertTrue(read > 5_000 && refused > 1_000, "read $read, refused $refused")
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
        assertNull(refusal("---\n" + workflow + "\n---\nother: doc\n"))
    }

    @Test
    fun `at twenty anchors and aliases together the file is read, at twenty-one it is refused`() {
        assertNull(refusal(aliased(20)))
        assertEquals(anchors, refusal(aliased(21)))
        assertEquals(anchors, refusal("x: [&a 1, &b 2, &c 3]\ny: [" + "*a, ".repeat(18) + "]\n"))
        assertNull(refusal("x: [&a 1, &b 2]\ny: [" + "*a, ".repeat(18) + "]\n"))
        // Only a node that starts with the sign is one: inside a scalar it is text.
        assertNull(refusal("x: a&b *c&d\n" + "y: \"&a *b\"\n".repeat(30) + "z: '&a *b'\n".repeat(30)))
        assertEquals("it has more than 3 YAML anchors and aliases", refusal(aliased(4), YamlLimits(anchorsAndAliases = 3)))
        assertNull(refusal(aliased(150), YamlLimits(anchorsAndAliases = YamlGuard.NO_LIMIT, aliasWork = Long.MAX_VALUE)))
    }

    @Test
    fun `at twenty merge keys the file is read, at twenty-one it is refused, whatever the key is written as`() {
        val merge = { key: String, count: Int -> (1..count).joinToString("") { "k$it:\n  $key: {a: b}\n" } }
        listOf("<<", "\"<<\"", "'<<'", "\"\\x3c\\x3c\"", "\"\\u003c<\"", "\"<\\u003c\"", "\"\\x3c<\"").forEach { key ->
            assertNull(refusal(merge(key, 20)), key)
            assertEquals(merges, refusal(merge(key, 21)), key)
        }
        // A merge key spelled across two lines of a double-quoted scalar: the backslash joins them.
        assertEquals(merges, refusal((1..21).joinToString("") { "k$it:\n  ? \"<\\\n  <\"\n  : {a: b}\n" }))
        // What cannot decode to the two characters is no merge key.
        assertNull(refusal((1..30).joinToString("") { "k$it: [\"a\\n\", 'x', \"\", \"a b\", \"\\\\\", \"over\n  lines\"]\n" }))
        assertEquals("it has more than 1 merge keys (<<)", refusal("<<: {a: b}\n<<: {a: c}\n", YamlLimits(merges = 1)))
        assertEquals("it has more than 1 merge keys (<<)", refusal("a: {<<: 1}\nb: <<\n", YamlLimits(merges = 1)))
    }

    @Test
    fun `the cost of the merge keys and of the aliases is bounded by the entries of the file`() {
        val keys = { n: Int -> (0 until n).joinToString(",") { "k$it" } }
        // 19 merges of a map of 2,000 keys: 19 times 2,000 squared is 76,000,000, under the 100,000,000.
        val services = (1..19).joinToString("") { "  s$it:\n    <<: *big\n" }
        assertNull(refusal("x-big: &big {${keys(2_000)}}\nservices:\n$services"))
        assertEquals("its merge keys (<<) would copy too many entries", refusal("x-big: &big {${keys(2_400)}}\nservices:\n$services"))
        assertEquals("its merge keys (<<) would copy too many entries", refusal("x:\n  <<: {${keys(10_100)}}\n"))
        assertNull(refusal("x:\n  <<: {${keys(9_900)}}\n"))
        // Aliases of a node of 12,000 entries: 20 times 12,000 is 240,000, under the 250,000.
        assertNull(refusal("x: &a [" + "a,".repeat(12_000) + "]\ny: [" + "*a,".repeat(19) + "]\n"))
        assertEquals(
            "its YAML anchors and aliases would copy too many nodes",
            refusal("x: &a [" + "a,".repeat(13_000) + "]\ny: [" + "*a,".repeat(19) + "]\n"),
        )
        // No merge, no anchor, no cost: a file of a million entries is read.
        assertNull(refusal("x: [" + "a,".repeat(1_000_000) + "]\n"))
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
        assertNull(refusal("x: " + "[".repeat(15) + "]".repeat(15) + "\n"))
        assertEquals(depth, refusal("x: " + "[".repeat(16) + "]".repeat(16) + "\n"))
        assertEquals(depth, refusal("x: " + "{a: ".repeat(16) + "b" + "}".repeat(16) + "\n"))
        // The two kinds add up: 15 brackets and 2 block levels are 32.
        assertNull(refusal("a:\n  b: " + "[".repeat(15) + "]".repeat(15) + "\n"))
        assertEquals(depth, refusal("a:\n  b:\n    c: " + "[".repeat(15) + "]".repeat(15) + "\n"))
        // Closing a level frees it, and a stray closer is no level.
        assertNull(refusal("x: [" + "[a], ".repeat(40) + "]\n" + "]]\n"))
        assertNull(refusal((1..50).joinToString("") { "k$it:\n  a:\n    b:\n" }))
        assertEquals("it is nested more than 2 levels deep", refusal("a:\n  b:\n    c:\n", YamlLimits(depth = 2)))
    }

    @Test
    fun `a directive, a tag or an old line break is refused, a merge tag of compose is not`() {
        val directives = listOf("%TAG !e! tag:x,\n---\na: b\n", "%YAML 1.2\na: b\n", "a: b\n%YAML 1.2\n", "%\n")
        directives.forEach { assertEquals(directive, refusal(it), it) }
        listOf(
            "a: !x b\n", "a: !!str b\n", "a: !<tag:x> b\n", "a: [!x b]\n", "!x\na: b\n", "a: !\n", "a: !resetx null\n", "a: !overrid b\n",
            "a: !reset!x b\n", "a: ! b\n", "a: !" + "x".repeat(70_000) + " b\n",
        ).forEach { assertEquals(tag, refusal(it), it.take(20)) }
        assertNull(refusal("a: !reset null\nb: !override\n  c: d\ne: [!reset null, !override x]\nf: !reset\n"))
        listOf("\u0085", "\u2028", "\u2029").forEach {
            assertEquals(oldBreak, refusal("a: b${it}c: d\n"), it)
            assertEquals(oldBreak, refusal("a: |\n  text$it\n"), it)
            assertEquals(oldBreak, refusal("# comment$it\n"), it)
        }
        // A percent sign anywhere but the first column of a line is text, and the first column of a block scalar's text too.
        assertNull(refusal("a: 100%\nb: |\n  %TAG\nc: \"%YAML\"\nd: e%\n"))
        assertNull(refusal("--- |\n %text\n"))
    }

    @Test
    fun `block scalars, comments and quoted scalars hide what is in them, and no more`() {
        // The text of a block scalar is the lines indented past its key, blank ones included.
        assertNull(refusal("a: |\n  !x &y *z <<\n\n  %TAG [[[[\n      deeper: !x\n"))
        assertNull(refusal("- |\n  !x\n- >-\n  &y\n"))
        assertNull(refusal("- k: |\n    !x\n  l: !reset null\n"))
        assertNull(refusal("a:\n  b: |+\n      !x\n\n    \n      !y\n  c: d\n"))
        // The line that is not indented past the key is a node again.
        assertEquals(tag, refusal("a: |\n  text\nb: !x c\n"))
        assertEquals(tag, refusal("- k: |\n    text\n  l: !x c\n"))
        assertEquals(tag, refusal("a:\n  b: |\n    text\n  c: !x d\n"))
        assertEquals(tag, refusal("--- |\n text\n---\n!x a\n"))
        assertEquals(tag, refusal("a: |\n\ttext\n!x b\n"))
        // A block scalar's header may end in a comment, and a flow context has no block scalar: `|` is text there.
        assertNull(refusal("a: | # &x !y\n  text\n"))
        assertNull(refusal("a: [|x, >y]\n"))
        // A comment is a hash that follows a blank, or starts the line; the text of it is nothing.
        assertNull(refusal("a: b # !x &y *z <<\n# !x\n  # !x\nc: d\t# !x\n"))
        assertEquals(tag, refusal("a: b#c\nd: [#x, !y]\n"))
        assertNull(refusal("a: [#x, y#z]\n"))
        // A quoted scalar hides what is in it, over several lines, with its own escapes and its doubled quote.
        assertNull(refusal("a: \"x !y &z \\\" *w\\\\\"\nb: 'it''s !y'\nc: \"over\n  !x &y\n  lines\"\nd: 'over\n  !x\n  lines'\n"))
        assertEquals(tag, refusal("a: 'x'\nb: !x c\n"))
        assertEquals(tag, refusal("a: \"x\\\"\"\nb: !x c\n"))
        assertEquals(tag, refusal("a: 'x'''\nb: !x c\n"))
        assertEquals(tag, refusal("a: \"over\n lines\"\n!x b\n"))
        // A scalar is text, so a quote in the middle of one starts nothing.
        assertEquals(tag, refusal("a: it's\nb: !x c\n"))
        assertEquals(tag, refusal("a: say \"hi\nb: !x c\n"))
    }

    @Test
    fun `a plain scalar goes on over the lines that are indented past its key, and only those`() {
        // The next line is the scalar's own: the `'` and the `!` are text.
        assertNull(refusal("a: foo\n  'bar !x\n  &y *z\nb: c\n"))
        assertNull(refusal("a:\n  foo\n  bar !x\n"))
        assertNull(refusal("- foo\n  bar !x\n- baz\n"))
        assertNull(refusal("foo\nbar !x\n"))
        assertNull(refusal("a: [foo\n  'bar !x, b]\n"))
        assertNull(refusal("a: foo\n\n  bar !x\n"))
        // The next line is a node: the `!x` is a tag.
        assertEquals(tag, refusal("a: foo\n!x b\n"))
        assertEquals(tag, refusal("a:\n  b: foo\n  !x c\n"))
        assertEquals(tag, refusal("- foo\n- !x bar\n"))
        // A comment line ends a plain scalar.
        assertEquals(tag, refusal("a: foo\n  # c\n  !x bar\n"))
        // A key with a value that ends in a colon, a colon at the end of a line, and a colon not followed by a blank.
        assertEquals(tag, refusal("a:\n!x b\n"))
        assertNull(refusal("a:b: c\nd: e:f !x\n"))
        assertNull(refusal("a: http://x/y?z=1&w=2 !x\n"))
    }

    @Test
    fun `the indicators and the keys of every shape count as levels, and a node is read after each`() {
        assertEquals(tag, refusal("? !x a\n: b\n"))
        assertEquals(tag, refusal("? a\n: !x b\n"))
        assertEquals(tag, refusal("- ? a\n  : !x b\n"))
        assertEquals(tag, refusal("\"k\": !x b\n"))
        assertEquals(tag, refusal("'k': !x b\n"))
        assertEquals(tag, refusal("&a k: !x b\n"))
        assertEquals(tag, refusal("*a : !x b\n"))
        assertEquals(tag, refusal("[a]: !x b\n"))
        assertEquals(tag, refusal("{\"a\":!x b}\n"))
        assertEquals(tag, refusal("{a: 1, ? b, c: !x d}\n"))
        assertEquals(tag, refusal("[a, b: !x c]\n"))
        assertEquals(tag, refusal("[a,\n b]: !x c\n"))
        assertEquals(tag, refusal("- - - !x a\n"))
        assertEquals(tag, refusal("a:\n- !x b\n"))
        assertEquals(tag, refusal("-\n  !x a\n"))
        assertEquals(tag, refusal("a: &x !y b\n"))
        assertEquals(tag, refusal("a: !reset !x b\n"))
        assertEquals(tag, refusal("--- !x\na: b\n"))
        assertEquals(tag, refusal("... !x\n"))
        assertEquals(tag, refusal("a: b\n---\n!x c\n"))
        // `-x`, `?x` and `:x` are plain scalars, a lone `-` is an indicator.
        assertNull(refusal("a: -x\nb: ?x\nc: :x\n"))
        assertNull(refusal("-\n"))
        assertNull(refusal("a:\n  -\n"))
        // Anchors in different shapes: the count follows the nodes, not the lines.
        assertNull(refusal("x: &a\n  - &b\n  - &c [&d, &e]\n  - &f {g: &h}\n"))
    }

    @Test
    fun `lines end at a line feed, a carriage return or both, and the first line may open with a byte order mark`() {
        val tagged = { newline: String -> "a: |" + newline + "  text" + newline + "b: !x c" + newline }
        listOf("\n", "\r", "\r\n").forEach { assertEquals(tag, refusal(tagged(it)), it.length.toString() + it.hashCode()) }
        assertEquals(tag, refusal("\uFEFF!x a\n"))
        assertEquals(directive, refusal("\uFEFF%TAG !e! tag:x,\n"))
        assertNull(refusal(""))
        assertNull(refusal("\n\n\n"))
        assertNull(refusal("\uFEFF"))
        assertNull(refusal("a: b"))
    }

    @Test(timeout = 60_000)
    fun `the scan is linear, a megabyte of any shape is read in a fraction of a second`() {
        val shapes = listOf(
            "x: [" + "a,".repeat(500_000) + "]\n",
            "x:\n" + "  - a\n".repeat(160_000),
            (1..100_000).joinToString("") { "k$it: v\n" },
            "x: '" + "a ".repeat(500_000) + "'\n",
            "x: |\n" + "  line !x &y *z\n".repeat(60_000),
            "# " + "!x ".repeat(300_000) + "\n",
            "x: " + "&".repeat(500_000) + "\n",
            "x: [" + "!".repeat(500_000),
            "\n".repeat(900_000),
            "x: " + "a: ".repeat(300_000) + "\n",
        )
        shapes.forEach { text ->
            val started = System.nanoTime()
            YamlGuard.refusal(text, YamlLimits(anchorsAndAliases = YamlGuard.NO_LIMIT))
            assertTrue((System.nanoTime() - started) / 1_000_000 < 5_000, text.take(20))
        }
    }
}
