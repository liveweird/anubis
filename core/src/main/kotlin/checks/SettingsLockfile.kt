package ch.nokillswit.anubis.checks

import ch.nokillswit.anubis.registry.MavenModule

private val LOCKED = Regex("^([^:=\\s]+):([^:=\\s]+):([^:=\\s]+)=[A-Za-z0-9,._-]+$")
private val EMPTY = Regex("^empty=[A-Za-z0-9,._-]*$")

/**
 * Reads Gradle's `settings-gradle.lockfile`, where an imported version catalog (the family imports Ktor's `ktor-version-catalog`)
 * is locked: one `group:artifact:version=configuration` per line, `#` comments, and an `empty=` line. Every locked line is a
 * dependency at its locked version; any other line is refused with its line.
 */
object SettingsLockfile {
    const val PATH = "settings-gradle.lockfile"

    /** The dependencies [text] locks, in file order; [path] is only what the refusals call the file. */
    fun parse(text: String, path: String = PATH): List<GradleDependency> = text.lines().mapIndexedNotNull { index, raw ->
        val line = raw.trim()
        val locked = LOCKED.matchEntire(line)
        when {
            line.isEmpty() || line.startsWith("#") || EMPTY.matches(line) -> null
            locked != null -> locked.destructured.let { (group, artifact, version) ->
                GradleDependency(MavenModule(group, artifact), version, index + 1)
            }
            else -> throw UnreadableManifest("$path:${index + 1}: this is not a locked dependency (group:artifact:version=configuration)")
        }
    }
}
