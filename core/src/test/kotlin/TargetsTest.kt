package ch.nokillswit.anubis

import ch.nokillswit.anubis.manifest.ManifestException
import ch.nokillswit.anubis.manifest.Targets
import ch.nokillswit.anubis.model.RepoRef
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** The targets file (DESIGN.md §5.5): the eight siblings the repo ships, and every way a list of repos can be refused. */
class TargetsTest {
    private val tmp: Path = Files.createTempDirectory("anubis-targets")

    @AfterTest
    fun `remove the temporary directory`() {
        tmp.toFile().deleteRecursively()
    }

    private fun refusal(text: String): String = assertFailsWith<ManifestException> { Targets.parse(text, "t.yaml") }.message.orEmpty()

    private fun targets(vararg urls: String) = "repos:\n" + urls.joinToString("") { "  - { url: $it }\n" }

    private val eight = listOf("lettuce", "toadie", "covenant", "flow", "astrolabe", "astrid", "adder", "hammurabi")
        .map { RepoRef.of("https://github.com/liveweird/$it") }

    @Test
    fun `the built-in targets are the eight siblings in DESIGN order, and are the repo's own targets file`() {
        assertEquals(eight, Targets.builtIn())
        val own = Targets.fromFile(Path.of(System.getProperty("repo.root"), Targets.FILE))
        assertEquals(eight, own)
        assertEquals(eight.map { it.name }, own.map { it.name })
    }

    @Test
    fun `a list is read in file order`() {
        val repos = Targets.parse(targets("https://github.com/o/b", "https://github.com/o/a"), "t.yaml")
        assertEquals(listOf("b", "a"), repos.map { it.name })
        assertEquals(listOf("https://github.com/o/b", "https://github.com/o/a"), repos.map { it.address })
    }

    @Test
    fun `a file is read from a path, and the messages name that path`() {
        val file = tmp.resolve("mine.yaml").also { it.writeText(targets("https://github.com/o/a")) }
        assertEquals(listOf(RepoRef.of("https://github.com/o/a")), Targets.fromFile(file))
        val broken = tmp.resolve("broken.yaml").also { it.writeText("repos: []\n") }
        assertEquals(
            "$broken: repos must list at least one repository",
            assertFailsWith<ManifestException> { Targets.fromFile(broken) }.message,
        )
    }

    @Test
    fun `a file that is missing, a directory, or not text is refused naming it`() {
        val missing = tmp.resolve("absent.yaml")
        fun unreadable(file: Path) = assertTrue(
            assertFailsWith<ManifestException> { Targets.fromFile(file) }.message.orEmpty().startsWith("$file: cannot be read: "),
        )
        unreadable(missing)
        unreadable(tmp.resolve("dir").also { it.createDirectories() })
        unreadable(tmp.resolve("binary.yaml").also { Files.write(it, byteArrayOf(0x72, 0x3a, 0xC3.toByte(), 0x28)) })
    }

    @Test
    fun `an unknown key, a missing or empty list and a wrong shape are refused naming the file`() {
        assertTrue(refusal("repos:\n  - { url: https://github.com/o/a, packs: [docs.v1] }\n").startsWith("t.yaml: "))
        assertTrue(refusal("repositories:\n  - { url: https://github.com/o/a }\n").startsWith("t.yaml: "))
        assertTrue(refusal("repos:\n  - { link: https://github.com/o/a }\n").startsWith("t.yaml: "))
        assertTrue(refusal("repos:\n  - https://github.com/o/a\n").startsWith("t.yaml: "))
        assertTrue(refusal("repos:\n").startsWith("t.yaml: "))
        assertTrue(refusal("").startsWith("t.yaml: "))
        assertEquals("t.yaml: repos must list at least one repository", refusal("repos: []\n"))
        assertEquals("t.yaml: repos must list at least one repository", refusal("{}\n"))
    }

    @Test
    fun `an address that is not https, or not canonical, is refused with the address`() {
        assertEquals("t.yaml: 'http://github.com/o/a' is not an https:// address", refusal(targets("http://github.com/o/a")))
        assertEquals("t.yaml: '/src/a' is not an https:// address", refusal(targets("/src/a")))
        assertEquals("t.yaml: 'git@github.com:o/a.git' is not an https:// address", refusal(targets("\"git@github.com:o/a.git\"")))
        assertEquals(
            "t.yaml: 'https://github.com/o/a.git' is not in the canonical form https://github.com/o/a",
            refusal(targets("https://github.com/o/a.git")),
        )
        assertEquals(
            "t.yaml: 'https://GitHub.com/o/a' is not in the canonical form https://github.com/o/a",
            refusal(targets("https://GitHub.com/o/a")),
        )
        assertEquals(
            "t.yaml: 'https://github.com/o/a/' is not in the canonical form https://github.com/o/a",
            refusal(targets("https://github.com/o/a/")),
        )
        assertEquals("t.yaml: the URL 'https://github.com' names no repository", refusal(targets("https://github.com")))
    }

    @Test
    fun `an address with a user, a query or a fragment is refused, so no credential reaches a report`() {
        listOf("https://user:secret@github.com/o/a", "https://github.com/o/a?x=1", "https://github.com/o/a#main").forEach { url ->
            assertEquals("t.yaml: '$url' carries a user, query or fragment: name the bare repository address", refusal(targets(url)))
        }
    }

    @Test
    fun `an address twice, or two repos with one name, are refused`() {
        assertEquals(
            "t.yaml: the repository https://github.com/o/a is listed twice",
            refusal(targets("https://github.com/o/a", "https://github.com/o/b", "https://github.com/o/a")),
        )
        assertEquals(
            "t.yaml: two repositories are both called a; reports could not tell them apart",
            refusal(targets("https://github.com/o/a", "https://github.com/p/a")),
        )
    }

    @Test
    fun `a jar without the targets file, or with a broken one, is refused`() {
        assertEquals(null, Targets.resource("nowhere.yaml"))
        assertEquals(eight, Targets.fromResource(Targets.resource()))
        assertEquals(
            "the built-in targets file is missing from the jar",
            assertFailsWith<IllegalStateException> { Targets.fromResource(null) }.message,
        )
        assertEquals(
            "the built-in targets are broken: targets.yaml: repos must list at least one repository",
            assertFailsWith<IllegalStateException> { Targets.fromResource("repos: []") }.message,
        )
    }
}
