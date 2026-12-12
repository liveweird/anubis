package ch.nokillswit.anubis

import ch.nokillswit.anubis.checks.BaseImage
import ch.nokillswit.anubis.checks.ComposeFile
import ch.nokillswit.anubis.checks.ComposeFiles
import ch.nokillswit.anubis.checks.ComposeImage
import ch.nokillswit.anubis.checks.ManifestFiles
import ch.nokillswit.anubis.checks.YamlGuard
import ch.nokillswit.anubis.checks.YamlLimits
import com.charleskorn.kaml.AnchorsAndAliases
import com.charleskorn.kaml.Yaml
import com.charleskorn.kaml.YamlConfiguration
import com.charleskorn.kaml.YamlNode
import java.lang.management.ManagementFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The images a compose file's services run, read as YAML and never run. */
class ComposeFilesTest {
    private fun parse(text: String): ComposeFile = ComposeFiles.parse(text.trimIndent())

    private fun named(reference: String, line: Int) = BaseImage.Named(reference, line)

    private fun unknown(written: String, reason: String, line: Int) = BaseImage.Unknown(written, reason, line)

    private val dollar = '$'

    private val notYaml = "it is not valid YAML"

    @Test
    fun `the image of every service is read with its line, and a service that builds its own, or names none, is not`() {
        val file = parse(
            """
            name: stack
            services:
              db:
                image: postgres:18.2-alpine@sha256:abc
                ports: ["5432:5432"]
              web:
                build: .
                image: stack-web:dev
              api:
                build:
                  context: ./api
              worker:
                image: "redis:8.2"
              cache:
              idle:
                profiles: [debug]
              mail:
                image: 'axllent/mailpit:v1.29'
            volumes:
              data:
            """,
        )
        assertEquals(null, file.problem)
        assertEquals(
            listOf(
                ComposeImage("db", named("postgres:18.2-alpine@sha256:abc", 4)),
                ComposeImage("worker", named("redis:8.2", 13)),
                ComposeImage("mail", named("axllent/mailpit:v1.29", 18)),
            ),
            file.images,
        )
        assertEquals(setOf("web", "api"), file.builders)
    }

    @Test
    fun `compose substitutes as compose does, with every variable unset, and an empty default is a value`() {
        val file = parse(
            """
            services:
              a: { image: "node:${dollar}{NODE_TAG:-24-alpine}" }
              b: { image: "node:${dollar}{NODE_TAG-24}" }
              c: { image: "node:${dollar}NODE_TAG" }
              d: { image: "node:${dollar}{NODE_TAG}" }
              e: { image: "node:${dollar}{NODE_TAG:?set the tag}" }
              f: { image: "node:${dollar}{NODE_TAG?set the tag}" }
              g: { image: "node:${dollar}${dollar}1" }
              h: { image: "${dollar}{REGISTRY:-docker.io}/library/${dollar}{IMAGE:-node}:${dollar}{TAG:-24}" }
              i: { image: "node:${dollar}{TAG:-${dollar}{OTHER}}" }
              j: { image: "node:${dollar}{TAG:+x}" }
              k: { image: "node:${dollar}{TAG:" }
              l: { image: "${dollar}{REGISTRY:-}postgres:16" }
              m: { image: "${dollar}{REGISTRY-}postgres:16" }
              n: { image: "${dollar}{REGISTRY:-}" }
              o: { image: "postgres:${dollar}{TAG:-}" }
            """,
        )
        val noDefault = { name: String -> "the variable $name has no default here" }
        assertEquals(
            listOf(
                named("node:24-alpine", 2),
                named("node:24", 3),
                unknown("node:${dollar}NODE_TAG", noDefault("NODE_TAG"), 4),
                unknown("node:${dollar}{NODE_TAG}", noDefault("NODE_TAG"), 5),
                unknown("node:${dollar}{NODE_TAG:?set the tag}", noDefault("NODE_TAG"), 6),
                unknown("node:${dollar}{NODE_TAG?set the tag}", noDefault("NODE_TAG"), 7),
                unknown("node:${dollar}${dollar}1", "the reference is an expression", 8),
                named("docker.io/library/node:24", 9),
                unknown("node:${dollar}{TAG:-${dollar}{OTHER}}", "the reference is an expression", 10),
                unknown("node:${dollar}{TAG:+x}", "the reference is an expression", 11),
                unknown("node:${dollar}{TAG:", "the reference is an expression", 12),
                // An empty default is the empty string, not a missing value: the reference is what is left, as compose has it.
                named("postgres:16", 13),
                named("postgres:16", 14),
                unknown("${dollar}{REGISTRY:-}", "the reference is empty or partial", 15),
                named("postgres:", 16),
            ),
            file.bases,
        )
    }

