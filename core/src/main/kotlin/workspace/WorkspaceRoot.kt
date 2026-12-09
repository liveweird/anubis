package ch.nokillswit.anubis.workspace

import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name

/**
 * The file that says a directory is Anubis's own workspace. The sweep and every deletion of an entry of the root run only while
 * the root holds it, so a wrong `ANUBIS_WORKSPACE` (a home directory, a project) can never have its files deleted by a sweep.
 */
const val WORKSPACE_MARKER = ".anubis-workspace"

private const val MARKER_TEXT = "Anubis's workspace: shallow snapshots of the repos it assesses. Anubis deletes snapshots here that " +
    "have not been used for 24 hours, only while this file is present. Delete this file to stop that.\n"

/** A repo's directory: `<name>-<12 hex>`. */
internal val REPO_DIR = Regex("^.+-[0-9a-f]{12}$")

/** A snapshot: `<commit>-<8 hex>.git`. */
private val SNAPSHOT_DIR = Regex("^[0-9a-f]{40,64}-[0-9a-f]{8}\\.git$")

/** A fetch in progress: `fetch.` and the digits `Files.createTempDirectory` appends. */
private val FETCH_DIR = Regex("^fetch\\.[0-9]{1,20}$")

/** What a fetch directory holds: the bare repository `git init --bare` makes and `git fetch` adds to (and a lock git is writing). */
private val BARE_REPO_ENTRIES = setOf(
    "HEAD", "config", "description", "hooks", "info", "objects", "refs", "branches", "FETCH_HEAD", "shallow", "packed-refs", "logs",
)

/**
 * A workspace root that holds [WORKSPACE_MARKER]: the only thing a sweep takes. It is made by [claim] alone.
 *
 * A root is claimed when it is new or empty (the marker is written), when it already holds the marker, and, **once, to migrate**
 * a workspace made before the marker existed, when every entry in it is something Anubis itself writes: a directory
 * `<name>-<12 hex>` holding only directories `<commit>-<8 hex>.git` (or nothing), or a directory `fetch.<digits>` that is empty or holds
 * only what a fetch leaves (a bare repository's files). Then
 * the marker is written and the root is Anubis's from then on. A root that has anything else is refused, and left exactly as it
 * is: nothing is written to it, let alone deleted from it.
 */
internal class OwnedRoot private constructor(val path: Path) {
    /** Whether the root still holds its marker (it may have been taken away since [claim]). */
    fun holdsMarker(): Boolean = isMarker(path.resolve(WORKSPACE_MARKER))

    companion object {
        /** The root at [root], made if it does not exist; an [IOException] naming the path and the marker when it is not Anubis's. */
        fun claim(root: Path): OwnedRoot {
            Files.createDirectories(root)
            val marker = root.resolve(WORKSPACE_MARKER)
            if (!isMarker(marker)) {
                val foreign = root.listDirectoryEntries().firstOrNull { it.name == WORKSPACE_MARKER || !isAnubisEntry(it) }
                if (foreign != null) throw IOException(refusal(root, foreign))
                Files.writeString(marker, MARKER_TEXT)
            }
            return OwnedRoot(root)
        }

        /** A regular file, not a link to one: a marker is never followed anywhere. */
        private fun isMarker(path: Path): Boolean = Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)

        private fun isAnubisEntry(entry: Path): Boolean = Files.isDirectory(entry, LinkOption.NOFOLLOW_LINKS) &&
            ((FETCH_DIR.matches(entry.name) && entry.listDirectoryEntries().all(::isFetchContent)) ||
                (REPO_DIR.matches(entry.name) && entry.listDirectoryEntries().all(::isSnapshot)))

        private fun isFetchContent(entry: Path): Boolean = entry.name in BARE_REPO_ENTRIES || entry.name.endsWith(".lock")

        private fun isSnapshot(entry: Path): Boolean =
            Files.isDirectory(entry, LinkOption.NOFOLLOW_LINKS) && SNAPSHOT_DIR.matches(entry.name)

        private fun refusal(root: Path, foreign: Path): String = "the workspace $root is not marked as Anubis's own and holds " +
            "${foreign.name}, which Anubis did not write: nothing in it was touched. Point ANUBIS_WORKSPACE at a new or empty directory, " +
            "or, if this directory really is Anubis's workspace, create the file $WORKSPACE_MARKER in it"
    }
}
