package ch.nokillswit.anubis

import ch.nokillswit.anubis.checks.ComposeImageGap
import ch.nokillswit.anubis.checks.ManifestFiles
import ch.nokillswit.anubis.engine.LazyRepoSource
import ch.nokillswit.anubis.model.CheckContext
import ch.nokillswit.anubis.model.CheckOutcome
import ch.nokillswit.anubis.model.Provenance
import ch.nokillswit.anubis.model.ReadsRepo
import ch.nokillswit.anubis.model.RepoRef
import ch.nokillswit.anubis.model.Severity
import ch.nokillswit.anubis.registry.HubImage
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** What the compose-image check measures, over repos held in memory and Docker Hub held in a map. */
class ComposeImageGapTest {
    private val repo = RepoRef.of("https://github.com/liveweird/flow")
    private val day = 86_400L
    private val year = 31_557_600.0
    private val start = Instant.parse("2026-06-01T00:00:00Z")
    private val digest = "sha256:${"ab".repeat(32)}"
    private val dollar = '$'
    private val postgres = HubImage("library", "postgres")
    private val mailpit = HubImage("axllent", "mailpit")

    private fun pushed(vararg tags: Pair<String, Long>): Map<String, Instant?> =
        tags.associate { (tag, days) -> tag to start.plusSeconds(days * day) }

    private fun hub() = FakeImageRegistry(
        mapOf(
            postgres to pushed("17.5-alpine" to 0, "17.6-alpine" to 40, "18.2-alpine" to 30, "18-alpine" to 31, "latest" to 40),
            mailpit to pushed("v1.27.0" to 0, "v1.29.1" to 60, "v1.29.0" to 50),
        ),
    )

    private fun context(files: Map<String, String>): CheckContext =
        CheckContext(repo, LazyRepoSource(FakeWorkspace(mapOf(repo.name to MemoryTree(files))), repo))

    /** A compose file of one service per image, the `image:` of the first on line 3, of the next two lines on. */
    private fun services(vararg images: String): String =
        "services:\n" + images.withIndex().joinToString("") { (i, image) -> "  s$i:\n    image: $image\n" }

    private fun measured(outcome: CheckOutcome): Map<String, Double> = outcome.measurements.associate { it.name to it.value }

    private fun lines(outcome: CheckOutcome): List<String> = outcome.findings.map { it.toString() }

    @Test
    fun `the images of the compose files are measured once each, against Docker Hub, with the unpinned ones counted`() {
        val registry = hub()
        val check = ComposeImageGap(registry)
        assertIs<ReadsRepo>(check)
        val outcome = check.run(
            context(
                mapOf(
                    "compose.yaml" to """
                        services:
                          db:
                            image: postgres:${dollar}{PG_TAG:-17.5-alpine}@$digest
                          web:
                            build: .
                            image: flow-web:dev
                          mail:
                            image: axllent/mailpit:v1.27.0
                    """.trimIndent(),
                    "e2e/compose.sso.yaml" to services("postgres:17.5-alpine", "postgres:18.2-alpine@$digest"),
                    "ops/docker-compose.yml" to "services:\n  db:\n    image: library/postgres:17.5-alpine@sha256:${"cd".repeat(32)}\n",
                    "fixtures/x/compose.yaml" to "services:\n  a:\n    image: nothing:1\n",
                ),
            ),
        )
        // Postgres 17.5: its own line's 17.6, pushed 40 days after it, is later than the 18 line's; mailpit: 60 days; 18.2 is current.
        assertEquals(
            mapOf(
                "libyears" to (40 + 60) * day / year, "majors_behind" to 1.0, "outdated" to 2.0, "dependencies" to 3.0, "unresolved" to 0.0,
                "unpinned" to 2.0,
            ),
            measured(outcome),
        )
        assertTrue(outcome.measurements.map { it.name }.containsAll(check.measures))
        assertEquals(
            listOf(
                "compose.yaml:8: axllent/mailpit v1.27.0 -> v1.29.1: 60 day(s) behind",
                "compose.yaml:3: postgres 17.5-alpine -> 17.6-alpine: 40 day(s) behind; 18.2-alpine is a new major",
                "e2e/compose.sso.yaml:3: postgres:17.5-alpine has no sha256 digest: its tag can move",
                "compose.yaml:8: axllent/mailpit:v1.27.0 has no sha256 digest: its tag can move",
            ),
            lines(outcome),
        )
        assertEquals(Provenance("docker-hub", "registry-v2"), outcome.provenance)
        assertEquals("compose-image-gap", check.id.value)
        assertEquals(ComposeImageGap.ID, check.id)
        assertEquals(listOf(Severity.LOW, Severity.LOW, Severity.LOW, Severity.LOW), outcome.findings.map { it.severity })
        assertEquals(setOf("tags library/postgres", "tags axllent/mailpit"), registry.asked.filter { it.startsWith("tags") }.toSet())
    }

