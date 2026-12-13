package ch.nokillswit.anubis

import ch.nokillswit.anubis.facts.FactDetector
import ch.nokillswit.anubis.model.Limits
import ch.nokillswit.anubis.model.RepoFile
import ch.nokillswit.anubis.model.RepoTree
import ch.nokillswit.anubis.model.RepoUnreadable
import ch.nokillswit.anubis.model.Trait
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** How the fact detector reads files: the bound that fails first is the one it reaches first, however the reads are batched. */
class FactDetectorReadsTest {
    private val upload = "name: ci\njobs:\n  r:\n    steps:\n      - uses: actions/upload-artifact@v4\n" +
        "        with:\n          name: anubis-reports\n"

    /** The facts of [files], or the refusal, the same with a batch of one byte (no read runs ahead) and with the default. */
    private fun detect(vararg files: Pair<String, String>, limits: Limits = Limits()): Result<Set<Trait>> {
        val single = runCatching { FactDetector.detect(MemoryTree(mapOf(*files)), limits, batchBytes = 1).traits }
        val batched = runCatching { FactDetector.detect(MemoryTree(mapOf(*files)), limits).traits }
        assertEquals(single.exceptionOrNull()?.message, batched.exceptionOrNull()?.message)
        assertEquals(single.getOrNull(), batched.getOrNull())
        return batched
    }

    private fun refusal(vararg files: Pair<String, String>, limits: Limits = Limits()): String? {
        val failure = detect(*files, limits = limits).exceptionOrNull()
        assertTrue(failure == null || failure is RepoUnreadable)
        return failure?.message
    }

    @Test
    fun `a manifest that is no JSON is reported before a later one that is too large`() {
        val big = "x".repeat(20)
        val tight = Limits(maxReadBytes = 10)
        assertEquals("a/package.json is not valid JSON", refusal("a/package.json" to "{", "b/package.json" to big, limits = tight))
        assertEquals("b/package.json is larger than 10 bytes", refusal("a/package.json" to "{}", "b/package.json" to big, limits = tight))
    }

    @Test
    fun `a file too large is reported before the count of reads, and the count before a later manifest that is no JSON`() {
        val big = "x".repeat(20)
        val over = refusal("a/package.json" to "{}", "b/package.json" to big, limits = Limits(maxReadBytes = 10, maxReads = 1))
        assertEquals("b/package.json is larger than 10 bytes", over)
        val count = refusal("a/package.json" to "{}", "b/package.json" to "{}", "c/package.json" to "{", limits = Limits(maxReads = 2))
        assertEquals("reading the repo takes more than 2 file reads", count)
        val parse = refusal("a/package.json" to "{}", "b/package.json" to "{", "c/package.json" to "{}", limits = Limits(maxReads = 2))
        assertEquals("b/package.json is not valid JSON", parse)
    }

    @Test
    fun `reads are counted across the manifests, the build files, the workflows and the specs, in that order`() {
        val files = arrayOf(
            "package.json" to "{}", "build.gradle.kts" to "plugins {}", ".github/workflows/ci.yml" to "name: ci\n",
            ".github/workflows/r.yml" to upload, "openapi.yaml" to "openapi: 3.0.0",
        )
        assertEquals("reading the repo takes more than 3 file reads", refusal(*files, limits = Limits(maxReads = 3)))
        assertEquals("reading the repo takes more than 4 file reads", refusal(*files, limits = Limits(maxReads = 4)))
        assertEquals(null, refusal(*files, limits = Limits(maxReads = 5)))
    }

    @Test
    fun `a search that stops at its first match does not read, or refuse, the files after it`() {
        val tight = Limits(maxReadBytes = 10)
        val ktor = detect("gradle/libs.versions.toml" to "io.ktor", "build.gradle.kts" to "x".repeat(50), limits = tight)
        assertTrue(Trait.KTOR in ktor.getOrThrow())
        val later = detect("gradle/libs.versions.toml" to "clikt = 1", "build.gradle.kts" to "x".repeat(50), limits = tight)
        assertEquals("build.gradle.kts is larger than 10 bytes", later.exceptionOrNull()?.message)
        val reports = detect(".github/workflows/a.yml" to upload, ".github/workflows/b.yml" to upload, limits = Limits(maxReads = 1))
        assertTrue(Trait.CI_REPORTS in reports.getOrThrow())
        val none = detect(".github/workflows/a.yml" to "name: a\n", ".github/workflows/b.yml" to upload, limits = Limits(maxReads = 1))
        assertEquals("reading the repo takes more than 1 file reads", none.exceptionOrNull()?.message)
    }

    @Test
    fun `whole files are read in batches, a file that is only cut is read alone, and an empty workflow is not read`() {
        val files = mapOf(
            "a/package.json" to "{}", "b/package.json" to "{}", "c/package.json" to "{}",
            ".github/workflows/a.yml" to "name: a\n", ".github/workflows/b.yml" to "x".repeat(200),
            ".github/workflows/c.yml" to "name: c\n", ".github/workflows/empty.yml" to "",
        )
        val tree = BatchRecordingTree(MemoryTree(files))
        FactDetector.detect(tree, Limits(maxReadBytes = 100))
        assertEquals(listOf(3, 1, 1), tree.batches)
        val two = BatchRecordingTree(MemoryTree(files))
        FactDetector.detect(two, Limits(maxReadBytes = 100), batchBytes = 4)
        assertEquals(listOf(2, 1, 1, 1), two.batches)
        val capped = BatchRecordingTree(MemoryTree(files))
        assertFailsWith<RepoUnreadable> { FactDetector.detect(capped, Limits(maxReadBytes = 100, maxReads = 2)) }
        assertEquals(listOf(2), capped.batches)
    }

    @Test
    fun `a spec over the head is read alone, a small one in a batch with the specs after it`() {
        val spec = "openapi: 3.0.0\n"
        val files = mapOf(
            "a/openapi.yaml" to spec, "b/openapi.yaml" to spec, "d/openapi.yaml" to spec,
            "c/openapi.yaml" to "# ${"x".repeat(5000)}\n$spec",
        )
        val tree = BatchRecordingTree(MemoryTree(files))
        assertEquals(listOf("a/openapi.yaml", "b/openapi.yaml", "d/openapi.yaml"), FactDetector.detect(tree).openApiSpecs)
        assertEquals(listOf(2, 1), tree.batches)
    }

    @Test
    fun `a listed file that is only cut and cannot be read is RepoUnreadable`() {
        val tree = object : RepoTree {
            override val commit: String? = null
            override val files = listOf(RepoFile(".github/workflows/ci.yml", 200))
            override val links = emptyMap<String, String>()
            override fun head(path: String, maxBytes: Int): String? = null
        }
        val refused = assertFailsWith<RepoUnreadable> { FactDetector.detect(tree, Limits(maxReadBytes = 100)) }
        assertEquals(".github/workflows/ci.yml is listed but cannot be read", refused.message)
    }
}