    @Test
    fun `an image that is no text, is empty, holds white space or is over 1 KiB is unknown, unread, and each has a label`() {
        val big = "x".repeat(1025)
        val file = parse(
            """
            services:
              a:
                image:
              b:
                image: ["node:1"]
              c:
                image: ""
              d:
                image: "node:1 "
              e:
                image: "${big}"
              f:
                image: |
                  node:1
              g:
                image: "node:${dollar}{BIG:-${"y".repeat(1100)}}"
              h:
                image: " "
            """,
        )
        assertEquals(
            listOf(
                unknown("(not text)", "the image is not text", 3),
                unknown("(not text)", "the image is not text", 5),
                unknown("\"\"", "the image is empty", 7),
                unknown("node:1 ", "the image holds white space", 9),
                unknown(big.take(1024), "the reference is over 1 KiB", 11),
                unknown("node:1\n", "the image holds white space", 13),
                unknown("node:${dollar}{BIG:-${"y".repeat(1100)}}".take(1024), "the reference is over 1 KiB", 16),
                unknown("\" \"", "the image is empty", 18),
            ),
            file.bases,
        )
        // A null image and an empty one are two dependencies, with two labels, never one blank one.
        assertTrue(file.bases.filterIsInstance<BaseImage.Unknown>().all { it.written.isNotBlank() })
    }

    @Test
    fun `a file with no services names no image and is no problem`() {
        listOf("name: only\n", "services:\n", "services: {}\n", "include:\n  - other.yaml\n", "volumes:\n  data:\n").forEach {
            assertEquals(ComposeFile(emptyList()), ComposeFiles.parse(it), it)
        }
        // A service that is not a mapping names nothing.
        assertEquals(ComposeFile(emptyList()), parse("services:\n  a: text\n  b:\n  c: [x]\n"))
    }

    @Test
    fun `a file that is not a compose file is a problem with one line of reason and no image`() {
        listOf(
            "services: [a" to notYaml,
            "services:\n  a:\n    image: node:1\n  a:\n    image: node:2\n" to notYaml,
            "" to notYaml,
            "- a\n- b\n" to "its top level is not a mapping",
            "just text\n" to "its top level is not a mapping",
            "services: text\n" to "its services are not a mapping",
            "services:\n  - node\n" to "its services are not a mapping",
        ).forEach { (text, reason) ->
            assertEquals(ComposeFile(emptyList(), problem = reason), ComposeFiles.parse(text), text)
        }
    }

    @Test
    fun `anchors and merge keys are read, up to twenty anchors and aliases together, and no more`() {
        val head = "x-common: &common\n  restart: always\nservices:\n"
        val services = { count: Int -> (1..count).joinToString("") { "  s$it:\n    <<: *common\n    image: node:$it\n" } }
        val atBound = ComposeFiles.parse(head + services(19))
        assertEquals(null, atBound.problem)
        assertEquals(19, atBound.images.size)
        assertEquals(named("node:19", 60), atBound.bases.last())
        val over = ComposeFiles.parse(head + services(20))
        assertEquals(ComposeFile(emptyList(), problem = "it has more than 20 YAML anchors and aliases"), over)
        // An alias as the image itself is the text it names, where it is anchored.
        assertEquals(listOf(named("node:24", 1)), parse("x: &i node:24\nservices:\n  a:\n    image: *i\n").bases)
        // An image that comes in through a merge key.
        val merged = parse("x: &b\n  image: node:24\nservices:\n  a:\n    <<: *b\n  c:\n    <<: *b\n    build: .\n")
        assertEquals(listOf(named("node:24", 2)), merged.bases)
    }

