package ch.nokillswit.anubis.checks

import ch.nokillswit.anubis.registry.MavenModule

/** One dependency of a Gradle build: [module] at [version], the text the file declares; [line] is the 1-based line of its entry. */
data class GradleDependency(val module: MavenModule, val version: String, val line: Int)

/** The pieces of a library's string form `group:artifact:version`; without the version it has one fewer. */
private const val WITH_VERSION = 3

/** The key a plain string value is filed under, beside the keys of an inline table. */
private const val PLAIN = ""

private val HEADER = Regex("^\\[([A-Za-z]+)]\\s*(?:#.*)?$")
private val KEY_VALUE = Regex("^([A-Za-z0-9_.-]+)\\s*=\\s*(.*)$")
private val BARE_KEY = Regex("[A-Za-z0-9_.-]+")
private val SECTIONS = setOf("versions", "libraries", "plugins")
private val LIBRARY_KEYS = setOf("module", "group", "name", "version", "version.ref")
private val PLUGIN_KEYS = setOf("id", "version", "version.ref")

/** One `key = value` line: the table it sits in, its value as fields (a plain string is filed under [PLAIN]) and its line. */
private class Entry(val section: String, val key: String, val fields: Map<String, String>, val line: Int)

/**
 * Reads a Gradle version catalog (`gradle/libs.versions.toml`) by hand: the three tables `[versions]`, `[libraries]` and
 * `[plugins]`, one entry per line, in the forms the family writes: `key = "1.2"`, `key = "group:artifact:1.2"`, and inline tables
 * with `module` or `group` and `name`, `id`, `version` or `version.ref`. Anything else (a `[bundles]` table, a multi-line value,
 * an escape, a rich version, an unknown key) is refused with its line, never skipped: a half-read catalog would be a wrong sum.
 * An entry without a version (its BOM versions it) is not a dependency of its own, and is left out.
 */
object VersionCatalog {
    const val PATH = "gradle/libs.versions.toml"

    /** The dependencies [text] declares, in file order; [path] is only what the refusals call the file. */
    fun parse(text: String, path: String = PATH): List<GradleDependency> {
        val entries = entries(text, path)
        val versions = mutableMapOf<String, String>()
        entries.filter { it.section == "versions" }.forEach { entry ->
            val version = entry.fields[PLAIN] ?: refuse(path, entry.line, "the version ${entry.key} is not a plain string")
            if (versions.put(entry.key, version) != null) refuse(path, entry.line, "the version ${entry.key} is declared twice")
        }
        return entries.filter { it.section != "versions" }.mapNotNull { entry ->
            if (entry.section == "libraries") library(entry, versions, path) else plugin(entry, versions, path)
        }
    }

    private fun entries(text: String, path: String): List<Entry> {
        var section: String? = null
        val found = mutableListOf<Entry>()
        text.lines().forEachIndexed { index, raw ->
            val line = index + 1
            val trimmed = raw.trim()
            val header = HEADER.matchEntire(trimmed)
            when {
                trimmed.isEmpty() || trimmed.startsWith("#") -> Unit
                header != null -> section = header.groupValues[1].also {
                    if (it !in SECTIONS) refuse(path, line, "the table [$it] is not read (only versions, libraries, plugins)")
                }
                else -> found += entry(section ?: refuse(path, line, "an entry outside a table"), trimmed, path, line)
            }
        }
        return found
    }

    private fun entry(section: String, trimmed: String, path: String, line: Int): Entry {
        val match = KEY_VALUE.matchEntire(trimmed) ?: refuse(path, line, "this is not a key = value line")
        return Entry(section, match.groupValues[1], ValueReader(path, line, match.groupValues[2]).read(), line)
    }

    private fun library(entry: Entry, versions: Map<String, String>, path: String): GradleDependency? {
        val plain = entry.fields[PLAIN]
        if (plain != null) return fromString(plain, entry, path)
        val fields = entry.fields
        onlyKeys(entry, LIBRARY_KEYS, path)
        if (("module" in fields) == ("group" in fields || "name" in fields)) {
            refuse(path, entry.line, "a library names either a module, or a group and a name")
        }
        val module = if ("module" in fields) fields.getValue("module").split(':') else listOfNotNull(fields["group"], fields["name"])
        if (module.size != 2) refuse(path, entry.line, "a module is group:artifact")
        return version(entry, versions, path)?.let { GradleDependency(MavenModule(module[0], module[1]), it, entry.line) }
    }

