package ch.nokillswit.anubis

import ch.nokillswit.anubis.model.CheckId
import ch.nokillswit.anubis.model.Pack
import ch.nokillswit.anubis.model.PackId
import ch.nokillswit.anubis.model.PackStatus
import ch.nokillswit.anubis.model.RepoRef
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class RepoAndPackTest {
    private fun refused(block: () -> Unit): String = assertFailsWith<IllegalArgumentException> { block() }.message.orEmpty()

    @Test
    fun `a repo URL is kept in the contract's canonical form and named by its last segment`() {
        assertEquals(
            RepoRef("hammurabi", "https://github.com/liveweird/hammurabi"),
            RepoRef.of("HTTP://GitHub.COM/liveweird/hammurabi.git/"),
        )
        assertEquals(RepoRef("toadie", "https://github.com/liveweird/toadie"), RepoRef.of(" https://github.com/liveweird/toadie "))
        assertEquals("toadie", RepoRef.of("https://github.com/liveweird/toadie").toString())
    }

    @Test
    fun `a local path is made absolute and normalised, and may have spaces in its name`() {
        val cwd = java.nio.file.Path.of("").toAbsolutePath()
        assertEquals(RepoRef("hammurabi", "/Users/me/Sources/hammurabi"), RepoRef.of("/Users/me/Sources/x/../hammurabi/"))
        assertEquals(RepoRef("lettuce", "${cwd.parent}/lettuce.git"), RepoRef.of("../lettuce.git"))
        assertEquals(RepoRef(cwd.fileName.toString(), cwd.toString()), RepoRef.of("."))
        assertEquals(RepoRef("My Repo", "/tmp/My Repo"), RepoRef.of("/tmp/My Repo"))
    }

    @Test
    fun `an address in a scheme other than https is refused, never read as a path`() {
        listOf("ssh://git@github.com/acme/x.git", "git://github.com/acme/x", "file:///tmp/x", "FTP://host/x", "svn+ssh://host/x").forEach {
            assertEquals("only https:// repository addresses are supported, not '$it'", refused { RepoRef.of(it) }, it)
        }
        assertEquals("only https:// repository addresses are supported, not 'ssh://h/x'", refused { RepoRef.of("  ssh://h/x ") })
        // Not schemes: a scp form, a path with a colon, a relative path.
        assertEquals("x", RepoRef.of("git@github.com:acme/x").name)
        assertEquals("a:b", RepoRef.of("a:b").name)
    }

    @Test
    fun `an address with nothing to name the repo by is refused`() {
        assertEquals("a repo address must not be blank", refused { RepoRef.of("  ") })
        assertEquals("the repo address '/' has no last path segment to name it by", refused { RepoRef.of("/") })
        assertEquals("the URL 'https://github.com/' names no repository", refused { RepoRef.of("https://github.com/") })
        assertEquals("the URL 'https://github.com' names no repository", refused { RepoRef.of("https://github.com") })
        assertEquals("a repo name is one non-blank path segment", refused { RepoRef("", "x") })
        assertEquals("a repo name is one non-blank path segment", refused { RepoRef(" ", "x") })
        assertEquals("a repo name is one non-blank path segment", refused { RepoRef("a/b", "x") })
    }

    @Test
    fun `a pack decides something about the checks it lists`() {
        val ok = pack("tests.v1", atLeast("coverage", "line_pct", 90.0))
        assertEquals(listOf(CheckId("coverage")), ok.checks)
        fun make(dimension: String = "tests", checks: List<String> = listOf("c"), thresholds: Int = 1) =
            Pack(PackId("p.v1"), dimension, PackStatus.INCUBATING, checks.map(::CheckId), List(thresholds) { atLeast("c", "n", 1.0) })
        assertEquals("pack p.v1 needs a dimension", refused { make(dimension = " ") })
        assertEquals("pack p.v1 needs at least one check", refused { make(checks = emptyList()) })
        assertEquals("pack p.v1 lists a check twice", refused { make(checks = listOf("c", "c")) })
        assertEquals("pack p.v1 needs at least one threshold: a pack decides something", refused { make(thresholds = 0) })
        assertEquals("pack p.v1 has thresholds on checks it does not list: other", refused {
            pack("p.v1", atLeast("c", "n", 1.0), atLeast("other", "n", 1.0), checks = listOf("c"))
        })
    }
}
