package ch.nokillswit.anubis

import ch.nokillswit.anubis.checks.BaseImage
import ch.nokillswit.anubis.checks.ComposeFile
import ch.nokillswit.anubis.checks.ComposeFiles
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The images a compose file's services run, read as YAML and never run. */
class ComposeFilesTest {
    private fun parse(text: String): ComposeFile = ComposeFiles.parse(text.trimIndent())

    private fun named(reference: String, line: Int) = BaseImage.Named(reference, line)

    private fun unknown(written: String, reason: String, line: Int) = BaseImage.Unknown(written, reason, line)

    private val dollar = '$'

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
            listOf(named("postgres:18.2-alpine@sha256:abc", 4), named("redis:8.2", 13), named("axllent/mailpit:v1.29", 18)),
            file.images,
        )
    }

    @Test
    fun `compose substitutes as compose does, with every variable unset`() {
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
            ),
            file.images,
        )
    }

    @Test
    fun `an image that is no text, is empty, holds white space or is over 1 KiB is unknown, unread`() {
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
            """,
        )
        assertEquals(
            listOf(
                unknown("", "the image is not text", 3),
                unknown("", "the image is not text", 5),
                unknown("", "the image is empty", 7),
                unknown("node:1 ", "the image holds white space", 9),
                unknown(big.take(1024), "the reference is over 1 KiB", 11),
                unknown("node:1\n", "the image holds white space", 13),
                unknown("node:${dollar}{BIG:-${"y".repeat(1100)}}".take(1024), "the reference is over 1 KiB", 16),
            ),
            file.images,
        )
    }

    @Test
    fun `a file with no services names no image and is no problem`() {
        listOf("name: only\n", "services:\n", "services: {}\n", "include:\n  - other.yaml\n", "volumes:\n  data:\n").forEach {
            assertEquals(ComposeFile(emptyList(), null), ComposeFiles.parse(it), it)
        }
        // A service that is not a mapping names nothing.
        assertEquals(ComposeFile(emptyList(), null), parse("services:\n  a: text\n  b:\n  c: [x]\n"))
    }

    @Test
    fun `a file that is not a compose file is a problem with one line of reason and no image`() {
        listOf(
            "services: [a" to "it is not valid YAML, or has more than 20 aliases",
            "services:\n  a:\n    image: node:1\n  a:\n    image: node:2\n" to "it is not valid YAML, or has more than 20 aliases",
            "" to "it is not valid YAML, or has more than 20 aliases",
            "- a\n- b\n" to "its top level is not a mapping",
            "just text\n" to "its top level is not a mapping",
            "services: text\n" to "its services are not a mapping",
            "services:\n  - node\n" to "its services are not a mapping",
        ).forEach { (text, reason) ->
            assertEquals(ComposeFile(emptyList(), reason), ComposeFiles.parse(text), text)
        }
    }

    @Test
    fun `anchors and merge keys are read, up to twenty aliases, and no more`() {
        val head = "x-common: &common\n  restart: always\nservices:\n"
        val services = { count: Int -> (1..count).joinToString("") { "  s$it:\n    <<: *common\n    image: node:$it\n" } }
        val atBound = ComposeFiles.parse(head + services(19))
        assertEquals(null, atBound.problem)
        assertEquals(19, atBound.images.size)
        assertEquals(named("node:19", 60), atBound.images.last())
        val over = ComposeFiles.parse(head + services(21))
        assertEquals(ComposeFile(emptyList(), "it is not valid YAML, or has more than 20 aliases"), over)
        // An alias as the image itself is the text it names, where it is anchored.
        assertEquals(listOf(named("node:24", 1)), parse("x: &i node:24\nservices:\n  a:\n    image: *i\n").images)
        // An image that comes in through a merge key.
        val merged = parse("x: &b\n  image: node:24\nservices:\n  a:\n    <<: *b\n  c:\n    <<: *b\n    build: .\n")
        assertEquals(listOf(named("node:24", 2)), merged.images)
    }

    @Test(timeout = 30_000)
    fun `a billion laughs is refused before it grows`() {
        val laughs = buildString {
            append("l0: &l0 [lol, lol, lol, lol, lol, lol, lol, lol, lol]\n")
            (1..9).forEach { n -> append("l$n: &l$n [${(1..9).joinToString(", ") { "*l${n - 1}" }}]\n") }
            append("services:\n  a:\n    image: node:1\n    x: *l9\n")
        }
        assertEquals(ComposeFile(emptyList(), "it is not valid YAML, or has more than 20 aliases"), ComposeFiles.parse(laughs))
    }

    @Test(timeout = 60_000)
    fun `a huge scalar, a deep nesting and thousands of services are read in bounded time`() {
        val started = System.nanoTime()
        val huge = ComposeFiles.parse("services:\n  a:\n    image: ${"x".repeat(500 * 1024)}\n")
        assertEquals(listOf("the reference is over 1 KiB"), huge.images.map { (it as BaseImage.Unknown).reason })
        val many = ComposeFiles.parse("services:\n" + (1..10_000).joinToString("") { "  s$it:\n    image: node:$it\n" })
        assertEquals(10_000, many.images.size)
        val millis = (System.nanoTime() - started) / 1_000_000
        assertTrue(millis < 20_000, "$millis ms")
    }

    @Test(timeout = 60_000)
    fun `nesting thousands deep is a problem or a read, never a crash`() {
        val flow = ComposeFiles.parse("services: " + "[".repeat(200_000) + "]".repeat(200_000))
        assertEquals(ComposeFile(emptyList(), "it is nested too deeply to read"), flow)
        val inline = ComposeFiles.parse("services:\n" + "- ".repeat(200_000) + "x\n")
        assertEquals(emptyList(), inline.images)
        val blockMaps = ComposeFiles.parse((0 until 600).joinToString("\n") { " ".repeat(it) + "k$it:" })
        assertTrue(blockMaps.images.isEmpty())
    }

    @Test(timeout = 30_000)
    fun `text built to make the substitution backtrack is read in linear time`() {
        val bomb = "${dollar}{a-".repeat(1000)
        val started = System.nanoTime()
        val nodes = listOf(bomb, "node:${dollar}{a-$bomb", "${dollar}${dollar}${dollar}${dollar}${dollar}")
        val file = parse("services:\n" + nodes.withIndex().joinToString("") { (i, image) -> "  s$i:\n    image: \"$image\"\n" })
        assertEquals(3, file.images.size)
        assertTrue(file.images.all { it is BaseImage.Unknown })
        // Within the bound, a brace that is never closed leaves the text as it is, an expression the reference is refused for.
        val within = "${dollar}{a-".repeat(250)
        assertEquals(
            listOf(unknown(within, "the reference is an expression", 3)),
            parse("services:\n  a:\n    image: \"$within\"\n").images,
        )
        assertTrue((System.nanoTime() - started) / 1_000_000 < 5000)
    }
}