    @Test
    fun `a billion laughs is refused before it grows`() {
        val laughs = buildString {
            append("l0: &l0 [lol, lol, lol, lol, lol, lol, lol, lol, lol]\n")
            (1..9).forEach { n -> append("l$n: &l$n [${(1..9).joinToString(", ") { "*l${n - 1}" }}]\n") }
            append("services:\n  a:\n    image: node:1\n    x: *l9\n")
        }
        assertEquals(ComposeFile(emptyList(), problem = "it has more than 20 YAML anchors and aliases"), ComposeFiles.parse(laughs))
    }

    @Test
    fun `compose's merge tags are read, and any other tag, or a directive, refuses the file`() {
        val file = parse(
            """
            services:
              a: !override
                image: node:1
              b: !reset null
              c:
                build: !reset null
                image: node:3
              d:
                image: !override node:4
              e:
                image: !reset null
              f:
                build: !override .
                image: node:6
              g: !reset
                image: node:7
            """,
        )
        assertEquals(null, file.problem)
        assertEquals(listOf("a" to "node:1", "c" to "node:3", "d" to "node:4"),
            file.images.map { it.service to (it.base as BaseImage.Named).reference })
        assertEquals(setOf("f"), file.builders)
        assertEquals(listOf(null), listOf(parse("services: !reset null\n").problem))
        assertEquals(ComposeFile(emptyList()), parse("services: !override {}\n"))
        val tag = "it has an explicit YAML tag"
        listOf("services: !!map {}\n", "--- !!map\nservices: {}\n",
            "services:\n  a: !x\n    image: node:1\n", "services:\n  a: !<tag:x> {}\n").forEach {
            assertEquals(ComposeFile(emptyList(), problem = tag), ComposeFiles.parse(it), it)
        }
        listOf("%TAG !e! tag:x,\n---\nservices: {}\n", "%YAML 1.2\n---\nservices: {}\n", "%YAML 1.1\n---\nservices: {}\n").forEach {
            assertEquals(ComposeFile(emptyList(), problem = "it has a YAML directive (%TAG or %YAML)"), ComposeFiles.parse(it), it)
        }
        // A version the engine does not know, and a directive with no document after it, are not YAML to it.
        listOf("%YAML 2.0\n---\nservices: {}\n", "%YAML 1.1\nservices: {}\n").forEach {
            assertEquals(ComposeFile(emptyList(), problem = notYaml), ComposeFiles.parse(it), it)
        }
    }

    @Test
    fun `a service that extends another is not measured, and nor is one that builds in a file of its own`() {
        val file = parse(
            """
            services:
              base:
                image: node:1
              web:
                extends:
                  service: base
                image: node:2
              api:
                extends: !reset null
                image: node:3
            """,
        )
        assertEquals(listOf("base", "api"), file.images.map { it.service })
        assertEquals(setOf("web"), file.builders)
    }

    @Test
    fun `a file of several documents is a problem, a known limit, as kaml reads exactly one`() {
        val several = ComposeFiles.parse("services:\n  a:\n    image: node:1\n---\nservices:\n  a:\n    image: node:2\n")
        assertEquals(ComposeFile(emptyList(), problem = notYaml), several)
    }

    @Test
    fun `whatever the parser throws is one problem, never a crash`() {
        val text = "services:\n  a:\n    image: node:1\n"
        listOf<Throwable>(IllegalStateException("x"), IllegalArgumentException("y"), RuntimeException("z"),
            java.io.IOException("w")).forEach { thrown ->
            assertEquals(ComposeFile(emptyList(), problem = notYaml), ComposeFiles.parse(text) { throw thrown }, thrown.toString())
        }
        assertEquals(ComposeFile(emptyList(), problem = "it is nested too deeply to read"),
            ComposeFiles.parse(text) { throw StackOverflowError() })
        val parsed = ComposeFiles.parse(text) { _: String -> Yaml.default.parseToYamlNode(text) }
        assertEquals(listOf(named("node:1", 3)), parsed.bases)
    }

    @Test
    fun `characters and texts no YAML has are a problem, whatever exception the engine raises`() {
        listOf(
            "services:\n  a:\n    image: node:1\u0000\n",
            "services:\n  a:\n    image: node:1\u0007\n",
            "# \u001b[2J\nservices:\n  a:\n    image: node:1\n",
            "services:\n  a:\n    image: node:1\u007f\n",
            "services:\n  a:\n    image: node:1\uFFFE\n",
            // The shortest text that makes the engine raise an exception of its own: a quoted scalar cut by the end of a collection.
            "e:\n  s: [2\n\"]l",
            "a: [\"x\n\"]b\n",
            // A file in UTF-16 read as text: NULs between the letters.
            String(("services:\n  a:\n    image: node:1\n").toByteArray(Charsets.UTF_16LE), Charsets.ISO_8859_1),
        ).forEach { text ->
            assertEquals(ComposeFile(emptyList(), problem = notYaml), ComposeFiles.parse(text), text.take(20))
        }
    }

