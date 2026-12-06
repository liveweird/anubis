package ch.nokillswit.anubis.workspace

import ch.nokillswit.anubis.git.Git
import ch.nokillswit.anubis.git.GitException
import ch.nokillswit.anubis.model.Limits
import ch.nokillswit.anubis.model.RepoRef
import ch.nokillswit.anubis.model.RepoTree
import ch.nokillswit.anubis.model.RepoUnreadable
import java.io.IOException
import java.nio.file.Files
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

/** A directory of fetches in progress; `.` keeps it apart from a repo's directory (`<name>-<12 hex>`). */
private const val TEMP_PREFIX = "fetch."
private val REPO_DIR = Regex("^.+-[0-9a-f]{12}$")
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
 * 24 hours (a reuse counts as a use). A local repo is read in place at HEAD (uncommitted edits are not assessed); a local
 * directory without `.git` is walked as files. Any git or IO failure is [RepoUnreadable].
 *
 * [remoteOf] says where to fetch a remote repo from (its address; tests point it at a `file://` repository).
 */
class GitWorkspace(
    private val root: Path,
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
        val dir = Path.of(repo.address)
        if (!Files.isDirectory(dir)) throw RepoUnreadable("${repo.address} is not a directory")
        if (!Files.exists(dir.resolve(".git"))) return DirectoryTree(dir, limits)
        val commit = git.text(dir, listOf("rev-parse", "--verify", "HEAD^{commit}")).trim()
        return GitTree(git, dir, commit, limits)
    }

    private fun remote(repo: RepoRef): RepoTree {
        Files.createDirectories(root)
        sweep()
        val url = remoteOf(repo)
        val repoDir = root.resolve("${repo.name}-${HexFormat.of().formatHex(sha256(repo.address)).take(DIGEST_CHARS)}")
        val snapshot = snapshotOf(repoDir, tip(url)) ?: fetch(url, repoDir)
        return GitTree(git, snapshot.dir, snapshot.commit, limits)
    }

    /** The commit the remote's HEAD is at now. */
    private fun tip(url: String): String {
        val line = git.text(root, listOf("ls-remote", "--", url, "HEAD")).lines().first()
        return line.substringBefore('\t').takeIf { COMMIT.matches(it) } ?: throw RepoUnreadable("the remote has no commit at HEAD")
    }

    /** The snapshot of [commit] in [repoDir], when there is one; reusing it counts as a use. */
    private fun snapshotOf(repoDir: Path, commit: String): Snapshot? {
        val dir = repoDir.takeIf { Files.isDirectory(it) }?.let { it.listDirectoryEntries("$commit-*.git").firstOrNull() } ?: return null
        Files.setLastModifiedTime(dir, FileTime.from(clock.instant()))
        return Snapshot(dir, commit)
    }

    /** A shallow bare fetch of HEAD into a temporary directory, then an atomic rename into [repoDir]. */
    private fun fetch(url: String, repoDir: Path): Snapshot {
        val temp = Files.createTempDirectory(root, TEMP_PREFIX)
        try {
            git.text(temp, listOf("init", "--bare", "-q"))
            git.text(
                temp,
                listOf("fetch", "-q", "--depth", "1", "--no-tags", "--no-recurse-submodules", "--", url, "+HEAD:refs/anubis/head"),
                fetchTimeout,
            )
            val commit = git.text(temp, listOf("rev-parse", "--verify", "refs/anubis/head^{commit}")).trim()
            Files.createDirectories(repoDir)
            val dir = repoDir.resolve("$commit-${UUID.randomUUID().toString().take(NONCE_CHARS)}.git")
            Files.move(temp, dir, StandardCopyOption.ATOMIC_MOVE)
            Files.setLastModifiedTime(dir, FileTime.from(clock.instant()))
            return Snapshot(dir, commit)
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /** Deletes what has not been used for a day: fetch directories, snapshots, and a repo directory left empty. */
    private fun sweep() {
        val cutoff = clock.instant().minus(RETENTION)
        for (entry in root.listDirectoryEntries()) {
            if (REPO_DIR.matches(entry.name)) {
                entry.listDirectoryEntries("*.git").forEach { expire(it, cutoff) }
                if (entry.listDirectoryEntries().isEmpty()) Files.delete(entry)
            } else if (entry.name.startsWith(TEMP_PREFIX)) {
                expire(entry, cutoff)
            }
        }
    }

    private fun expire(path: Path, cutoff: Instant) {
        if (Files.getLastModifiedTime(path).toInstant().isBefore(cutoff)) path.toFile().deleteRecursively()
    }

    private fun sha256(text: String): ByteArray = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
}
