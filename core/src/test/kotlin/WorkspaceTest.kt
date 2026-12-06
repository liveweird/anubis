package ch.nokillswit.anubis

import ch.nokillswit.anubis.facts.FactDetector
import ch.nokillswit.anubis.git.Git
import ch.nokillswit.anubis.model.Limits
import ch.nokillswit.anubis.model.RepoRef
import ch.nokillswit.anubis.model.RepoUnreadable
import ch.nokillswit.anubis.workspace.DirectoryTree
import ch.nokillswit.anubis.workspace.GitTree
import ch.nokillswit.anubis.workspace.GitWorkspace
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import kotlin.io.path.createDirectories
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A clock the test moves. */
private class MovableClock(var now: Instant) : Clock() {
    override fun instant(): Instant = now
    override fun getZone() = ZoneOffset.UTC
    override fun withZone(zone: java.time.ZoneId?): Clock = this
}

class WorkspaceTest {
    private val tmp: Path = Files.createTempDirectory("anubis-workspace")
    private val root = tmp.resolve("workspace")
    private val start = Instant.now()
    private val clock = MovableClock(start)
    private val remote = tmp.resolve("remote")
    private val repo = RepoRef("kotlin-service", "https://example.invalid/acme/kotlin-service")

    @AfterTest
    fun `remove the temporary directory`() {
        tmp.toFile().deleteRecursively()
    }

    private fun workspace(
        git: Git = Git.hermetic(protocols = "file"),
        limits: Limits = Limits(),
        fetchTimeout: Duration = Duration.ofSeconds(60),
        url: String = "file://$remote",
    ) = GitWorkspace(root, git, clock, limits, fetchTimeout) { url }

    private fun snapshots(): List<Path> =
        root.listDirectoryEntries().filter { it.isDirectory() }.flatMap { it.listDirectoryEntries("*.git") }

    private fun Path.isDirectory() = Files.isDirectory(this)

    private fun commitRemote(): String = TestGit.commitAll(remote)

    @Test
    fun `a remote repo is fetched once per commit and read from the object store`() {
        TestGit.copyFixture("kotlin-service", remote)
        val commit = commitRemote()
        val workspace = workspace()

        val first = workspace.open(repo)
        assertEquals(commit, first.commit)
        assertEquals(DirectoryTree(TestGit.fixture("kotlin-service")).files, first.files)
        assertEquals("# kotlin-service\n", first.head("CLAUDE.md", 17))
        assertNull(first.head("nothing.txt", 10))
        val snapshot = snapshots().single()
        assertTrue(snapshot.name.startsWith("$commit-") && snapshot.name.endsWith(".git"), snapshot.name)
        assertTrue(snapshot.parent.name.startsWith("kotlin-service-"), snapshot.toString())
        // Nothing of the repo is written out: the snapshot is the object store only.
        assertEquals(false, Files.exists(snapshot.resolve("build.gradle.kts")))

        val second = workspace.open(repo)
        assertEquals(commit, second.commit)
        assertEquals(listOf(snapshot), snapshots())
    }

    @Test
    fun `a new tip is a new snapshot, and the old one stays until it has not been used for a day`() {
        TestGit.copyFixture("kotlin-cli", remote)
        val old = commitRemote()
        val workspace = workspace()
        assertEquals(old, workspace.open(repo).commit)

        remote.resolve("NEW.md").writeText("new")
        val tip = commitRemote()
        val opened = workspace.open(repo)
        assertEquals(tip, opened.commit)
        assertTrue(opened.files.any { it.path == "NEW.md" })
        assertEquals(setOf(old, tip), snapshots().map { it.name.substringBefore('-') }.toSet())
        assertEquals(2, snapshots().size)
    }

    @Test
    fun `every open deletes what has not been used for the retention, and a reuse is a use`() {
        TestGit.copyFixture("docs-only", remote)
        val commit = commitRemote()
        val workspace = workspace()
        workspace.open(repo)
        val first = snapshots().single()

        clock.now = start.plus(Duration.ofHours(23))
        workspace.open(repo)
        assertEquals(listOf(first), snapshots())

        // 30 h after the fetch, but only 7 h after the reuse.
        clock.now = start.plus(Duration.ofHours(30))
        workspace.open(repo)
        assertEquals(listOf(first), snapshots())

        // 55 h later: unused for 25 h, so it is deleted and fetched again.
        clock.now = start.plus(Duration.ofHours(55))
        assertEquals(commit, workspace.open(repo).commit)
        val again = snapshots().single()
        assertNotEquals(first, again)
        assertTrue(again.name.startsWith("$commit-"))
    }