    @Test
    fun `what cannot be placed is unresolved with a finding where it is named, and the rest is measured`() {
        val outcome = ComposeImageGap(hub()).run(
            context(
                mapOf(
                    "compose.yaml" to """
                        services:
                          a:
                            image: postgres:18.2-alpine@$digest
                          b:
                            image: ghcr.io/org/app:1.2.3
                          c:
                            image: postgres:latest
                          d:
                            image: postgres@$digest
                          e:
                            image: ${dollar}{REGISTRY}/app:1
                          f:
                            image: ghost/missing:1.0@$digest
                          g:
                            image: postgres:99.0-alpine
                          h:
                            image: ${dollar}{TAG:?the tag}
                    """.trimIndent(),
                    "docs/compose.dev.yaml" to "services:\n  a:\n    build: .\n",
                ),
            ),
        )
        assertEquals(
            mapOf(
                "libyears" to 0.0, "majors_behind" to 0.0, "outdated" to 0.0, "dependencies" to 8.0, "unresolved" to 7.0, "unpinned" to 3.0,
            ),
            measured(outcome),
        )
        assertEquals(
            listOf(
                "compose.yaml:5: ghcr.io/org/app:1.2.3: a registry other than Docker Hub (ghcr.io) is not measured",
                "compose.yaml:7: postgres latest: the tag latest names no version this check can order",
                "compose.yaml:9: postgres@$digest: a digest with no tag names no version",
                "compose.yaml:11: ${dollar}{REGISTRY}/app:1: the variable REGISTRY has no default here",
                "compose.yaml:13: ghost/missing 1.0: Docker Hub has no public repository ghost/missing",
                "compose.yaml:15: postgres 99.0-alpine: Docker Hub lists no tag 99.0-alpine of library/postgres",
                "compose.yaml:17: ${dollar}{TAG:?the tag}: the variable TAG has no default here",
                "compose.yaml:5: ghcr.io/org/app:1.2.3 has no sha256 digest: its tag can move",
                "compose.yaml:7: postgres:latest has no sha256 digest: its tag can move",
                "compose.yaml:15: postgres:99.0-alpine has no sha256 digest: its tag can move",
            ),
            lines(outcome),
        )
    }

    @Test
    fun `a repo whose services all build their own, or that names no service, measures zeros`() {
        val zeros = mapOf(
            "libyears" to 0.0, "majors_behind" to 0.0, "outdated" to 0.0, "dependencies" to 0.0, "unresolved" to 0.0, "unpinned" to 0.0,
        )
        listOf(
            "services:\n  a:\n    build: .\n    image: mine:dev\n  b:\n    build:\n      context: .\n",
            "include:\n  - other.yaml\n",
            "name: nothing\nvolumes:\n  data:\n",
            "services:\n  a:\n    profiles: [debug]\n",
        ).forEach { text ->
            val outcome = ComposeImageGap(hub()).run(context(mapOf("compose.yaml" to text)))
            assertEquals(zeros, measured(outcome), text)
            assertEquals(emptyList(), outcome.findings)
            assertEquals(null, outcome.error)
        }
    }

