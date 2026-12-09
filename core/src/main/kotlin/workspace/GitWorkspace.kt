package ch.nokillswit.anubis.workspace

import ch.nokillswit.anubis.git.Git
import ch.nokillswit.anubis.git.GitException
import ch.nokillswit.anubis.model.Limits
import ch.nokillswit.anubis.model.RepoRef
import ch.nokillswit.anubis.model.RepoTree
import ch.nokillswit.anubis.model.RepoUnreadable
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.FileTime
import java.security.MessageDigest
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.HexFormat
import java.util.UUID
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name

private const val HTTPS = "https://"
private const val FETCH_SECONDS = 120L

/** How long a snapshot or a fetch directory may go unused before the next open deletes it. */
private const val RETENTION_HOURS = 24L
private val RETENTION: Duration = Duration.ofHours(RETENTION_HOURS)

/** A directory of fetches in progress; `.` keeps it apart from a repo's directory (`<name>-<12 hex>`, [REPO_DIR]). */
private const val TEMP_PREFIX = "fetch."
private val COMMIT = Regex("^[0-9a-f]{40,64}$")
private const val DIGEST_CHARS = 12
private const val NONCE_CHARS = 8

/** A repo's tree at a commit, kept in [dir]. */
private class Snapshot(val dir: Path, val commit: String)

/**
 * Where a repo's files come from, kept under [root] (`~/.local/share/anubis/workspace`).
 *
 * A remote repo (an https address) is fetched shallow, once per commit, into an immutable bare snapshot
 * `<root>/<name>-<hash12>/<sha>-<nonce>.git`; its files are read from the object store, never checked out. No lock: two runs
 * may fetch the same tip, and both snapshots are valid. Every open deletes snapshots and fetch directories not used for
 * 24 hours (a reuse counts as a use, and the snapshot an open is about to read is touched before the sweep, so a sweep never
 * takes it; the sweep is best effort, and a snapshot that vanishes anyway is fetched again). **Only in a root that is marked as
 * Anubis's own** ([WORKSPACE_MARKER], [OwnedRoot]): a root that is new or empty is marked, a workspace made before the marker existed
 * (every entry is one Anubis writes) is marked once, and any other root is refused, untouched, as that repo's [RepoUnreadable] (a
 * wrong `ANUBIS_WORKSPACE` never has a file deleted). A local repo is read in place at
 * HEAD (uncommitted edits are not assessed); a local directory without `.git` is walked as files. Any git or IO failure is
 * [RepoUnreadable].
 *
 * [remoteOf] says where to fetch a remote repo from (its address; tests point it at a `file://` repository).
 */
