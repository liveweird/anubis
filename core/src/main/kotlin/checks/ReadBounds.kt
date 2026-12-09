package ch.nokillswit.anubis.checks

/**
 * The bounds on what a check of the repo's own source files reads ([SourceFiles]): [Suppressions] and the function checks
 * ([KotlinFunctions], [ScriptFunctions]) hold the same numbers, and a test narrows them. Past [maxFiles] files, [maxBytes] in one
 * file or [maxTotalBytes] in all a repo is refused, never sampled; the files are read in batches of at most [batchBytes].
 */
class ReadBounds(
    val maxFiles: Int = MAX_FILES,
    val maxBytes: Int = ManifestFiles.MAX_BYTES,
    val maxTotalBytes: Long = MAX_TOTAL_BYTES,
    val batchBytes: Long = BATCH_BYTES,
) {
    companion object {
        /** The most source files read: a repo with more is refused, not sampled. */
        const val MAX_FILES = 20_000

        /** The most bytes of source read in all: 256 MiB. */
        const val MAX_TOTAL_BYTES = 256L * 1024 * 1024

        /** The most bytes read at a time: 8 MiB, well under the 64 MiB one `git cat-file --batch` answer is held to. */
        const val BATCH_BYTES = 8L * 1024 * 1024
    }
}