    @Test
    fun `a repo with nothing to measure, or nothing it can place, is an error and measures nothing`() {
        val check = ComposeImageGap(hub())
        listOf(
            mapOf("README.md" to "") to "the repo has no compose file",
            mapOf("sample-data/x/compose.yaml" to "services:\n  a:\n    image: node:1\n") to "the repo has no compose file",
            mapOf("Dockerfile" to "FROM node:1") to "the repo has no compose file",
            mapOf("compose.yaml" to "services:\n  a:\n    image: ghcr.io/a/b:1\n  b:\n    image: node:latest\n") to
                "none of its 2 images can be placed",
            mapOf("compose.yaml" to "services:\n  a:\n    image: ${dollar}X\n") to "none of its 1 images can be placed",
        ).forEach { (files, reason) ->
            val outcome = check.run(context(files))
            assertEquals(reason, outcome.error)
            assertEquals(emptyList(), outcome.measurements)
            assertEquals(Provenance("docker-hub", "registry-v2"), outcome.provenance)
        }
    }

    @Test
    fun `more than 100 compose files, more than 20 distinct images or a file over the bound is an error, at the bound it is read`() {
        val check = ComposeImageGap(hub())
        val image = "services:\n  a:\n    image: postgres:18.2-alpine@$digest\n"
        val files = { count: Int -> (1..count).associate { "d$it/compose.yaml" to image } }
        assertEquals(null, check.run(context(files(100))).error)
        assertEquals("the repo has 101 compose files: over the 100 read", check.run(context(files(101))).error)
        val images = { count: Int ->
            mapOf("compose.yaml" to "services:\n" + (1..count).joinToString("") { "  s$it:\n    image: postgres:18.$it-alpine@$digest\n" })
        }
        assertEquals(20, ComposeImageGap.MAX_REFERENCES)
        assertEquals(null, check.run(context(images(20))).error)
        assertEquals("the compose files name more than 20 distinct images: over the 20 read", check.run(context(images(21))).error)
        val atBound = image + "#".repeat(ManifestFiles.MAX_COMPOSE_BYTES - image.length)
        assertEquals(null, check.run(context(mapOf("compose.yaml" to atBound))).error)
        val over = check.run(context(mapOf("compose.yaml" to atBound + "#"))).error.orEmpty()
        assertEquals("compose.yaml is 65537 bytes, over the 65536 bytes read", over)
    }

    @Test
    fun `a registry that fails is an error, never a partial sum, and a list over the bound is one image's loss`() {
        val image = "services:\n  a:\n    image: postgres:17.5-alpine@$digest\n  b:\n    image: axllent/mailpit:v1.27.0@$digest\n"
        val failing = ComposeImageGap(FakeImageRegistry(failing = setOf(postgres)))
        assertEquals("registry-1.docker.io answered 503 for library/postgres", failing.run(context(mapOf("compose.yaml" to image))).error)
        val partly = ComposeImageGap(FakeImageRegistry(mapOf(mailpit to pushed("v1.27.0" to 0, "v1.29.1" to 3)), failing = setOf(postgres)))
        val broken = partly.run(context(mapOf("compose.yaml" to image)))
        assertEquals("registry-1.docker.io answered 503 for library/postgres", broken.error)
        assertEquals(emptyList(), broken.measurements)
        val big = ComposeImageGap(FakeImageRegistry(mapOf(postgres to pushed("17.5-alpine" to 0)), overBound = setOf(postgres)))
        val oneLoss = big.run(context(mapOf("compose.yaml" to services("postgres:17.5-alpine", "ghcr.io/a/b:1"))))
        assertEquals("none of its 2 images can be placed", oneLoss.error)
    }

    @Test
    fun `a gap whose target is a new major itself is worded and weighed as one`() {
        val outcome = ComposeImageGap(hub()).run(context(mapOf("compose.yaml" to services("postgres:17.6-alpine@$digest"))))
        assertEquals(listOf("compose.yaml:3: postgres 17.6-alpine -> 18.2-alpine: 0 day(s) behind, a new major version"), lines(outcome))
        assertEquals(listOf(Severity.MEDIUM), outcome.findings.map { it.severity })
        assertEquals(1.0, measured(outcome).getValue("majors_behind"))
    }

