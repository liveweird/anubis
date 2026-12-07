package ch.nokillswit.anubis

import ch.nokillswit.anubis.git.Git
import ch.nokillswit.anubis.model.RepoFile
import ch.nokillswit.anubis.model.RepoUnreadable
import ch.nokillswit.anubis.workspace.DirectoryTree
import ch.nokillswit.anubis.workspace.GitTree
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeBytes
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** `RepoTree.read`: many files in one go, by default through `head` and in a git tree with one `git cat-file --batch`. */
class TreeReadTest {
    private val tmp: Path = Files.createTempDirectory("anubis-tree-read")
    private val stdin = tmp.resolve("stdin")
    private val asked = tmp.resolve("asked")

    @AfterTest
    fun `remove the temporary directory`() {
        tmp.toFile().deleteRecursively()
    }

    private fun scripted(name: String, body: String) = Git(
        TestGit.script(tmp.resolve(name), body).toString(),
        Duration.ofSeconds(30),
        mapOf("GIT_CONFIG_GLOBAL" to "/dev/null"),
    )

    /** A git whose `ls-tree` lists [entries] (`<oid> <size> <path>`) and whose `cat-file --batch` runs [catFile]. */
    private fun tree(entries: List<Triple<String, Long, String>>, catFile: String): GitTree {
        val listing = entries.joinToString("") { (oid, size, path) -> "100644 blob $oid $size\\t$path\\000" }
        val body = "case \"\$3\" in ls-tree) printf '$listing';; cat-file) touch '$asked'; cat > '$stdin'; $catFile;; esac"
        return GitTree(scripted("fake-git-${System.nanoTime()}", body), tmp, "abc")
    }

    private val one = listOf(Triple("abc123", 3L, "a.txt"))
    private val two = listOf(Triple("abc123", 3L, "a.txt"), Triple("abc999", 0L, "b.txt"))

    private fun failure(tree: GitTree, files: List<RepoFile> = tree.files) = assertFailsWith<RepoUnreadable> { tree.read(files) }.message

    @Test
    fun `a git tree asks for the objects one per line, and reads the answer in order`() {
        val tree = tree(two, "printf 'abc123 blob 3\\nfoo\\nabc999 blob 0\\n\\n'")
        assertEquals(mapOf("a.txt" to "foo", "b.txt" to ""), tree.read(tree.files))
        assertEquals("abc123\nabc999\n", stdin.readText())
    }

    @Test
    fun `an empty request starts no git`() {
        val tree = tree(one, "printf 'abc123 blob 3\\nfoo\\n'")
        assertEquals(emptyMap(), tree.read(emptyList()))
        assertEquals(false, Files.exists(asked))
    }

    @Test
    fun `a request over the bound is refused before git is started`() {
        val big = 64L * 1024 * 1024
        val tree = tree(listOf(Triple("abc123", big, "big.bin")), "printf 'never'")
        assertEquals(
            "1 file cannot be read at once: they are ${big + "abc123 blob $big\n".length + 1} bytes, over the $big read",
            failure(tree),
        )
        assertEquals(false, Files.exists(asked))
    }

    @Test
    fun `a file that is not in the tree is unreadable and starts no git`() {
        val tree = tree(one, "printf 'abc123 blob 3\\nfoo\\n'")
        assertEquals("nothing.txt is not a file of the tree", failure(tree, listOf(RepoFile("nothing.txt", 3))))
        assertEquals(false, Files.exists(asked))
    }

    @Test
    fun `an answer that is not what was listed is unreadable`() {
        val missing = tree(one, "printf 'abc123 missing\\n'")
        assertEquals("git cat-file --batch did not print a.txt as listed", failure(missing))
        val wrongSize = tree(one, "printf 'abc123 blob 9\\nfoo\\n'")
        assertEquals("git cat-file --batch did not print a.txt as listed", failure(wrongSize))
        val wrongOid = tree(one, "printf 'abc124 blob 3\\nfoo\\n'")
        assertEquals("git cat-file --batch did not print a.txt as listed", failure(wrongOid))
        val short = tree(one, "printf 'abc123 blob 3\\nfo'")
        assertEquals("git cat-file --batch did not print a.txt as listed", failure(short))
        val noNewline = tree(one, "printf 'abc123 blob 3\\nfooX'")
        assertEquals("git cat-file --batch did not print a.txt as listed", failure(noNewline))
        val second = tree(two, "printf 'abc123 blob 3\\nfoo\\nabc999 missing\\n'")
        assertEquals("git cat-file --batch did not print b.txt as listed", failure(second))
        val nothing = tree(one, "true")
        assertEquals("git cat-file --batch did not print a.txt as listed", failure(nothing))
    }

