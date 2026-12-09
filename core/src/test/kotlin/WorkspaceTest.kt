package ch.nokillswit.anubis

import ch.nokillswit.anubis.facts.FactDetector
import ch.nokillswit.anubis.git.Git
import ch.nokillswit.anubis.model.Limits
import ch.nokillswit.anubis.model.RepoRef
import ch.nokillswit.anubis.model.RepoUnreadable
import ch.nokillswit.anubis.model.Trait
import ch.nokillswit.anubis.workspace.DirectoryTree
import ch.nokillswit.anubis.workspace.GitTree
import ch.nokillswit.anubis.workspace.GitWorkspace
import ch.nokillswit.anubis.workspace.WORKSPACE_MARKER
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.nio.file.attribute.PosixFilePermissions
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

    /** Marks the root as Anubis's own, as a sweep needs (a root that is new or only Anubis's layout is marked by the open itself). */
    private fun mark() {
        root.createDirectories()
        root.resolve(WORKSPACE_MARKER).writeText("test\n")
    }

    /** Every file and directory under [dir], as relative paths with their content: what a refused root must still hold, unchanged. */
    private fun snapshotOf(dir: Path): Map<String, String?> = Files.walk(dir).use { paths ->
        paths.toList().associate { dir.relativize(it).toString() to if (Files.isRegularFile(it)) it.toFile().readText() else null }
    }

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

        // 55 h later: unused for 25 h, but it is the snapshot this open reads, so the sweep leaves it (and the open touches it).
        clock.now = start.plus(Duration.ofHours(55))
        assertEquals(commit, workspace.open(repo).commit)
        assertEquals(listOf(first), snapshots())

        // 100 h later, on a new tip: the old snapshot (unused for 45 h, and not the one in use) is deleted, the new one fetched.
        remote.resolve("NEW.md").writeText("new")
        val tip = commitRemote()
        clock.now = start.plus(Duration.ofHours(100))
        assertEquals(tip, workspace.open(repo).commit)
        val again = snapshots().single()
        assertNotEquals(first, again)
        assertTrue(again.name.startsWith("$tip-"))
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
        mark()

        workspace().open(repo)

        assertEquals(emptyList(), listOf(staleFetch, staleSnapshot, staleRepo).filter { Files.exists(it) })
        val kept = listOf(freshFetch, freshSnapshot, liveRepo, notes, other, shortHash)
        assertEquals(kept, kept.filter { Files.exists(it) })
    }

    @Test
    fun `a sweep that meets an odd entry skips it, leaves links alone and still deletes the rest`() {
        TestGit.copyFixture("docs-only", remote)
        commitRemote()
        val stale = FileTime.from(start.minus(Duration.ofHours(48)))
        root.createDirectories()
        val file = root.resolve("odd-0123456789ab").also { it.writeText("a file where a repo directory belongs") }
        val dangling = Files.createSymbolicLink(root.resolve("fetch.dangling"), tmp.resolve("nowhere"))
        val outside = tmp.resolve("outside").also { it.createDirectories() }.also { it.resolve("keep.txt").writeText("keep") }
        Files.setLastModifiedTime(outside, stale)
        val link = Files.createSymbolicLink(root.resolve("fetch.link"), outside)
        val staleFetch = root.resolve("fetch.stale").also { it.createDirectories() }
        Files.setLastModifiedTime(staleFetch, stale)
        // A repo directory the sweep may not read: skipped, and the sweep goes on.
        val unreadable = root.resolve("locked-0123456789ab").also { it.createDirectories() }
        Files.setPosixFilePermissions(unreadable, emptySet())
        mark()

        workspace().open(repo)

        Files.setPosixFilePermissions(unreadable, PosixFilePermissions.fromString("rwx------"))
        assertTrue(Files.exists(unreadable))
        assertEquals(false, Files.exists(staleFetch))
        assertTrue(Files.exists(file) && Files.isSymbolicLink(dangling) && Files.isSymbolicLink(link))
        assertEquals("keep", outside.resolve("keep.txt").toFile().readText())
    }

    private val commit40 = "0123456789abcdef0123456789abcdef01234567"

    @Test
    fun `a root that does not exist is made and marked as Anubis's own`() {
        TestGit.copyFixture("docs-only", remote)
        commitRemote()
        assertEquals(false, Files.exists(root))

        workspace().open(repo)

        val marker = root.resolve(WORKSPACE_MARKER)
        assertTrue(Files.isRegularFile(marker))
        assertTrue(marker.toFile().readText().startsWith("Anubis's workspace: "), marker.toFile().readText())
        assertEquals(1, snapshots().size)
    }

    @Test
    fun `an empty root is marked, and a marker already there is kept as it is`() {
        TestGit.copyFixture("docs-only", remote)
        commitRemote()
        root.createDirectories()
        workspace().open(repo)
        assertTrue(Files.isRegularFile(root.resolve(WORKSPACE_MARKER)))

        root.resolve(WORKSPACE_MARKER).writeText("my own words\n")
        workspace().open(repo)
        assertEquals("my own words\n", root.resolve(WORKSPACE_MARKER).toFile().readText())
    }

    @Test
    fun `a workspace made before the marker, every entry one Anubis writes, is adopted once and then swept`() {
        TestGit.copyFixture("docs-only", remote)
        commitRemote()
        val stale = FileTime.from(start.minus(Duration.ofHours(48)))
        val oldSnapshot = root.resolve("adder-0123456789ab/$commit40-01234567.git").also { it.createDirectories() }
        val oldEmpty = root.resolve("gone-ba9876543210").also { it.createDirectories() }
        val oldFetch = root.resolve("fetch.4723618262861397812").also { it.createDirectories() }
        val sha256Snapshot = root.resolve("flow-0123456789ab/${"f".repeat(64)}-89abcdef.git").also { it.createDirectories() }
        // A fetch that was cut short leaves what `git init --bare` and `git fetch` make.
        val cutFetch = root.resolve("fetch.99").also { dir ->
            listOf("objects", "refs", "hooks", "info").forEach { dir.resolve(it).createDirectories() }
            listOf("HEAD", "config", "description", "FETCH_HEAD", "shallow.lock").forEach { dir.resolve(it).writeText("x") }
        }
        listOf(oldSnapshot, oldEmpty, oldFetch, cutFetch).forEach { Files.setLastModifiedTime(it, stale) }
        assertEquals(false, Files.exists(root.resolve(WORKSPACE_MARKER)))

        workspace().open(repo)

        assertTrue(Files.isRegularFile(root.resolve(WORKSPACE_MARKER)), "adopted")
        val left = listOf(oldSnapshot, oldEmpty, oldFetch, cutFetch).filter { Files.exists(it) }
        assertEquals(emptyList(), left, "and swept, as a marked root is")
        assertTrue(Files.exists(sha256Snapshot), "a fresh snapshot of the layout stays")
    }

    /** Roots that are not Anubis's, each made by a function: what a refused root may look like. */
    private fun foreignRoots(): Map<String, (Path) -> Unit> = mapOf(
        "a plain file" to { it.resolve("notes.txt").writeText("keep") },
        "a directory of somebody's" to {
            it.resolve("projects/app").createDirectories()
            it.resolve("projects/app/a.kt").writeText("a")
        },
        "a hidden file" to { it.resolve(".DS_Store").writeText("x") },
        "a repo directory that holds a file" to {
            it.resolve("adder-0123456789ab").createDirectories()
            it.resolve("adder-0123456789ab/readme.md").writeText("r")
        },
        "a repo directory that holds another directory" to { it.resolve("adder-0123456789ab/src.git").createDirectories() },
        "a repo directory that is a file" to { it.resolve("adder-0123456789ab").writeText("x") },
        "a fetch directory that is no fetch of ours" to { it.resolve("fetch.mine").createDirectories() },
        "a fetch that is a file" to { it.resolve("fetch.123").writeText("x") },
        "a fetch directory that holds somebody's files" to {
            it.resolve("fetch.123/src").createDirectories()
            it.resolve("fetch.123/src/a.kt").writeText("a")
        },
        "a link named like a repo directory" to {
            val outside = tmp.resolve("outside-of-root").also { dir -> dir.createDirectories() }
            outside.resolve("keep.txt").writeText("keep")
            Files.createSymbolicLink(it.resolve("adder-0123456789ab"), outside)
        },
        "an Anubis snapshot beside a file" to {
            it.resolve("adder-0123456789ab/$commit40-01234567.git").createDirectories()
            it.resolve("notes.txt").writeText("keep")
        },
        "a marker that is a directory" to { it.resolve(WORKSPACE_MARKER).createDirectories() },
        "a marker that is a link" to {
            val target = tmp.resolve("marker-target").also { file -> file.writeText("untouched") }
            Files.createSymbolicLink(it.resolve(WORKSPACE_MARKER), target)
        },
    )

    /** Removes everything under [dir], entry by entry and never into a link (`File.deleteRecursively` walks into a linked directory). */
    private fun clear(dir: Path) {
        if (Files.exists(dir)) Files.walk(dir).use { paths -> paths.toList().reversed().forEach { Files.delete(it) } }
    }

    @Test
    fun `a root that holds anything Anubis does not write is refused with its path and the marker, and not one file of it is touched`() {
        TestGit.copyFixture("docs-only", remote)
        commitRemote()
        val stale = FileTime.from(start.minus(Duration.ofHours(48)))
        foreignRoots().forEach { (name, make) ->
            clear(root)
            root.createDirectories()
            make(root)
            // Everything in it is old: a sweep would take all that it may.
            Files.walk(root).use { paths -> paths.filter { !Files.isSymbolicLink(it) }.forEach { Files.setLastModifiedTime(it, stale) } }
            val before = snapshotOf(root)

            val failure = assertFailsWith<RepoUnreadable> { workspace().open(repo) }

            val message = failure.message.orEmpty()
            assertTrue(message.startsWith("kotlin-service: the workspace $root is not marked as Anubis's own"), "$name: $message")
            assertTrue(WORKSPACE_MARKER in message, "$name: names the marker")
            assertEquals(before, snapshotOf(root), "$name: not a file of it was touched, made or removed")
            assertEquals(false, Files.isRegularFile(root.resolve(WORKSPACE_MARKER), LinkOption.NOFOLLOW_LINKS), name)
        }
        assertEquals("keep", tmp.resolve("outside-of-root/keep.txt").toFile().readText(), "nothing was followed out of the root")
        assertEquals("untouched", tmp.resolve("marker-target").toFile().readText(), "the marker's link was not written through")
    }

    @Test
    fun `a refused root fails the repo and the run goes on to the next one`() {
        TestGit.copyFixture("docs-only", remote)
        commitRemote()
        root.createDirectories()
        root.resolve("notes.txt").writeText("keep")
        val workspace = workspace()
        repeat(2) {
            assertFailsWith<RepoUnreadable> { workspace.open(repo) }
        }
        assertEquals(listOf("notes.txt"), root.listDirectoryEntries().map { it.name })
        // A local repo is no business of the root: it opens, and the foreign directory is not asked about.
        val local = TestGit.copyFixture("kotlin-cli", tmp.resolve("local"))
        TestGit.commitAll(local)
        assertEquals(TestGit.commitAll(local), workspace.open(RepoRef.of(local.toString())).commit)
        // Once the user marks it (the message says how), the root is theirs to give: a sweep then runs in it, as in any marked root.
        mark()
        assertTrue(workspace.open(repo).files.isNotEmpty())
        assertEquals("keep", root.resolve("notes.txt").toFile().readText(), "a file of the user's is never swept")
    }

    @Test
    fun `a root whose marker has gone since the open began is not swept`() {
        TestGit.copyFixture("docs-only", remote)
        commitRemote()
        val stale = FileTime.from(start.minus(Duration.ofHours(48)))
        mark()
        val staleFetch = root.resolve("fetch.1").also { it.createDirectories() }
        Files.setLastModifiedTime(staleFetch, stale)
        // The marker is taken away between the claim and the sweep (here, while the remote's tip is asked).
        val git = scriptedGit(
            "unmarking-git",
            "case \"\$3\" in ls-remote) rm -f \"\$2/$WORKSPACE_MARKER\";; esac; exec git \"\$@\"",
        )

        val tree = workspace(git = git).open(repo)

        assertTrue(tree.files.isNotEmpty())
        assertTrue(Files.exists(staleFetch), "no sweep ran in a root that does not hold its marker")
    }

    @Test
    fun `a sweep never looks into a link or a plain file that is named like a repo directory`() {
        TestGit.copyFixture("docs-only", remote)
        commitRemote()
        val stale = FileTime.from(start.minus(Duration.ofHours(48)))
        val outside = tmp.resolve("outside").also { it.createDirectories() }
        val foreignSnapshot = outside.resolve("foo.git").also { it.createDirectories() }
        foreignSnapshot.resolve("keep.txt").writeText("keep")
        listOf(outside, foreignSnapshot).forEach { Files.setLastModifiedTime(it, stale) }
        mark()
        val link = Files.createSymbolicLink(root.resolve("x-0123456789ab"), outside)
        val plain = root.resolve("y-0123456789ab").also { it.writeText("a file") }

        workspace().open(repo)

        assertEquals("keep", foreignSnapshot.resolve("keep.txt").toFile().readText(), "the outside snapshot-like directory survives")
        assertTrue(Files.isSymbolicLink(link) && Files.isDirectory(outside), "so do the link and its target")
        assertTrue(Files.exists(plain))
    }

    @Test
    fun `a snapshot that was stale but is the one in use survives the sweep and is not fetched again`() {
        TestGit.copyFixture("docs-only", remote)
        commitRemote()
        val workspace = workspace()
        workspace.open(repo)
        val snapshot = snapshots().single()
        // Stale on disk, but the tip is still its commit: the open chooses it, touches it, and only then sweeps.
        Files.setLastModifiedTime(snapshot, FileTime.from(start.minus(Duration.ofHours(48))))
        workspace.open(repo)
        assertEquals(listOf(snapshot), snapshots())
        assertTrue(Files.getLastModifiedTime(snapshot).toInstant() >= start)
    }

    private fun scriptedGit(name: String, body: String) = Git(
        TestGit.script(tmp.resolve(name), body).toString(),
        Duration.ofSeconds(30),
        mapOf("GIT_CONFIG_GLOBAL" to "/dev/null", "GIT_ALLOW_PROTOCOL" to "file"),
    )

    @Test
    fun `a snapshot that has gone by the time it is touched is fetched again`() {
        TestGit.copyFixture("docs-only", remote)
        val commit = commitRemote()
        val workspace = workspace()
        workspace.open(repo)
        val gone = snapshots().single()
        // A link whose target is gone: listed like a snapshot, but it cannot be touched.
        val repoDir = gone.parent
        gone.toFile().deleteRecursively()
        Files.createSymbolicLink(repoDir.resolve("$commit-dead.git"), tmp.resolve("nowhere"))

        assertEquals(commit, workspace.open(repo).commit)
        assertEquals(listOf("$commit-"), snapshots().filter { !Files.isSymbolicLink(it) }.map { it.name.take(commit.length + 1) })
    }

    @Test
    fun `a snapshot that vanishes while it is being read is fetched again, once`() {
        TestGit.copyFixture("docs-only", remote)
        val commit = commitRemote()
        workspace().open(repo)
        val first = snapshots().single()
        val marker = tmp.resolve("taken")
        // The first listing of a tree finds its snapshot gone (another run's sweep took it); the next ones are real.
        val git = scriptedGit(
            "vanishing-git",
            "case \"\$3\" in ls-tree) if [ ! -e '$marker' ]; then touch '$marker'; rm -rf \"\$2\"; fi;; esac; exec git \"\$@\"",
        )

        val tree = workspace(git = git).open(repo)

        assertEquals(commit, tree.commit)
        assertEquals(listOf("README.md", "docs/glossary.md", "docs/guide.md"), tree.files.map { it.path })
        val now = snapshots().single()
        assertNotEquals(first, now)
        assertTrue(now.name.startsWith("$commit-"))
    }

    @Test
    fun `a snapshot that is there but cannot be read is RepoUnreadable, not fetched again`() {
        TestGit.copyFixture("docs-only", remote)
        val commit = commitRemote()
        workspace().open(repo)
        val snapshot = snapshots().single()
        snapshot.listDirectoryEntries().forEach { it.toFile().deleteRecursively() }
        val failure = assertFailsWith<RepoUnreadable> { workspace().open(repo) }
        assertTrue(failure.message.orEmpty().startsWith("the tree of $commit cannot be listed: "), failure.message)
        assertEquals(listOf(snapshot), snapshots())
    }

    @Test
    fun `a repo directory that vanishes during the fetch is made again`() {
        TestGit.copyFixture("docs-only", remote)
        val commit = commitRemote()
        // Another run's sweep takes the (still empty) repo directory while this fetch is running.
        val git = scriptedGit(
            "sweeping-git",
            "case \"\$3\" in fetch) rmdir \"\$(dirname \"\$2\")\"/kotlin-service-* 2>/dev/null;; esac; exec git \"\$@\"",
        )

        val tree = workspace(git = git).open(repo)

        assertEquals(commit, tree.commit)
        assertTrue(snapshots().single().name.startsWith("$commit-"))
        assertEquals(emptyList(), root.listDirectoryEntries("fetch.*"))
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
    fun `a directory and its commit give equal facts, build output and dependencies included`() {
        val local = TestGit.copyFixture("kotlin-cli", tmp.resolve("with-build"))
        listOf("build/classes/Gen.kt", "core/build/Gen.kt", ".gradle/caches/X.kt", "web/node_modules/y/package.json").forEach {
            local.resolve(it).also { file -> file.parent.createDirectories() }.writeText("{}")
        }
        TestGit.commitAll(local)

        val committed = workspace().open(RepoRef.of(local.toString()))
        assertTrue(committed.files.any { it.path == "build/classes/Gen.kt" }, "the commit does hold the build output")
        val facts = FactDetector.detect(committed)
        assertEquals(FactDetector.detect(DirectoryTree(local)), facts)
        assertEquals(mapOf(Trait.KOTLIN to 1), facts.languages)
        assertEquals(setOf(Trait.KOTLIN, Trait.GRADLE), facts.traits)
    }

    @Test
    fun `a symlink to a local directory or repo is read like the directory or repo`() {
        val plain = TestGit.copyFixture("kotlin-service", tmp.resolve("plain"))
        val plainLink = Files.createSymbolicLink(tmp.resolve("plain-link"), plain)
        val viaLink = workspace().open(RepoRef.of(plainLink.toString()))
        assertNull(viaLink.commit)
        assertEquals(FactDetector.detect(DirectoryTree(TestGit.fixture("kotlin-service"))), FactDetector.detect(viaLink))
        assertTrue(viaLink.files.isNotEmpty())

        val repoDir = TestGit.copyFixture("kotlin-cli", tmp.resolve("repo"))
        val commit = TestGit.commitAll(repoDir)
        val repoLink = Files.createSymbolicLink(tmp.resolve("repo-link"), repoDir)
        val committed = workspace().open(RepoRef.of(repoLink.toString()))
        assertEquals(commit, committed.commit)
        assertEquals(DirectoryTree(TestGit.fixture("kotlin-cli")).files, committed.files)

        val dangling = Files.createSymbolicLink(tmp.resolve("dangling"), tmp.resolve("nowhere"))
        assertEquals("$dangling is not a directory", assertFailsWith<RepoUnreadable> { workspace().open(RepoRef.of("$dangling")) }.message)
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
    fun `the symlinks of a git tree are listed with their targets as written, never followed`() {
        remote.createDirectories()
        remote.resolve("real.txt").writeText("real")
        remote.resolve("docs").createDirectories()
        Files.createSymbolicLink(remote.resolve("link.txt"), Path.of("real.txt"))
        Files.createSymbolicLink(remote.resolve("docs/up.md"), Path.of("../real.txt"))
        Files.createSymbolicLink(remote.resolve("docs/abs"), Path.of("/etc/hosts"))
        Files.createSymbolicLink(remote.resolve("dangling"), Path.of("nowhere"))
        listOf("node_modules/.bin", "fixtures/repos/x", "src/test/resources").forEach { remote.resolve(it).createDirectories() }
        Files.createSymbolicLink(remote.resolve("node_modules/.bin/tool"), Path.of("../tool/cli.js"))
        Files.createSymbolicLink(remote.resolve("fixtures/repos/x/CLAUDE.md"), Path.of("AGENTS.md"))
        Files.createSymbolicLink(remote.resolve("src/test/resources/l"), Path.of("x"))
        TestGit.commitAll(remote)
        val tree = workspace().open(repo)
        assertEquals(listOf("real.txt"), tree.files.map { it.path })
        assertEquals(
            mapOf("dangling" to "nowhere", "docs/abs" to "/etc/hosts", "docs/up.md" to "../real.txt", "link.txt" to "real.txt"),
            tree.links,
        )
        assertEquals(listOf("dangling", "docs/abs", "docs/up.md", "link.txt"), tree.links.keys.toList())
        val plain = workspace().open(RepoRef.of(tmp.resolve("no-links").also { it.createDirectories() }.toString()))
        assertEquals(emptyMap(), plain.links)
    }

    @Test
    fun `a symlink that cannot be read, or more symlinks than the bound, is RepoUnreadable when the links are asked for`() {
        val one = "printf '100644 blob abc123 5\\ta.txt\\000120000 blob abc999 3\\tl.txt\\000'"
        val broken = TestGit.script(tmp.resolve("broken-links-git"), "case \"\$3\" in ls-tree) $one;; *) echo nope >&2; exit 1;; esac")
        val tree = GitTree(Git(broken.toString(), Duration.ofSeconds(10)), tmp, "abc")
        assertEquals(listOf("a.txt"), tree.files.map { it.path })
        assertEquals(
            "the symlink l.txt cannot be read: git cat-file blob abc999 failed: nope",
            assertFailsWith<RepoUnreadable> { tree.links }.message,
        )
        val many = "i=0; while [ \$i -le 1000 ]; do printf '120000 blob abc123 3\\tl%d\\000' \$i; i=\$((i+1)); done"
        val flood = TestGit.script(tmp.resolve("flood-git"), "case \"\$3\" in ls-tree) $many;; *) echo nope >&2; exit 1;; esac")
        val flooded = GitTree(Git(flood.toString(), Duration.ofSeconds(10)), tmp, "abc")
        assertEquals(emptyList(), flooded.files)
        assertEquals("the tree of abc has more than 1000 symlinks", assertFailsWith<RepoUnreadable> { flooded.links }.message)
        val foreign = many.replace("tl%d", "tnode_modules/.bin/l%d")
        val foreignFlood = TestGit.script(tmp.resolve("foreign-git"), "case \"\$3\" in ls-tree) $foreign;; *) echo nope >&2; exit 1;; esac")
        assertEquals(emptyMap(), GitTree(Git(foreignFlood.toString(), Duration.ofSeconds(10)), tmp, "abc").links)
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