    @Test
    fun `two references that differ only in their digest or in how the image is spelled are one dependency`() {
        val other = "sha256:${"cd".repeat(32)}"
        val outcome = ComposeImageGap(hub()).run(
            context(
                mapOf(
                    "compose.yaml" to services(
                        "postgres:17.5-alpine@$digest", "docker.io/library/postgres:17.5-alpine@$other",
                        "Docker.IO/library/postgres:17.5-alpine", "ghcr.io/o/a:1@$digest", "ghcr.io/o/a:1",
                    ),
                ),
            ),
        )
        assertEquals(
            mapOf(
                "libyears" to 40 * day / year, "majors_behind" to 1.0, "outdated" to 1.0, "dependencies" to 2.0, "unresolved" to 1.0,
                "unpinned" to 2.0,
            ),
            measured(outcome),
        )
        assertEquals(
            listOf(
                "compose.yaml:3: postgres 17.5-alpine -> 17.6-alpine: 40 day(s) behind; 18.2-alpine is a new major",
                "compose.yaml:9: ghcr.io/o/a:1@$digest: a registry other than Docker Hub (ghcr.io) is not measured",
                "compose.yaml:7: Docker.IO/library/postgres:17.5-alpine has no sha256 digest: its tag can move",
                "compose.yaml:11: ghcr.io/o/a:1 has no sha256 digest: its tag can move",
            ),
            lines(outcome),
        )
    }

    @Test
    fun `a compose file that cannot be read is the check's error, naming the file, whatever else the repo holds`() {
        val good = "services:\n  a:\n    image: postgres:18.2-alpine@$digest\n"
        listOf(
            "services:\n  a:\n    image: postgres:17.5-alpine\n  a:\n    image: postgres:17.6-alpine\n" to "it is not valid YAML",
            "- just\n- a list\n" to "its top level is not a mapping",
            "" to "it is not valid YAML",
            "services: [not, a, mapping]\n" to "its services are not a mapping",
            "%TAG !e! tag:x,\n---\nservices: {}\n" to "it has a YAML directive (%TAG or %YAML)",
            "services:\n  a: !x\n    image: node:1\n" to "it has an explicit YAML tag",
            "x: &a [a]\ny: [" + "*a,".repeat(20) + "]\n" to "it has more than 20 YAML anchors and aliases",
            "services: " + "[".repeat(40) + "]".repeat(40) + "\n" to "it is nested more than 32 levels deep",
            "services:\n  a:\n    image: node:1\u0000\n" to "it is not valid YAML",
        ).forEach { (text, reason) ->
            val outcome = ComposeImageGap(hub()).run(context(mapOf("compose.yaml" to good, "ops/compose.x.yaml" to text)))
            assertEquals("ops/compose.x.yaml: the compose file cannot be read ($reason)", outcome.error, text.take(20))
            assertEquals(emptyList(), outcome.measurements)
            assertEquals(emptyList(), outcome.findings)
            assertEquals(Provenance("docker-hub", "registry-v2"), outcome.provenance)
        }
    }

    @Test
    fun `a path with an escape sequence in the error is plain, with the control characters and the bidirectional marks as spaces`() {
        val outcome = ComposeImageGap(hub()).run(context(mapOf("evil\u001b[2J\u0007\u202E/compose.yaml" to "- not\n- a mapping\n")))
        assertEquals("evil [2J  /compose.yaml: the compose file cannot be read (its top level is not a mapping)", outcome.error)
    }

    @Test
    fun `the 21st distinct image is refused as it is met, in a later file too`() {
        val twentyOne = "services:\n" + (1..21).joinToString("") { "  s$it:\n    image: postgres:18.$it-alpine@$digest\n" }
        val outcome = ComposeImageGap(hub()).run(context(mapOf("a/compose.yaml" to twentyOne, "b/compose.yaml" to services("node:1"))))
        assertEquals("the compose files name more than 20 distinct images: over the 20 read", outcome.error)
        assertEquals(emptyList(), outcome.measurements)
        val spread = ComposeImageGap(hub()).run(
            context(
                mapOf(
                    "a/compose.yaml" to "services:\n" + (1..20).joinToString("") { "  s$it:\n    image: postgres:18.$it-alpine@$digest\n" },
                    "b/compose.yaml" to services("mailpit:1"),
                ),
            ),
        )
        assertEquals("the compose files name more than 20 distinct images: over the 20 read", spread.error)
    }