    @Test
    fun `the sweep deletes stale fetches and empty repo directories and leaves other things alone`() {
        TestGit.copyFixture("docs-only", remote)
        commitRemote()
        val stale = FileTime.from(start.minus(Duration.ofHours(48)))
        val fresh = FileTime.from(start.minus(Duration.ofHours(1)))
        val staleFetch = root.resolve("fetch.stale").also { it.createDirectories() }.also { it.resolve("x").writeText("x") }
        val freshFetch = root.resolve("fetch.fresh").also { it.createDirectories() }
        val staleRepo = root.resolve("gone-0123456789ab").also { it.createDirectories() }
        val liveRepo = root.resolve("live-0123456789ab").also { it.createDirectories() }
        val staleSnapshot = liveRepo.resolve("a-1.git").also { it.createDirectories() }
        val freshSnapshot = liveRepo.resolve("b-2.git").also { it.createDirectories() }
        val notes = root.resolve("notes.txt").also { it.writeText("keep") }
        val other = root.resolve("other-dir").also { it.createDirectories() }
        val shortHash = root.resolve("name-0123").also { it.createDirectories() }
        listOf(staleFetch, staleSnapshot, other, shortHash).forEach { Files.setLastModifiedTime(it, stale) }
        listOf(freshFetch, freshSnapshot).forEach { Files.setLastModifiedTime(it, fresh) }

        workspace().open(repo)

        assertEquals(emptyList(), listOf(staleFetch, staleSnapshot, staleRepo).filter { Files.exists(it) })
        val kept = listOf(freshFetch, freshSnapshot, liveRepo, notes, other, shortHash)
        assertEquals(kept, kept.filter { Files.exists(it) })
    }

    @Test
    fun `a fetch directory is gone after an open, whether it worked or not`() {
        TestGit.copyFixture("docs-only", remote)
        commitRemote()
        workspace().open(repo)
        assertEquals(emptyList(), root.listDirectoryEntries("fetch.*"))
        assertFailsWith<RepoUnreadable> { workspace(url = "file://${tmp.resolve("missing")}").open(repo) }
        assertEquals(emptyList(), root.listDirectoryEntries("fetch.*"))
    }

    @Test
    fun `a local repo is read at HEAD, so an uncommitted edit is not assessed`() {
        val local = TestGit.copyFixture("kotlin-service", tmp.resolve("local"))
        val commit = TestGit.commitAll(local)
        local.resolve("CLAUDE.md").writeText("edited, not committed")
        local.resolve("UNTRACKED.kt").writeText("fun x() = 1")
        local.resolve("README.md").toFile().delete()

        val tree = workspace().open(RepoRef.of(local.toString()))

        assertEquals(commit, tree.commit)
        assertEquals(DirectoryTree(TestGit.fixture("kotlin-service")).files, tree.files)
        assertEquals("# kotlin-service\n\nA fixture repo", tree.head("CLAUDE.md", 32))
        assertEquals(false, Files.exists(root))
    }

    @Test
    fun `a local directory without git is walked as files`() {
        val dir = TestGit.copyFixture("kotlin-cli", tmp.resolve("plain"))
        val tree = workspace().open(RepoRef.of(dir.toString()))
        assertNull(tree.commit)
        assertEquals(DirectoryTree(TestGit.fixture("kotlin-cli")).files, tree.files)
    }

    @Test
    fun `a directory and its commit give equal facts`() {
        listOf("kotlin-service", "kotlin-cli", "docs-only").forEach { name ->
            val local = TestGit.copyFixture(name, tmp.resolve("copy-$name"))
            TestGit.commitAll(local)
            val committed = FactDetector.detect(workspace().open(RepoRef.of(local.toString())))
            val plain = FactDetector.detect(DirectoryTree(TestGit.fixture(name)))
            assertEquals(plain, committed, name)
            TestGit.copyFixture(name, tmp.resolve("remote-$name"))
            TestGit.commitAll(tmp.resolve("remote-$name"))
            val fetched = workspace(url = "file://${tmp.resolve("remote-$name")}").open(repo)
            assertEquals(plain, FactDetector.detect(fetched), name)
        }
    }

    @Test
    fun `symlinks and submodules are no files of a git tree`() {
        remote.createDirectories()
        remote.resolve("real.txt").writeText("real")
        Files.createSymbolicLink(remote.resolve("link.txt"), Path.of("real.txt"))
        TestGit.commitAll(remote)
        TestGit.run(remote, "update-index", "--add", "--cacheinfo", "160000,${"a".repeat(40)},sub")
        TestGit.commitAll(remote)
        val tree = workspace().open(repo)
        assertEquals(listOf("real.txt"), tree.files.map { it.path })
        assertNull(tree.head("link.txt", 10))
        assertNull(tree.head("sub", 10))
    }

    @Test
    fun `a git tree reads the head of a blob and cuts a longer one`() {
        remote.createDirectories()
        remote.resolve("big.txt").writeText("x".repeat(10_000))
        TestGit.commitAll(remote)
        val tree = workspace().open(repo)
        assertEquals(10_000L, tree.files.single().size)
        assertEquals("xxxx", tree.head("big.txt", 4))
        assertEquals(10_000, tree.head("big.txt", 20_000)?.length)
    }

    @Test
    fun `a repo with more files than the limit is RepoUnreadable`() {
        remote.createDirectories()
        listOf("a", "b", "c", "d", "e").forEach { remote.resolve(it).writeText(it) }
        TestGit.commitAll(remote)
        assertEquals(5, workspace(limits = Limits(maxFiles = 5)).open(repo).files.size)
        val many = assertFailsWith<RepoUnreadable> { workspace(limits = Limits(maxFiles = 3)).open(repo) }
        assertTrue(many.message.orEmpty().contains("has more than 3 files"), many.message)
    }