    @Test
    fun `an answer longer than asked for, or a failing git, is unreadable`() {
        val longer = tree(one, "printf 'abc123 blob 3\\nfoo\\nabc123 blob 3\\nfoo\\n'")
        assertEquals(
            "1 file cannot be read: git cat-file --batch printed more than 18 bytes",
            failure(longer),
        )
        val failing = tree(two, "echo nope >&2; exit 1")
        assertEquals("2 files cannot be read: git cat-file --batch failed: nope", failure(failing))
    }

    @Test
    fun `real git reads over three hundred files with one cat-file, each as head reads it`() {
        val repo = tmp.resolve("repo").also { it.createDirectories() }
        val body = "line\n".repeat(50)
        repeat(300) { i ->
            val file = repo.resolve("dir${i % 7}/f%03d.txt".format(i)).also { it.parent.createDirectories() }
            when (i % 6) {
                0 -> file.writeBytes(ByteArray(0))
                1 -> file.writeText(body)
                2 -> file.writeText(body.trimEnd())
                3 -> file.writeText("café über 中文 😀 $i")
                4 -> file.writeBytes(byteArrayOf('a'.code.toByte(), 0xFF.toByte(), 0xC3.toByte(), 'z'.code.toByte(), '\n'.code.toByte()))
                else -> file.writeText("x") // 50 files share their content (one object)
            }
        }
        // a blob whose content looks like cat-file's own answers, headers of real objects included
        val lookalike = TestGit.run(repo, "hash-object", "dir5/f005.txt").trim()
        repo.resolve("lookalike.txt").writeText("$lookalike blob 1\nx\n$lookalike blob 3\nxyz\n")
        val commit = TestGit.commitAll(repo)
        val log = tmp.resolve("log")
        val git = scripted("logging-git", "echo \"\$3 \$4\" >> '$log'; exec git \"\$@\"")
        val tree = GitTree(git, repo, commit)
        assertEquals(301, tree.files.size)

        val read = tree.read(tree.files)
        assertEquals(listOf("cat-file --batch"), log.readText().lines().filter { it.startsWith("cat-file") })

        assertEquals(tree.files.map { it.path }.toSet(), read.keys)
        tree.files.forEach { assertEquals(tree.head(it.path, it.size.toInt()), read[it.path], it.path) }
        assertTrue(read.values.any { it.contains('�') } && read.values.any { it.isEmpty() })
        assertEquals("$lookalike blob 1\nx\n$lookalike blob 3\nxyz\n", read["lookalike.txt"])
    }

    @Test
    fun `the default reads each file through head, and a file the tree lacks is unreadable`() {
        val memory = MemoryTree(mapOf("a.txt" to "alpha", "b/c.txt" to "café", "e.txt" to ""))
        assertEquals(mapOf("a.txt" to "alpha", "b/c.txt" to "café", "e.txt" to ""), memory.read(memory.files))
        assertEquals(emptyMap(), memory.read(emptyList()))
        assertEquals(mapOf("a.txt" to "alpha"), memory.read(listOf(RepoFile("a.txt", Long.MAX_VALUE))))
        val lacking = listOf(RepoFile("nothing", 1))
        assertEquals("nothing is not a file of the tree", assertFailsWith<RepoUnreadable> { memory.read(lacking) }.message)

        val directory = DirectoryTree(TestGit.fixture("kotlin-service"))
        val read = directory.read(directory.files)
        assertEquals(directory.files.map { it.path }.toSet(), read.keys)
        directory.files.forEach { assertEquals(directory.head(it.path, it.size.toInt()), read[it.path], it.path) }
        assertEquals("nothing is not a file of the tree", assertFailsWith<RepoUnreadable> { directory.read(lacking) }.message)
    }
}
