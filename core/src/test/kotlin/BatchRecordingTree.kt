package ch.nokillswit.anubis

import ch.nokillswit.anubis.model.RepoFile
import ch.nokillswit.anubis.model.RepoTree

/** Records the size of each [RepoTree.read] request. */
class BatchRecordingTree(private val inner: MemoryTree) : RepoTree by inner {
    val batches = mutableListOf<Int>()

    override fun read(files: List<RepoFile>): Map<String, String> = inner.read(files).also { batches += files.size }
}
