package ch.nokillswit.anubis

import ch.nokillswit.anubis.checks.BaseImageGap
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

/** What the Docker base-image check measures, over repos held in memory and Docker Hub held in a map. */
class BaseImageGapTest {
    private val repo = RepoRef.of("https://github.com/liveweird/flow")
    private val day = 86_400L
    private val year = 31_557_600.0
    private val start = Instant.parse("2026-06-01T00:00:00Z")
    private val digest = "sha256:${"ab".repeat(32)}"
    private val node = HubImage("library", "node")
    private val temurin = HubImage("library", "eclipse-temurin")

    private fun pushed(vararg tags: Pair<String, Long>): Map<String, Instant?> =
        tags.associate { (tag, days) -> tag to start.plusSeconds(days * day) }

    private fun hub() = FakeImageRegistry(
        mapOf(
            node to pushed("24.22.3-alpine" to 0, "24.24.0-alpine" to 30, "26.15.0-alpine" to 10, "26-alpine" to 11, "latest" to 40),
            temurin to pushed("21.0.13_9-jdk-noble" to 100, "21.0.13.1_2-jdk-noble" to 114, "26.0.2.1_1-jdk-noble" to 90),
        ),
    )

    private fun context(files: Map<String, String>): CheckContext =
        CheckContext(repo, LazyRepoSource(FakeWorkspace(mapOf(repo.name to MemoryTree(files))), repo))

    private fun measured(outcome: CheckOutcome): Map<String, Double> = outcome.measurements.associate { it.name to it.value }

    private fun lines(outcome: CheckOutcome): List<String> = outcome.findings.map { it.toString() }

    @Test
    fun `the base images of the Dockerfiles are measured once each, against Docker Hub, with the unpinned ones counted`() {
        val registry = hub()
        val check = BaseImageGap(registry)
        assertIs<ReadsRepo>(check)
        val outcome = check.run(
            context(
                mapOf(
                    "Dockerfile" to """
                        ARG BASE=eclipse-temurin:21.0.13_9-jdk-noble@$digest
                        FROM --platform=${'$'}BUILDPLATFORM node:24.22.3-alpine AS build
                        FROM scratch AS empty
                        FROM ${'$'}BASE AS app
                        FROM build
                    """.trimIndent(),
                    "ops/Dockerfile.dev" to "FROM node:24.22.3-alpine\n",
                    "ops/other.dockerfile" to "FROM node:26.15.0-alpine@$digest\n",
                    "fixtures/x/Dockerfile" to "FROM nothing:1\n",
                ),
            ),
        )
        // Temurin: its own line, pushed 14 days after it, is later than the highest line; node 24.22.3: 30 days; node 26.15.0 is current.
        assertEquals(
            mapOf(
                "libyears" to (14 + 30) * day / year, "majors_behind" to 2.0, "outdated" to 2.0, "dependencies" to 3.0, "unresolved" to 0.0,
                "unpinned" to 1.0,
            ),
            measured(outcome),
        )
        assertTrue(outcome.measurements.map { it.name }.containsAll(check.measures))
        assertEquals(
            listOf(
                "Dockerfile:2: node 24.22.3-alpine -> 24.24.0-alpine: 30 day(s) behind; 26.15.0-alpine is a new major",
                "Dockerfile:4: eclipse-temurin 21.0.13_9-jdk-noble -> 21.0.13.1_2-jdk-noble: 14 day(s) behind; " +
                    "26.0.2.1_1-jdk-noble is a new major",
                "Dockerfile:2: node:24.22.3-alpine has no sha256 digest: its tag can move",
            ),
            lines(outcome),
        )
        assertEquals(Provenance("docker-hub", "registry-v2"), outcome.provenance)
        assertEquals("base-image-gap", check.id.value)
        assertEquals(BaseImageGap.ID, check.id)
        // The target is in the line, a higher major only named beside it: the severity is the line's.
        assertEquals(listOf(Severity.LOW, Severity.LOW, Severity.LOW), outcome.findings.map { it.severity })
        assertEquals(setOf("tags library/node", "tags library/eclipse-temurin"), registry.asked.filter { it.startsWith("tags") }.toSet())
    }

