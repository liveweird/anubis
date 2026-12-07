package ch.nokillswit.anubis

import ch.nokillswit.anubis.model.Limits
import ch.nokillswit.anubis.model.RepoFile
import ch.nokillswit.anubis.model.RepoUnreadable
import ch.nokillswit.anubis.workspace.DirectoryTree
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DirectoryTreeTest {
    private val tmp: Path = Files.createTempDirectory("anubis-dirtree")

    @AfterTest
    fun `remove the temporary directory`() {
        tmp.toFile().walkTopDown().forEach {
            it.setReadable(true)
            it.setWritable(true)
            it.setExecutable(true)
        }
        tmp.toFile().deleteRecursively()
    }

    private fun write(path: String, text: String = path) {
        tmp.resolve(path).also { it.parent.createDirectories() }.writeText(text)
    }

    @Test
    fun `a directory lists its files sorted, relative and with their sizes, and has no commit`() {
        write("b.txt", "12345")
        write("a/z.txt", "1")
        write("a/b/c.txt", "")
        val tree = DirectoryTree(tmp)
        assertEquals(listOf(RepoFile("a/b/c.txt", 0), RepoFile("a/z.txt", 1), RepoFile("b.txt", 5)), tree.files)
        assertNull(tree.commit)
    }

    @Test
    fun `VCS data, dependencies and build output are not walked, but a file may be named like them`() {
        listOf(".git/config", "node_modules/x/index.js", "web/node_modules/y.js", "build/out.txt", "core/build/classes", ".gradle/x")
            .forEach { write(it) }
        write("build.gradle.kts")
        write("src/main/kotlin/A.kt")
        assertEquals(listOf("build.gradle.kts", "src/main/kotlin/A.kt"), DirectoryTree(tmp).files.map { it.path })
    }

    @Test
    fun `a root that is itself called like a pruned directory is walked`() {
        val root = tmp.resolve("build").also { it.createDirectories() }
        root.resolve("a.txt").writeText("a")
        assertEquals(listOf("a.txt"), DirectoryTree(root).files.map { it.path })
    }

    @Test
    fun `symlinks are not followed and are no files of the tree`() {
        write("real/a.txt")
        write("file.txt")
        Files.createSymbolicLink(tmp.resolve("link-to-dir"), tmp.resolve("real"))
        Files.createSymbolicLink(tmp.resolve("link-to-file"), tmp.resolve("file.txt"))
        Files.createSymbolicLink(tmp.resolve("dangling"), tmp.resolve("nowhere"))
        assertEquals(listOf("file.txt", "real/a.txt"), DirectoryTree(tmp).files.map { it.path })
    }

    @Test
    fun `symlinks are listed with their targets as written, sorted, and are never read through`() {
        write("real/a.txt")
        write("file.txt")
        Files.createSymbolicLink(tmp.resolve("link-to-dir"), Path.of("real"))
        Files.createSymbolicLink(tmp.resolve("real/up"), Path.of("../file.txt"))
        Files.createSymbolicLink(tmp.resolve("outside"), Path.of("/etc/hosts"))
        Files.createSymbolicLink(tmp.resolve("dangling"), Path.of("nowhere"))
        tmp.resolve("fixtures/repos/x").createDirectories()
        Files.createSymbolicLink(tmp.resolve("fixtures/repos/x/CLAUDE.md"), Path.of("AGENTS.md"))
        val tree = DirectoryTree(tmp)
        assertEquals(
            mapOf("dangling" to "nowhere", "link-to-dir" to "real", "outside" to "/etc/hosts", "real/up" to "../file.txt"),
            tree.links,
        )
        assertEquals(listOf("dangling", "link-to-dir", "outside", "real/up"), tree.links.keys.toList())
        assertNull(tree.head("outside", 10))
        assertNull(tree.head("link-to-dir/a.txt", 10))
        assertEquals(emptyMap(), DirectoryTree(tmp.resolve("real").also { Files.delete(it.resolve("up")) }).links)
    }

    @Test
    fun `what is neither a file nor a symlink, a named pipe, is in no list`() {
        write("a.txt")
        val made = ProcessBuilder("mkfifo", tmp.resolve("pipe").toString()).redirectErrorStream(true).start().waitFor()
        org.junit.Assume.assumeTrue(made == 0)
        val tree = DirectoryTree(tmp)
        assertEquals(listOf("a.txt"), tree.files.map { it.path })
        assertEquals(emptyMap(), tree.links)
    }

    @Test
    fun `symlinks count towards the limit of files`() {
        write("a")
        Files.createSymbolicLink(tmp.resolve("l1"), Path.of("a"))
        Files.createSymbolicLink(tmp.resolve("l2"), Path.of("a"))
        assertEquals(1, DirectoryTree(tmp, Limits(maxFiles = 3)).files.size)
        assertEquals("$tmp has more than 2 files", assertFailsWith<RepoUnreadable> { DirectoryTree(tmp, Limits(maxFiles = 2)) }.message)
    }

    @Test
    fun `a root that is a symlink to a directory is walked like the directory`() {
        write("real/a.txt", "a")
        write("real/sub/b.txt", "bee")
        write("real/build/skipped.txt")
        val link = Files.createSymbolicLink(tmp.resolve("link"), tmp.resolve("real"))
        val tree = DirectoryTree(link)
        assertEquals(DirectoryTree(tmp.resolve("real")).files, tree.files)
        assertEquals(listOf("a.txt", "sub/b.txt"), tree.files.map { it.path })
        assertEquals("bee", tree.head("sub/b.txt", 10))
        val dangling = Files.createSymbolicLink(tmp.resolve("dangling"), tmp.resolve("nowhere"))
        assertEquals("$dangling is not a directory", assertFailsWith<RepoUnreadable> { DirectoryTree(dangling) }.message)
    }

    @Test
    fun `head reads the first bytes of a file of the tree, and nothing else`() {
        write("a.txt", "héllo wörld")
        write("sub/b.txt", "bee")
        val tree = DirectoryTree(tmp)
        assertEquals("héllo wörld", tree.head("a.txt", 100))
        assertEquals("hé", tree.head("a.txt", 3))
        assertEquals("h�", tree.head("a.txt", 2))
        assertEquals("bee", tree.head("sub/b.txt", 100))
        assertNull(tree.head("missing.txt", 10))
        assertNull(tree.head("sub", 10))
        assertNull(tree.head("../escape.txt", 10))
    }

    @Test
    fun `a file that cannot be read is RepoUnreadable`() {
        write("a.txt", "a")
        val tree = DirectoryTree(tmp)
        // A directory where the file was: reading it fails whoever runs the test.
        Files.delete(tmp.resolve("a.txt"))
        Files.createDirectory(tmp.resolve("a.txt"))
        val failure = assertFailsWith<RepoUnreadable> { tree.head("a.txt", 10) }
        assertTrue(failure.message.orEmpty().startsWith("a.txt cannot be read: "), failure.message)
    }

    @Test
    fun `a root that is no directory is RepoUnreadable`() {
        write("file.txt")
        listOf("file.txt", "none").map { tmp.resolve(it) }.forEach { root ->
            assertEquals("$root is not a directory", assertFailsWith<RepoUnreadable> { DirectoryTree(root) }.message)
        }
    }

    @Test
    fun `more files than the limit is RepoUnreadable`() {
        listOf("a", "b", "c").forEach { write(it) }
        assertEquals(3, DirectoryTree(tmp, Limits(maxFiles = 3)).files.size)
        assertEquals("$tmp has more than 2 files", assertFailsWith<RepoUnreadable> { DirectoryTree(tmp, Limits(maxFiles = 2)) }.message)
    }

    @Test
    fun `a directory that cannot be listed is RepoUnreadable`() {
        write("locked/a.txt")
        val locked = tmp.resolve("locked")
        Files.setPosixFilePermissions(locked, PosixFilePermissions.fromString("---------"))
        // Root reads anything: the case cannot be built there (the other branches of the walk are covered all the same).
        org.junit.Assume.assumeFalse(Files.isReadable(locked))
        val failure = assertFailsWith<RepoUnreadable> { DirectoryTree(tmp) }
        assertTrue(failure.message.orEmpty().startsWith("$tmp cannot be listed: "), failure.message)
    }
}
