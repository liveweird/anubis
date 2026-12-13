package ch.nokillswit.anubis.checks

import ch.nokillswit.anubis.model.OwnFiles
import ch.nokillswit.anubis.model.RepoFile
import ch.nokillswit.anubis.model.RepoTree

/** The two families of source file the `suppressions` check reads. */
internal enum class SourceLanguage { KOTLIN, SCRIPT }

/**
 * The repo's own Kotlin, TypeScript and JavaScript files, and how to read them in batches (DESIGN.md M2-7). A file is a source
 * file when it is the repo's own ([OwnFiles.isOwn]) and the text after the last dot of its name is, case-sensitively, `kt` or
 * `kts` (Kotlin), or `ts`, `tsx`, `mts`, `cts`, `js`, `jsx`, `mjs` or `cjs` (script). Tests, build scripts and declaration files
 * count, and generated code is not told apart.
 */
internal object SourceFiles {
    private val KOTLIN = setOf("kt", "kts")
    private val SCRIPT = setOf("ts", "tsx", "mts", "cts", "js", "jsx", "mjs", "cjs")

    /** The language of the file at [path], or `null` when it is no source file (by the text after the last dot of its name). */
    fun language(path: String): SourceLanguage? {
        val name = path.substringAfterLast('/')
        if ('.' !in name) return null
        return when (name.substringAfterLast('.')) {
            in KOTLIN -> SourceLanguage.KOTLIN
            in SCRIPT -> SourceLanguage.SCRIPT
            else -> null
        }
    }

    /**
     * The source files of [tree] in path order. Checked on the listing, before any file is read, so a bound is never a partial
     * count: more than [maxFiles] files, a file over [maxBytes], or more than [maxTotalBytes] in all is [UnreadableManifest]. Only
     * the files whose path [which] accepts are in the list and under those bounds.
     */
    fun of(tree: RepoTree, maxFiles: Int, maxBytes: Int, maxTotalBytes: Long, which: (String) -> Boolean = { true }): List<RepoFile> {
        val files = tree.files.filter { language(it.path) != null && OwnFiles.isOwn(it.path) && which(it.path) }
        if (files.size > maxFiles) refuse("the repo has ${files.size} files to read, over the $maxFiles read")
        files.firstOrNull { it.size > maxBytes }?.let { refuse("${it.path} is ${it.size} bytes, over the $maxBytes bytes read") }
        val total = files.sumOf { it.size }
        if (total > maxTotalBytes) refuse("the files to read are $total bytes in all, over the $maxTotalBytes read")
        return files
    }

    private fun refuse(reason: String): Nothing = throw UnreadableManifest(reason)

    /** [files] in order, cut greedily into batches of at most [batchBytes]; a file larger than a batch gets one of its own. */
    fun batches(files: List<RepoFile>, batchBytes: Long): List<List<RepoFile>> {
        val batches = mutableListOf<List<RepoFile>>()
        var current = mutableListOf<RepoFile>()
        var bytes = 0L
        for (file in files) {
            if (current.isNotEmpty() && bytes + file.size > batchBytes) {
                batches += current
                current = mutableListOf()
                bytes = 0L
            }
            current += file
            bytes += file.size
        }
        if (current.isNotEmpty()) batches += current
        return batches
    }
}
