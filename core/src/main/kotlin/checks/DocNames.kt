package ch.nokillswit.anubis.checks

import ch.nokillswit.anubis.model.OwnFiles
import ch.nokillswit.anubis.model.RepoTree

/**
 * The bare file names a document writes in code spans (DESIGN.md M2-6c): `Main.kt`, `build.gradle.kts`, `Foo.kt:12`, one segment
 * (no `/`) of `[A-Za-z0-9_.@+-]` that does not start with a dot and ends in `.ext` (letters and digits), with an optional `:N` or
 * `:N-M`. What the name's extension says about whether the repo's own sources have it is the caller's: [extension]. A span is
 * read by hand, never by a regex, and is no name when it is over [Markdown.MAX_PATH_CHARS] or holds an elision (`...`).
 */
internal object DocNames {
    private const val SEGMENT_CHARS = "_.@+-"

    /** The file name the (trimmed) code span [span] is, without its line numbers; null when it is none. */
    fun of(span: String): String? {
        val colon = span.indexOf(':')
        val name = if (colon < 0) span else span.substring(0, colon)
        val lines = colon < 0 || PathText.lineNumbers(span.substring(colon + 1)) != null
        return name.takeIf { span.length <= Markdown.MAX_PATH_CHARS && lines && isFileName(it) }
    }

    /** The extensions of the own source files of [tree]: the bare names `doc-targets` reads end in one of them. */
    fun sourceExtensions(tree: RepoTree): Set<String> = tree.files
        .filter { SourceFiles.language(it.path) != null && OwnFiles.isOwn(it.path) }
        .mapTo(HashSet()) { extension(it.path) }

    /** The extensions, besides the source ones, whose bare names `doc-names` reads (docs.v3: a closed list). */
    val MORE_EXTENSIONS = setOf("sh", "sql", "json", "yaml", "yml", "toml")

    /**
     * The extensions of the own files of [tree] whose bare names `doc-names` reads: a source extension or one of [MORE_EXTENSIONS],
     * as the text after the last dot of a file's name (a name without a dot has none).
     */
    fun extensions(tree: RepoTree): Set<String> = tree.files.filter { OwnFiles.isOwn(it.path) }.mapNotNullTo(HashSet()) { file ->
        val name = file.path.substringAfterLast('/')
        extension(name).takeIf { '.' in name && (SourceFiles.language(file.path) != null || it in MORE_EXTENSIONS) }
    }

    /** The text after the last dot of [name]: `kt` for `Main.kt`. */
    fun extension(name: String): String = name.substringAfterLast('.')

    private fun isFileName(name: String): Boolean {
        val dot = name.lastIndexOf('.')
        val extension = name.substring(dot + 1)
        return dot > 0 && name[0] != '.' && extension.isNotEmpty() && extension.all { isAlphanumeric(it) } && "..." !in name &&
            name.all { isAlphanumeric(it) || it in SEGMENT_CHARS }
    }

    private fun isAlphanumeric(c: Char): Boolean = c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9'
}