    @Test
    fun `a listing longer than the limit allows is RepoUnreadable`() {
        TestGit.copyFixture("kotlin-service", remote)
        commitRemote()
        val long = assertFailsWith<RepoUnreadable> { workspace(limits = Limits(maxFiles = 1)).open(repo) }
        assertTrue(long.message.orEmpty().contains("cannot be listed: git ls-tree"), long.message)
    }

    @Test
    fun `an unreadable repo is RepoUnreadable, whatever the reason`() {
        val noCommit = remote.also { it.createDirectories() }
        TestGit.run(noCommit, "init", "-q", "-b", "main")
        assertEquals("the remote has no commit at HEAD", assertFailsWith<RepoUnreadable> { workspace().open(repo) }.message)

        val localNoCommit = tmp.resolve("local-empty").also { it.createDirectories() }
        TestGit.run(localNoCommit, "init", "-q", "-b", "main")
        val failure = assertFailsWith<RepoUnreadable> { workspace().open(RepoRef.of(localNoCommit.toString())) }
        assertTrue(failure.message.orEmpty().startsWith("local-empty: git rev-parse --verify HEAD^{commit} failed: "), failure.message)

        val missing = tmp.resolve("missing")
        assertEquals("$missing is not a directory", assertFailsWith<RepoUnreadable> { workspace().open(RepoRef.of("$missing")) }.message)
        val file = tmp.resolve("a-file").also { it.writeText("x") }
        assertEquals("$file is not a directory", assertFailsWith<RepoUnreadable> { workspace().open(RepoRef.of("$file")) }.message)

        val unknown = assertFailsWith<RepoUnreadable> { workspace(url = "file://${tmp.resolve("nowhere")}").open(repo) }
        assertTrue(unknown.message.orEmpty().startsWith("kotlin-service: git ls-remote -- file://"), unknown.message)
    }

    @Test
    fun `a workspace root that cannot be made is RepoUnreadable`() {
        tmp.resolve("workspace").writeText("a file where the directory should be")
        val failure = assertFailsWith<RepoUnreadable> { workspace().open(repo) }
        assertTrue(failure.message.orEmpty().startsWith("kotlin-service: "), failure.message)
    }

    @Test
    fun `a fetch that is too slow is RepoUnreadable`() {
        val real = "git"
        val slowFetch = TestGit.script(
            tmp.resolve("slow-fetch-git"),
            "case \"\$3\" in fetch) sleep 5;; *) exec $real \"\$@\";; esac",
        )
        TestGit.copyFixture("docs-only", remote)
        commitRemote()
        val environment = mapOf("GIT_CONFIG_GLOBAL" to "/dev/null", "GIT_ALLOW_PROTOCOL" to "file")
        val git = Git(slowFetch.toString(), Duration.ofSeconds(30), environment)
        val failure = assertFailsWith<RepoUnreadable> { workspace(git = git, fetchTimeout = Duration.ofMillis(300)).open(repo) }
        assertEquals("kotlin-service: git fetch did not finish in 300 ms", failure.message)
        assertEquals(emptyList(), root.listDirectoryEntries("fetch.*"))
    }

    @Test
    fun `a git that is too slow is RepoUnreadable`() {
        val slow = Git(TestGit.script(tmp.resolve("slow-git"), "sleep 5").toString(), Duration.ofMillis(200))
        TestGit.copyFixture("docs-only", remote)
        commitRemote()
        assertEquals(
            "kotlin-service: git ls-remote did not finish in 200 ms",
            assertFailsWith<RepoUnreadable> { workspace(git = slow).open(repo) }.message,
        )
    }

    @Test
    fun `a listing git does not make sense of, or a blob it cannot print, is RepoUnreadable`() {
        val garbage = Git(TestGit.script(tmp.resolve("garbage-git"), "printf 'not an entry\\0'").toString(), Duration.ofSeconds(10))
        assertEquals(
            "git ls-tree printed an entry that is not understood",
            assertFailsWith<RepoUnreadable> { GitTree(garbage, tmp, "abc") }.message,
        )
        val listing = "printf '100644 blob abc123 5\\ta.txt\\000100755 blob def456 7\\tb.sh\\000160000 commit fed789 -\\tsub\\000'"
        val brokenBlobs = TestGit.script(tmp.resolve("broken-git"), "case \"\$3\" in ls-tree) $listing;; *) echo nope >&2; exit 1;; esac")
        val tree = GitTree(Git(brokenBlobs.toString(), Duration.ofSeconds(10)), tmp, "abc")
        assertEquals(listOf("a.txt", "b.sh"), tree.files.map { it.path })
        assertEquals(listOf(5L, 7L), tree.files.map { it.size })
        val unreadable = assertFailsWith<RepoUnreadable> { tree.head("a.txt", 5) }
        assertEquals("a.txt cannot be read: git cat-file blob abc123 failed: nope", unreadable.message)
    }
}