    @Test
    fun `a huge scalar and thousands of services are read, a nesting past the limit is refused, in bounded time`() {
        val started = System.nanoTime()
        val huge = ComposeFiles.parse("services:\n  a:\n    image: ${"x".repeat(60 * 1024)}\n")
        assertEquals(listOf("the reference is over 1 KiB"), huge.bases.map { (it as BaseImage.Unknown).reason })
        val many = ComposeFiles.parse("services:\n" + (1..1_000).joinToString("") { "  s$it:\n    image: node:$it\n" })
        assertEquals(1_000, many.images.size)
        val nested = "it is nested more than 32 levels deep"
        // Lines of 60 KB: the guard refuses a line over 64 KiB before it counts anything.
        assertEquals(ComposeFile(emptyList(), problem = nested),
            ComposeFiles.parse("services: " + "[".repeat(30_000) + "]".repeat(30_000)))
        assertEquals(ComposeFile(emptyList(), problem = nested), ComposeFiles.parse("services:\n" + "- ".repeat(30_000) + "x\n"))
        assertEquals(ComposeFile(emptyList(), problem = "it has a line over 65,536 characters"),
            ComposeFiles.parse("services: " + "[".repeat(200_000) + "]".repeat(200_000)))
        assertEquals(ComposeFile(emptyList(), problem = "it has a map of more than 1000 entries"),
            ComposeFiles.parse("services:\n" + (1..1_001).joinToString("") { "  s$it:\n    image: node:$it\n" }))
        assertEquals(ComposeFile(emptyList(), problem = nested),
            ComposeFiles.parse((0 until 600).joinToString("\n") { " ".repeat(it) + "k$it:" }))
        // A backstop only: what the guard promises is a bound on the work it counts, not on the time of a machine.
        assertTrue((System.nanoTime() - started) / 1_000_000 < 20_000)
    }

    @Test
    fun `text built to make the substitution backtrack is read in linear time`() {
        val bomb = "${dollar}{a-".repeat(1000)
        val started = System.nanoTime()
        val nodes = listOf(bomb, "node:${dollar}{a-$bomb", "${dollar}${dollar}${dollar}${dollar}${dollar}")
        val file = parse("services:\n" + nodes.withIndex().joinToString("") { (i, image) -> "  s$i:\n    image: \"$image\"\n" })
        assertEquals(3, file.images.size)
        assertTrue(file.bases.all { it is BaseImage.Unknown })
        // Within the bound, a brace that is never closed leaves the text as it is, an expression the reference is refused for.
        val within = "${dollar}{a-".repeat(250)
        assertEquals(
            listOf(unknown(within, "the reference is an expression", 3)),
            parse("services:\n  a:\n    image: \"$within\"\n").bases,
        )
        assertTrue((System.nanoTime() - started) / 1_000_000 < 20_000)
    }

    // The worst shapes the guard lets through, within the byte bound, measured: time and the heap the parser's tree holds.

    private val reader = Yaml(configuration = YamlConfiguration(anchorsAndAliases = AnchorsAndAliases.Permitted(maxAliasCount = 20u)))

    private fun alphabet(i: Int) = "" + ('a' + i % 26) + ('a' + i / 26 % 26) + ('a' + i / 676 % 26)

    private val threads = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean

    /**
     * The time (ms) and the megabytes this thread allocates to read [text], and whether the file was read at all. What is
     * allocated is more than the tree holds at its largest, so a bound on it bounds the heap.
     */
    private fun measure(text: String): Triple<Long, Long, Boolean> {
        assertTrue(text.toByteArray().size <= ManifestFiles.MAX_COMPOSE_BYTES, "${text.length} bytes is over the bound")
        var held: YamlNode? = null
        val before = threads.getThreadAllocatedBytes(Thread.currentThread().id)
        val started = System.nanoTime()
        val file = ComposeFiles.parse(text) { reader.parseToYamlNode(it).also { node -> held = node } }
        val millis = (System.nanoTime() - started) / 1_000_000
        val megabytes = (threads.getThreadAllocatedBytes(Thread.currentThread().id) - before) / (1024 * 1024)
        assertTrue(held != null || file.problem != null)
        return Triple(millis, megabytes, file.problem == null && held != null)
    }

