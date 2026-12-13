package ch.nokillswit.anubis.facts

import ch.nokillswit.anubis.checks.ReadBounds
import ch.nokillswit.anubis.model.Limits
import ch.nokillswit.anubis.model.RepoFile
import ch.nokillswit.anubis.model.RepoTree
import ch.nokillswit.anubis.model.RepoUnreadable

/**
 * A read the detector means to make: the first [cap] bytes of [file]. A file over [cap] is refused when [strict] (half a manifest
 * would be a wrong answer) and cut otherwise.
 */
internal class Want(val file: RepoFile, val cap: Int, val strict: Boolean) {
    /** The bytes the read takes. */
    val bytes: Int = minOf(file.size, cap.toLong()).toInt()

    /** Whether the read takes the whole file, which is what one `git cat-file --batch` can serve without reading more than the cap. */
    val whole: Boolean get() = bytes.toLong() == file.size
}

/**
 * The detector's file reads, counted against [Limits.maxReads] in the order they are consumed. A [Plan] is a list of reads the
 * caller takes one by one, in order, and may stop taking at any point (`any` stops at its first match): each read is checked and
 * counted when it is taken, so the bound that fails first is the one the caller reaches first, as with one read per file. What
 * changes is how the text arrives: when a read is taken that is not at hand, it is fetched with the whole files after it that a
 * later [Plan.take] is sure to take as they are (no refusal, within the read count and [batchBytes]) in one [RepoTree.read]
 * (one git command). A file the plan only cuts (over its cap) is read with [RepoTree.head], so no more bytes are read than the
 * cap allows.
 */
internal class FileReads(
    private val tree: RepoTree,
    private val limits: Limits,
    private val batchBytes: Long = ReadBounds.BATCH_BYTES,
) {
    private var reads = 0

    fun plan(wants: List<Want>) = Plan(wants)

    inner class Plan(private val wants: List<Want>) {
        private var next = 0
        private val ahead = HashMap<String, String>()

        /** The text of the next read of the plan; [RepoUnreadable] when that read is refused, over the count or cannot be done. */
        fun take(): String {
            val index = next++
            val want = wants[index]
            if (want.strict && want.file.size > want.cap) throw RepoUnreadable("${want.file.path} is larger than ${want.cap} bytes")
            reads++
            if (reads > limits.maxReads) throw RepoUnreadable("reading the repo takes more than ${limits.maxReads} file reads")
            return ahead.remove(want.file.path) ?: if (want.whole) batch(index) else cut(want)
        }

        private fun cut(want: Want): String =
            tree.head(want.file.path, want.bytes) ?: throw RepoUnreadable("${want.file.path} is listed but cannot be read")

        /** The read at [index] and the whole files after it that will be taken as they are, with one command; the first is returned. */
        private fun batch(index: Int): String {
            val batch = mutableListOf<Want>()
            var bytes = 0L
            for (want in wants.subList(index, wants.size)) {
                val room = batch.isEmpty() || bytes + want.bytes <= batchBytes
                if (!want.whole || reads + batch.size > limits.maxReads || !room) break
                batch += want
                bytes += want.bytes
            }
            val texts = tree.read(batch.map { it.file })
            val path = wants[index].file.path
            ahead += texts - path
            return texts.getValue(path)
        }
    }
}