    @Test
    fun `a service that builds, or extends another, in a file of its directory is not measured in an override file`() {
        val outcome = ComposeImageGap(hub()).run(
            context(
                mapOf(
                    "compose.yaml" to
                        "services:\n  web:\n    build: .\n  api:\n    extends:\n      service: base\n" +
                        "  db:\n    image: postgres:17.5-alpine\n",
                    "compose.override.yaml" to
                        "services:\n  web:\n    image: stack/web:1\n  api:\n    image: stack/api:1\n" +
                        "  db:\n    image: postgres:18.2-alpine\n",
                    "ops/compose.yaml" to "services:\n  web:\n    image: axllent/mailpit:v1.27.0\n",
                ),
            ),
        )
        assertEquals(null, outcome.error)
        // The override's web and api are the base file's builds; db is an image of both files; ops/ is another directory.
        assertEquals(3.0, measured(outcome).getValue("dependencies"))
        assertEquals(
            setOf("postgres:17.5-alpine", "postgres:18.2-alpine", "axllent/mailpit:v1.27.0"),
            lines(outcome).filter { "no sha256 digest" in it }.map { it.substringAfter(": ").substringBefore(" has") }.toSet(),
        )
    }

    @Test
    fun `an empty default of compose is a value, so the registry-less reference is measured`() {
        val outcome = ComposeImageGap(hub()).run(
            context(mapOf("compose.yaml" to services("${dollar}{REGISTRY:-}postgres:17.5-alpine@$digest",
                "${dollar}{REGISTRY-}postgres:17.5-alpine"))),
        )
        assertEquals(null, outcome.error)
        assertEquals(mapOf("dependencies" to 1.0, "unresolved" to 0.0, "outdated" to 1.0),
            measured(outcome).filterKeys { it in setOf("dependencies", "unresolved", "outdated") })
    }

    @Test
    fun `a null image and an empty image are two unresolved dependencies, each with a label`() {
        val outcome = ComposeImageGap(hub()).run(
            context(mapOf("compose.yaml" to services("\"\"", "postgres:18.2-alpine@$digest") + "  n:\n    image:\n")))
        assertEquals(null, outcome.error)
        assertEquals(3.0, measured(outcome).getValue("dependencies"))
        assertEquals(2.0, measured(outcome).getValue("unresolved"))
        assertEquals(
            listOf(
                "compose.yaml:3: \"\": the image is empty",
                "compose.yaml:7: (not text): the image is not text",
            ),
            lines(outcome),
        )
    }

    @Test(timeout = 60_000)
    fun `hostile files are an error naming the file, in bounded time, never a crash or a long wait`() {
        val bound = ManifestFiles.MAX_COMPOSE_BYTES
        val aliases = "x: &a postgres:17.5-alpine\nservices:\n" + (1..30).joinToString("") { "  s$it:\n    image: *a\n" }
        val deep = "services: " + "[".repeat(60_000)
        val bombs = "services:\n  a:\n    image: \"${"${dollar}{a-".repeat(1000)}\"\n"
        val merges = "x:\n  <<: {" + (0 until 1_001).joinToString(",") { "k" + it.toString(36) } + "}\n"
        val tags = "%TAG !e! tag:x," + "p".repeat(30_000) + "\n---\nx: [" + "!e!a a,".repeat(5_000) + "]\n"
        listOf(aliases to "it has more than 20 YAML anchors and aliases", deep to "it is nested more than 32 levels deep",
            merges to "it has a map of more than 1000 entries",
            tags to "it has a YAML directive").forEach { (text, reason) ->
            assertTrue(text.length <= bound)
            val outcome = ComposeImageGap(hub()).run(context(
                mapOf("a/compose.yaml" to services("postgres:17.5-alpine"), "b/compose.yaml" to text)))
            assertTrue(reason in outcome.error.orEmpty(), "${outcome.error}")
        }
        val read = ComposeImageGap(hub()).run(context(
            mapOf("a/compose.yaml" to services("postgres:17.5-alpine@$digest"), "b/compose.yaml" to bombs)))
        assertEquals(null, read.error)
        assertEquals(2.0, measured(read).getValue("dependencies"))
        val huge = "services:\n  a:\n    image: ${"x".repeat(bound)}\n"
        val outcome = ComposeImageGap(hub()).run(context(mapOf("compose.yaml" to huge)))
        assertEquals("compose.yaml is ${huge.length} bytes, over the $bound bytes read", outcome.error)
    }
}