    /** [count] items of [depth] brackets each, in a list. */
    private fun deepItems(count: Int, depth: Int) = List(count) { "[".repeat(depth) + "]".repeat(depth) }.joinToString(",")

    @Test(timeout = 120_000)
    fun `the worst shapes the guard allows are read within its estimates, allocating under 256 MB`() {
        val bound = ManifestFiles.MAX_COMPOSE_BYTES
        val shapes = linkedMapOf(
            // 19 aliases of the widest node that the budget of nodes lets through.
            "aliases of a wide node" to "x: &a [" + "a,".repeat(14_000) + "]\ny: [" + "*a,".repeat(19) + "]\n",
            // The reviewer's: 19 aliases of a node of many items that are 14 levels deep themselves.
            "aliases of a node of 800 items 14 deep" to "x: &a [${deepItems(800, 14)}]\ny: [" + "*a,".repeat(19) + "]\n",
            // One merge of the most keys a map may hold, `<<` counted.
            "one merge of 998 keys" to "x:\n  <<: {" + (0 until 998).joinToString(",") { alphabet(it) } + "}\n",
            // A list of the same map 19 times, and of 10 distinct maps, merged in one key.
            "19 aliases of a map of 52 keys in one merge" to
                "x: &m {" + (0 until 52).joinToString(",") { alphabet(it) } + "}\ny:\n  <<: [" + "*m, ".repeat(18) + "*m]\n",
            "10 maps of 99 keys in one merge" to (0 until 10).joinToString("") { j ->
                "m$j: &m$j {" + (0 until 99).joinToString(",") { alphabet(j * 99 + it) } + "}\n"
            } + "y:\n  <<: [" + (0 until 10).joinToString(", ") { "*m$it" } + "]\n",
            // 19 merges of one anchored map: each service holds the map's 990 entries and its own two.
            "19 merges of a map of 990 keys" to "x-big: &big {" + (0 until 990).joinToString(",") { alphabet(it) } + "}\nservices:\n" +
                (1..19).joinToString("") { "  s$it:\n    <<: *big\n    image: node:$it\n" },
            // The most work: a map of the most keys that all collide in kaml's hash map, copied by 19 aliases.
            "19 aliases of 998 colliding keys" to YamlShapes.collidingMap("x", 998, 1, "m") + "y: [" + "*m, ".repeat(18) + "*m]\n",
            "a wide flow list 31 brackets deep" to "x: " + "[".repeat(31) + "a,".repeat((bound - 80) / 2) + "]".repeat(31) + "\n",
            "a wide flow list under 29 block levels" to (0 until 29).joinToString("") { " ".repeat(it) + "k$it:\n" } +
                " ".repeat(29) + "w: [" + "a,".repeat((bound - 1_000) / 2) + "]\n",
            "nine anchors in each other over a wide list" to
                "x: " + (1..9).joinToString("") { "&a$it [" } + "a,".repeat(20_000) + "]".repeat(9) + "\n",
            "a map of the most keys" to "x: {" + (0 until 1_000).joinToString(",") { alphabet(it) } + "}\n",
            "the most services" to "services:\n" + (1..1_000).joinToString("") { "  s$it:\n    image: node:$it\n" },
            // The review's shapes that pass: behind glued comments, which a scan of the text took for words.
            "aliases of a node behind glued comments" to YamlShapes.hiddenAliases(10_000),
            "19 maps merged behind glued comments" to YamlShapes.hiddenMerges(52),
        )
        shapes.forEach { (label, text) ->
            val (millis, megabytes, read) = measure(text)
            assertTrue(read, "$label is refused")
            // What the guard counted of it is within every limit it holds a file to: that is what makes the cost bounded.
            val counted = YamlGuard.walk(text, YamlLimits())
            assertTrue(counted.bytes <= YamlGuard.MAX_BYTES && counted.mapWork <= YamlGuard.MAX_MAP_WORK, label)
            // What is allocated is two to three times what the tree holds at its largest: the guard's own budget is 64 MiB of tree.
            assertTrue(megabytes < 256, "$label allocates $megabytes MB")
            // Only a backstop: the machine's speed is not what the guard bounds.
            assertTrue(millis < 20_000, "$label took $millis ms")
        }
    }