    @Test
    fun `what cannot be placed is unresolved with a finding where it is named, and the rest is measured`() {
        val outcome = BaseImageGap(hub()).run(
            context(
                mapOf(
                    "Dockerfile" to """
                        ARG NODATE
                        FROM node:26.15.0-alpine@$digest
                        FROM ghcr.io/org/app:1.2.3
                        FROM node:latest
                        FROM node@$digest
                        FROM ${'$'}NODATE
                        FROM ghost/missing:1.0@$digest
                        FROM node:99.0.0-alpine
                    """.trimIndent(),
                    "empty/Dockerfile" to "# nothing here\nRUN true\n",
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
                "empty/Dockerfile: no FROM instruction: 1 dependency not measured",
                "Dockerfile:3: ghcr.io/org/app:1.2.3: a registry other than Docker Hub (ghcr.io) is not measured",
                "Dockerfile:4: node latest: the tag latest names no version this check can order",
                "Dockerfile:5: node@$digest: a digest with no tag names no version",
                "Dockerfile:6: \$NODATE: the build argument NODATE has no default",
                "Dockerfile:7: ghost/missing 1.0: Docker Hub has no public repository ghost/missing",
                "Dockerfile:8: node 99.0.0-alpine: Docker Hub lists no tag 99.0.0-alpine of library/node",
                "Dockerfile:3: ghcr.io/org/app:1.2.3 has no sha256 digest: its tag can move",
                "Dockerfile:4: node:latest has no sha256 digest: its tag can move",
                "Dockerfile:8: node:99.0.0-alpine has no sha256 digest: its tag can move",
            ),
            lines(outcome),
        )
    }

    @Test
    fun `a repo that builds only from its own stages and scratch measures zeros`() {
        val outcome = BaseImageGap(hub()).run(context(mapOf("Dockerfile" to "FROM scratch AS a\nFROM a\n")))
        assertEquals(
            mapOf(
                "libyears" to 0.0, "majors_behind" to 0.0, "outdated" to 0.0, "dependencies" to 0.0, "unresolved" to 0.0, "unpinned" to 0.0,
            ),
            measured(outcome),
        )
        assertEquals(emptyList(), outcome.findings)
        assertEquals(null, outcome.error)
        // A Dockerfile with no FROM alone is one skipped file, one unresolved.
        assertEquals(1.0, measured(BaseImageGap(hub()).run(context(mapOf("Dockerfile" to "RUN true")))).getValue("unresolved"))
    }

    @Test
    fun `a repo with nothing to measure, or nothing it can place, is an error and measures nothing`() {
        val check = BaseImageGap(hub())
        listOf(
            mapOf("README.md" to "") to "the repo has no Dockerfile",
            mapOf("sample-data/x/Dockerfile" to "FROM node:1") to "the repo has no Dockerfile",
            mapOf("Dockerfile" to "FROM ghcr.io/a/b:1\nFROM node:latest") to "none of its 2 base images can be placed",
            mapOf("Dockerfile" to "FROM ${'$'}X") to "none of its 1 base images can be placed",
        ).forEach { (files, reason) ->
            val outcome = check.run(context(files))
            assertEquals(reason, outcome.error)
            assertEquals(emptyList(), outcome.measurements)
            assertEquals(Provenance("docker-hub", "registry-v2"), outcome.provenance)
        }
    }

    @Test
    fun `more than 100 Dockerfiles, more than 20 distinct images or a file over the bound is an error, at the bound it is read`() {
        val check = BaseImageGap(hub())
        val files = { count: Int -> (1..count).associate { "d$it/Dockerfile" to "FROM node:26.15.0-alpine@$digest\n" } }
        assertEquals(null, check.run(context(files(100))).error)
        assertEquals("the repo has 101 Dockerfiles: over the 100 read", check.run(context(files(101))).error)
        val images = { count: Int -> mapOf("Dockerfile" to (1..count).joinToString("\n") { "FROM node:26.$it.0-alpine@$digest" }) }
        assertEquals(20, BaseImageGap.MAX_REFERENCES)
        assertEquals(null, check.run(context(images(20))).error)
        assertEquals("the Dockerfiles name more than 20 distinct images: over the 20 read", check.run(context(images(21))).error)
        val line = "FROM node:26.15.0-alpine@$digest\n"
        val atBound = line + "#".repeat(ManifestFiles.MAX_DOCKERFILE_BYTES - line.length)
        assertEquals(null, check.run(context(mapOf("Dockerfile" to atBound))).error)
        val over = check.run(context(mapOf("Dockerfile" to atBound + "#"))).error.orEmpty()
        assertEquals("Dockerfile is 524289 bytes, over the 524288 bytes read", over)
    }

    @Test
    fun `a registry that fails is an error, never a partial sum, and a list over the bound is one image's loss`() {
        val failing = BaseImageGap(FakeImageRegistry(failing = setOf(node)))
        val outcome = failing.run(context(mapOf("Dockerfile" to "FROM node:24.22.3-alpine@$digest\n")))
        assertEquals("registry-1.docker.io answered 503 for library/node", outcome.error)
        val registry = FakeImageRegistry(mapOf(node to pushed("24.22.3-alpine" to 0, "24.24.0-alpine" to 3)), failing = setOf(temurin))
        val twoImages = mapOf("Dockerfile" to "FROM eclipse-temurin:21-jdk@$digest\nFROM node:24.22.3-alpine@$digest\n")
        val broken = BaseImageGap(registry).run(context(twoImages))
        assertEquals("registry-1.docker.io answered 503 for library/eclipse-temurin", broken.error)
        assertEquals(emptyList(), broken.measurements)
        val big = BaseImageGap(FakeImageRegistry(mapOf(node to pushed("1.0" to 0)), overBound = setOf(node)))
        val oneLoss = big.run(context(mapOf("Dockerfile" to "FROM node:1.0@$digest\nFROM ghcr.io/a/b:1@$digest\n")))
        assertEquals("none of its 2 base images can be placed", oneLoss.error)
    }

    @Test
    fun `a gap whose target is a new major itself is worded and weighed as one`() {
        val outcome = BaseImageGap(hub()).run(context(mapOf("Dockerfile" to "FROM node:24.24.0-alpine@$digest\n")))
        assertEquals(listOf("Dockerfile:1: node 24.24.0-alpine -> 26.15.0-alpine: 0 day(s) behind, a new major version"), lines(outcome))
        assertEquals(listOf(Severity.MEDIUM), outcome.findings.map { it.severity })
        assertEquals(1.0, measured(outcome).getValue("majors_behind"))
    }

    @Test
    fun `two references that differ only in their digest are one dependency, unpinned when either is`() {
        val other = "sha256:${"cd".repeat(32)}"
        val outcome = BaseImageGap(hub()).run(
            context(
                mapOf(
                    "Dockerfile" to "FROM node:24.22.3-alpine@$digest\nFROM docker.io/library/node:24.22.3-alpine@$other\n" +
                        "FROM Docker.IO/library/node:24.22.3-alpine\nFROM node:26.15.0-alpine@$digest\n",
                    "ops/Dockerfile" to "FROM node:26.15.0-alpine@$other\nFROM ghcr.io/o/a:1@$digest\nFROM ghcr.io/o/a:1\n",
                ),
            ),
        )
        assertEquals(
            mapOf(
                "libyears" to 30 * day / year, "majors_behind" to 1.0, "outdated" to 1.0, "dependencies" to 3.0, "unresolved" to 1.0,
                "unpinned" to 2.0,
            ),
            measured(outcome),
        )
        assertEquals(
            listOf(
                "Dockerfile:1: node 24.22.3-alpine -> 24.24.0-alpine: 30 day(s) behind; 26.15.0-alpine is a new major",
                "ops/Dockerfile:2: ghcr.io/o/a:1@$digest: a registry other than Docker Hub (ghcr.io) is not measured",
                "Dockerfile:3: Docker.IO/library/node:24.22.3-alpine has no sha256 digest: its tag can move",
                "ops/Dockerfile:3: ghcr.io/o/a:1 has no sha256 digest: its tag can move",
            ),
            lines(outcome),
        )
    }

    @Test
    fun `a Dockerfile BuildKit would not read is the check's error, naming the file, never a skipped file`() {
        listOf(
            "FROM node:24.22.3-alpine\nRUN cat <<EOF\nnever closed\n" to "a heredoc is never closed",
            "# escape=x\nFROM node:24.22.3-alpine\n" to "the escape directive is neither a backslash nor a backtick",
            "# escape=`\n# escape=\\\nFROM node:24.22.3-alpine\n" to "the escape directive is given twice",
        ).forEach { (text, reason) ->
            val files = mapOf("Dockerfile" to "FROM node:26.15.0-alpine@$digest\n", "ops/Dockerfile" to text)
            val outcome = BaseImageGap(hub()).run(context(files))
            assertEquals("ops/Dockerfile: the Dockerfile cannot be read ($reason)", outcome.error, text)
            assertEquals(emptyList(), outcome.measurements)
        }
        // A path with an escape sequence is plain in the error.
        val plain = BaseImageGap(hub()).run(context(mapOf("a\u001b[2J\u202E/Dockerfile" to "RUN cat <<EOF\n")))
        assertEquals("a [2J /Dockerfile: the Dockerfile cannot be read (a heredoc is never closed)", plain.error)
    }

    @Test
    fun `the 21st distinct image is refused before the rest of the files are read`() {
        val twentyOne = (1..21).joinToString("\n") { "FROM node:26.$it.0-alpine@$digest" }
        val huge = "#".repeat(ManifestFiles.MAX_DOCKERFILE_BYTES + 1)
        val outcome = BaseImageGap(hub()).run(context(mapOf("a/Dockerfile" to twentyOne, "b/Dockerfile" to huge)))
        assertEquals("the Dockerfiles name more than 20 distinct images: over the 20 read", outcome.error)
        assertEquals(emptyList(), outcome.measurements)
    }
}