    private fun plugin(entry: Entry, versions: Map<String, String>, path: String): GradleDependency? {
        val plain = entry.fields[PLAIN]
        if (plain != null) return fromPluginString(plain, entry, path)
        onlyKeys(entry, PLUGIN_KEYS, path)
        val id = entry.fields["id"] ?: refuse(path, entry.line, "a plugin needs an id")
        return version(entry, versions, path)?.let { GradleDependency(MavenModule(id, "$id.gradle.plugin"), it, entry.line) }
    }

    /** The string form of a library: `group:artifact:version`, or `group:artifact` (no version: null). */
    private fun fromString(plain: String, entry: Entry, path: String): GradleDependency? {
        val pieces = plain.split(':')
        return when (pieces.size) {
            WITH_VERSION - 1 -> null
            WITH_VERSION -> pieces.let { (group, artifact, version) -> GradleDependency(MavenModule(group, artifact), version, entry.line) }
            else -> refuse(path, entry.line, "'$plain' is not group:artifact[:version]")
        }
    }

    /** The string form of a plugin: `id:version`. */
    private fun fromPluginString(plain: String, entry: Entry, path: String): GradleDependency {
        val pieces = plain.split(':')
        if (pieces.size != 2) refuse(path, entry.line, "'$plain' is not id:version")
        return GradleDependency(MavenModule(pieces[0], "${pieces[0]}.gradle.plugin"), pieces[1], entry.line)
    }

    private fun onlyKeys(entry: Entry, allowed: Set<String>, path: String) {
        val unknown = entry.fields.keys - allowed
        if (unknown.isNotEmpty()) refuse(path, entry.line, "the key ${unknown.first()} is not read (only ${allowed.joinToString()})")
    }

    /** The version an entry declares, inline or by reference to `[versions]`; null for an entry without one. */
    private fun version(entry: Entry, versions: Map<String, String>, path: String): String? {
        val inline = entry.fields["version"]
        val ref = entry.fields["version.ref"]
        if (inline != null && ref != null) refuse(path, entry.line, "an entry has either version or version.ref")
        return inline ?: ref?.let { versions[it] ?: refuse(path, entry.line, "version.ref '$it' is not in [versions]") }
    }

    private fun refuse(path: String, line: Int, reason: String): Nothing = throw UnreadableManifest("$path:$line: $reason")

    /**
     * The value after the `=` of one line: a double-quoted string without escapes, or an inline table of such strings
     * (`{ module = "g:a", version.ref = "x" }`), then at most a comment.
     */
    private class ValueReader(private val path: String, private val line: Int, private val text: String) {
        private var at = 0

        fun read(): Map<String, String> {
            val fields = if (text.startsWith("{")) table() else mapOf(PLAIN to string())
            skipSpaces()
            if (at < text.length && text[at] != '#') refuse(path, line, "unexpected '${text.substring(at)}' after the value")
            return fields
        }

        private fun table(): Map<String, String> {
            val fields = linkedMapOf<String, String>()
            at++
            skipSpaces()
            if (!text.startsWith("}", at)) {
                do {
                    skipSpaces()
                    val key = BARE_KEY.matchAt(text, at) ?: refuse(path, line, "a key is expected in the table")
                    at += key.value.length
                    skipSpaces()
                    expect('=')
                    skipSpaces()
                    if (fields.put(key.value, string()) != null) refuse(path, line, "the key ${key.value} is given twice")
                    skipSpaces()
                } while (comma())
            }
            expect('}')
            return fields
        }

        private fun comma(): Boolean = text.startsWith(",", at).also { if (it) at++ }

        private fun string(): String {
            expect('"')
            val end = text.indexOf('"', at)
            if (end < 0) refuse(path, line, "a string is not closed")
            val value = text.substring(at, end)
            if ('\\' in value) refuse(path, line, "an escape in a string is not read")
            at = end + 1
            return value
        }

        private fun expect(char: Char) {
            if (!text.startsWith(char.toString(), at)) refuse(path, line, "'$char' is expected at column ${at + 1} of the value")
            at++
        }

        private fun skipSpaces() {
            while (at < text.length && text[at].isWhitespace()) at++
        }
    }
}