    @Test(timeout = 60_000)
    fun `the shapes a step past the limits are refused before kaml builds anything`() {
        val bound = ManifestFiles.MAX_COMPOSE_BYTES
        val nodes = "would build too many nodes"
        val entries = "a map of more than 1000 entries"
        val shapes = mapOf(
            "aliases of a wider node" to
                ("x: &a [" + "a,".repeat(16_000) + "]\ny: [" + "*a,".repeat(19) + "]\n" to nodes),
            "aliases of 900 items 14 deep" to
                ("x: &a [${deepItems(900, 14)}]\ny: [" + "*a,".repeat(19) + "]\n" to nodes),
            "nine anchors in each other over a wider list" to
                ("x: " + (1..9).joinToString("") { "&a$it [" } + "a,".repeat(25_000) + "]".repeat(9) + "\n" to nodes),
            "one merge of more keys" to
                ("x:\n  <<: {" + (0 until 1_000).joinToString(",") { alphabet(it) } + "}\n" to entries),
            "19 aliases of a wider map in one merge" to
                ("x: &m {" + (0 until 53).joinToString(",") { alphabet(it) } + "}\ny:\n  <<: [" + "*m, ".repeat(18) + "*m]\n" to entries),
            "19 merges of a wider map" to ("x-big: &big {" + (0 until 1_000).joinToString(",") { alphabet(it) } + "}\nservices:\n" +
                (1..19).joinToString("") { "  s$it:\n    <<: *big\n    image: node:$it\n" } to entries),
            "a map of more keys" to ("x: {" + (0 until 1_001).joinToString(",") { alphabet(it) } + "}\n" to entries),
            "more services" to ("services:\n" + (1..1_001).joinToString("") { "  s$it:\n    image: node:$it\n" } to entries),
            "a map of colliding keys, kaml's worst" to (YamlShapes.collidingMap("x", 1_001, 1) to entries),
            "a map of far more colliding keys" to (YamlShapes.collidingMap("x", 3_000, 1) to entries),
            // Inside the cap of each map, the work of building all of them and their copies is over the bound: 8 maps of 990 keys
            // in a list, copied by 15 aliases, 16 copies of 7,840,000 units.
            "copies of maps that are each within the cap" to ("x: &a [" + (1..8).joinToString(",") { j ->
                "{" + (0 until 990).joinToString(",") { alphabet(it) + j } + "}"
            } + "]\ny: [" + "*a,".repeat(15) + "*a]\n" to "would cost too much to build"),
            "21 aliases" to ("x: &a [a]\ny: [" + "*a,".repeat(20) + "]\n" to "more than 20 YAML anchors"),
            "33 levels" to ((0 until 33).joinToString("") { " ".repeat(it) + "k$it:\n" } to "more than 32 levels"),
            "aliases behind glued comments" to (YamlShapes.hiddenAliases(15_000) to nodes),
            "merges behind glued comments" to (YamlShapes.hiddenMerges(53) to entries),
            "closers the parser never sees" to (YamlShapes.unseenClosers(3, 1_000) to "more than 32 levels"),
            "700 brackets over a wide list" to
                ("x: " + "[".repeat(700) + "a,".repeat((bound - 2_000) / 2) + "]".repeat(700) + "\n" to "more than 32 levels"),
            "a line of 64 KiB and a character" to ("x: " + "a".repeat(64 * 1024 - 2) + "\n" to "a line over 65,536 characters"),
        )
        shapes.forEach { (label, shape) ->
            val (text, reason) = shape
            val file = ComposeFiles.parse(text) { error("$label was given to the parser") }
            assertTrue(reason in file.problem.orEmpty(), "$label: ${file.problem}")
            assertNull(file.images.firstOrNull())
        }
    }

    @Test
    fun `the largest compose file is 64 KiB`() {
        assertEquals(64 * 1024, ManifestFiles.MAX_COMPOSE_BYTES)
    }
}