class GitWorkspace(
    val root: Path,
    private val git: Git,
    private val clock: Clock,
    private val limits: Limits = Limits(),
    private val fetchTimeout: Duration = Duration.ofSeconds(FETCH_SECONDS),
    private val remoteOf: (RepoRef) -> String = { it.address },
) : Workspace {
    override fun open(repo: RepoRef): RepoTree = try {
        if (repo.address.startsWith(HTTPS)) remote(repo) else local(repo)
    } catch (e: GitException) {
        throw RepoUnreadable("${repo.name}: ${e.message}", e)
    } catch (e: IOException) {
        throw RepoUnreadable("${repo.name}: ${e.message}", e)
    }

    private fun local(repo: RepoRef): RepoTree {
        // The real path: a symlinked repo is read like the directory it points at.
        val dir = try {
            Path.of(repo.address).toRealPath()
        } catch (_: IOException) {
            throw RepoUnreadable("${repo.address} is not a directory")
        }
        if (!Files.isDirectory(dir)) throw RepoUnreadable("${repo.address} is not a directory")
        if (!Files.exists(dir.resolve(".git"))) return DirectoryTree(dir, limits)
        val commit = git.text(dir, listOf("rev-parse", "--verify", "HEAD^{commit}")).trim()
        return GitTree(git, dir, commit, limits)
    }

    private fun remote(repo: RepoRef): RepoTree {
        val owned = OwnedRoot.claim(root)
        val url = remoteOf(repo)
        val repoDir = root.resolve("${repo.name}-${HexFormat.of().formatHex(sha256(repo.address)).take(DIGEST_CHARS)}")
        // The snapshot in use is chosen, and touched (so it is no longer stale), BEFORE the sweep: the sweep cannot take it.
        val reused = snapshotOf(repoDir, tip(url))
        Sweep(owned, clock.instant().minus(RETENTION)).run()
        return reused?.let(::reuse) ?: treeOf(fetch(url, repoDir))
    }

    private fun treeOf(snapshot: Snapshot): RepoTree = GitTree(git, snapshot.dir, snapshot.commit, limits)

    /** The tree of [snapshot], or null when it is gone (another run's sweep took it): the caller fetches again. */
    private fun reuse(snapshot: Snapshot): RepoTree? = try {
        treeOf(snapshot)
    } catch (e: RepoUnreadable) {
        if (Files.isDirectory(snapshot.dir)) throw e else null
    }

    /** The commit the remote's HEAD is at now. */
    private fun tip(url: String): String {
        val line = git.text(root, listOf("ls-remote", "--", url, "HEAD")).lines().first()
        return line.substringBefore('\t').takeIf { COMMIT.matches(it) } ?: throw RepoUnreadable("the remote has no commit at HEAD")
    }

    /** The snapshot of [commit] in [repoDir], when there is one that can still be touched; reusing it counts as a use. */
    private fun snapshotOf(repoDir: Path, commit: String): Snapshot? {
        val dir = repoDir.takeIf { Files.isDirectory(it) }?.let { it.listDirectoryEntries("$commit-*.git").firstOrNull() } ?: return null
        return try {
            Files.setLastModifiedTime(dir, FileTime.from(clock.instant()))
            Snapshot(dir, commit)
        } catch (_: IOException) {
            null // gone since it was listed: another run's sweep took it, so this open fetches it again
        }
    }

    /** A shallow bare fetch of HEAD into a temporary directory, then an atomic rename into [repoDir]. */
    private fun fetch(url: String, repoDir: Path): Snapshot {
        val temp = Files.createTempDirectory(root, TEMP_PREFIX)
        try {
            Files.createDirectories(repoDir)
            git.text(temp, listOf("init", "--bare", "-q"))
            git.text(
                temp,
                listOf("fetch", "-q", "--depth", "1", "--no-tags", "--no-recurse-submodules", "--", url, "+HEAD:refs/anubis/head"),
                fetchTimeout,
            )
            val commit = git.text(temp, listOf("rev-parse", "--verify", "refs/anubis/head^{commit}")).trim()
            val dir = repoDir.resolve("$commit-${UUID.randomUUID().toString().take(NONCE_CHARS)}.git")
            // A use from the start: another run's sweep must not find the snapshot stale (a rename keeps the time).
            Files.setLastModifiedTime(temp, FileTime.from(clock.instant()))
            place(temp, repoDir, dir)
            return Snapshot(dir, commit)
        } finally {
            // Only the directory this call made a moment ago, in a root already claimed as Anubis's: never an entry that was there.
            temp.toFile().deleteRecursively()
        }
    }

    /** Moves [temp] to [dir]; a [repoDir] that has vanished (another run's sweep took it, empty) is made again, once. */
    private fun place(temp: Path, repoDir: Path, dir: Path) {
        try {
            Files.move(temp, dir, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: NoSuchFileException) {
            Files.createDirectories(repoDir)
            Files.move(temp, dir, StandardCopyOption.ATOMIC_MOVE)
        }
    }

    private fun sha256(text: String): ByteArray = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
}

/**
 * Deletes what has not been used since [cutoff]: fetch directories, snapshots, and a repo directory left empty, in a root that holds
 * its marker (checked again here: a root whose marker has gone since it was claimed is left alone). Best effort: an entry that is
 * odd, unreadable, or already taken by another run's sweep is skipped, and never fails an open.
 */
private class Sweep(private val owned: OwnedRoot, private val cutoff: Instant) {
    fun run() {
        if (!owned.holdsMarker()) return
        for (entry in owned.path.listDirectoryEntries()) {
            try {
                expireIn(entry)
            } catch (_: IOException) {
                // skipped: the next open sweeps again
            }
        }
    }

    private fun expireIn(entry: Path) {
        // Only a real directory is looked into: a link (to anybody's files) or a plain file is nobody's repo directory or fetch.
        if (!Files.isDirectory(entry, LinkOption.NOFOLLOW_LINKS)) return
        if (REPO_DIR.matches(entry.name)) {
            entry.listDirectoryEntries("*.git").forEach(::expire)
            if (entry.listDirectoryEntries().isEmpty()) Files.delete(entry)
        } else if (entry.name.startsWith(TEMP_PREFIX)) {
            expire(entry)
        }
    }

    /** A symbolic link is nobody's snapshot or fetch: it is left alone, never followed into somebody else's files. */
    private fun expire(path: Path) {
        if (Files.isSymbolicLink(path)) return
        if (Files.getLastModifiedTime(path).toInstant().isBefore(cutoff)) path.toFile().deleteRecursively()
    }
}
