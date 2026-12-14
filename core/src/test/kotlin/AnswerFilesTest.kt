package ch.nokillswit.anubis

import kotlinx.serialization.SerializationException
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** The canned answers as files (`fixtures/answers`, `fixtures/README.md`): they load, belong to a fixture repo, and a typo fails. */
class AnswerFilesTest {
    @Test
    fun `the clock and every registry's answers load, in the order of their files`() {
        assertEquals(Instant.parse("2026-12-07T12:00:00Z"), AnswerFiles.now())
        assertEquals(
            listOf("v9.11.0-rc-1", "v8.14.4", "v9.10.1", "v9.9.3", "v8.14.0", "v7.6.0"),
            AnswerFiles.releases().getValue("gradle/gradle").map { it.tag },
        )
        assertEquals(listOf(true, false), AnswerFiles.releases().getValue("actions/checkout").take(2).map { it.prerelease })
        assertEquals(4, AnswerFiles.maven().size)
        assertEquals(listOf("2.3.0", "3.5.0", "3.6.2"), AnswerFiles.maven().entries.first().value.keys.toList())
        assertEquals("20.0.0", AnswerFiles.npm().getValue("react").latest)
        assertEquals(listOf("react", "react-dom", "@playwright/test", "typescript", "vite"), AnswerFiles.npm().keys.toList())
        assertEquals(4, AnswerFiles.images().size)
    }

    @Test
    fun `a directory of answers is a fixture repo's, and holds nothing but its GitHub file`() {
        val repos = Goldens.repos()
        AnswerFiles.repoFiles().forEach { (repo, files) ->
            assertTrue(repo in repos, "$repo has answers and is no fixture repo")
            assertEquals(listOf(AnswerFiles.GITHUB), files, repo)
        }
    }

    @Test
    fun `a repo's answers are its builds, bumps and runs, and a repo with no file has none`() {
        val neglected = AnswerFiles.repo("neglected")
        assertEquals(listOf(100L, 110L, 120L), neglected.builds)
        assertEquals(listOf(45L, 3L), neglected.bumps)
        assertEquals(6, neglected.completed?.count)
        assertEquals(setOf(5), neglected.completed?.failed)
        val none = AnswerFiles.repo("docs-only")
        assertEquals(emptyList(), none.builds)
        assertEquals(emptyList(), none.bumps)
        assertEquals(null, none.completed)
    }

    @Test
    fun `a key nobody reads is an error, not a silent default`() {
        assertFailsWith<SerializationException> { Json.decodeFromString<RepoAnswers>("""{"bump": [1]}""") }
        val series = """{"count": 1, "hours": 1, "rerun": [1], "fail": [1]}"""
        assertFailsWith<SerializationException> { Json.decodeFromString<RunSeries>(series) }
    }
}
