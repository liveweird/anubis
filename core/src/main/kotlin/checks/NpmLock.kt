package ch.nokillswit.anubis.checks

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

private const val MODULES = "node_modules/"

/** The lockfile versions that list every package by its path: npm 7+ writes 3, and 2 as well, beside the old tree. */
private const val OLDEST_PATH_LOCKFILE = 2
private const val NEWEST_PATH_LOCKFILE = 3
private val PATH_LOCKFILES = setOf(OLDEST_PATH_LOCKFILE, NEWEST_PATH_LOCKFILE)

/**
 * A package a lockfile installed at the top of `node_modules`: its [version] and whether it came from the public registry.
 * [name] is the real package name of an aliased dependency (`"foo": "npm:bar@^1"` installs `bar` at `node_modules/foo`), null
 * when the package is installed under its own name.
 */
data class LockedPackage(val version: String, val publicRegistry: Boolean, val name: String? = null)

/**
 * Reads an npm `package-lock.json` (lockfileVersion 2 or 3): the packages installed at `node_modules/<name>` by their `version`,
 * and whether `resolved` points into the public registry (a git, file or other-registry package has no public release history).
 * An entry whose `name` differs from its key is an alias of that package. A nested copy (`node_modules/a/node_modules/b`) is
 * not the package the repo asks for, and a `link` has no version: both are left out.
 */
object NpmLock {
    /** Where the public registry's tarballs are. */
    const val REGISTRY = "https://registry.npmjs.org/"

    /** The top-level packages of the lockfile [text] by name; [path] is only what the refusals call the file. */
    fun parse(text: String, path: String): Map<String, LockedPackage> {
        val root = try {
            Json.parseToJsonElement(text)
        } catch (e: SerializationException) {
            throw UnreadableManifest("$path is not valid JSON", e)
        }
        val lock = root as? JsonObject ?: refuse("$path is not a JSON object")
        val declared = lock["lockfileVersion"]
        if ((declared as? JsonPrimitive)?.intOrNull !in PATH_LOCKFILES) {
            refuse("$path has lockfileVersion $declared: only $OLDEST_PATH_LOCKFILE and $NEWEST_PATH_LOCKFILE are read")
        }
        val packages = lock["packages"] as? JsonObject ?: refuse("$path has no packages object")
        return packages.mapNotNull { (key, value) -> locked(path, key, value) }.toMap()
    }

    private fun locked(path: String, key: String, value: JsonElement): Pair<String, LockedPackage>? {
        val name = key.removePrefix(MODULES).takeIf { key.startsWith(MODULES) && MODULES !in it } ?: return null
        val entry = value as? JsonObject ?: refuse("$path: the entry $key is not an object")
        val real = entry["name"].text()?.takeIf { it != name }
        return entry["version"].text()?.let { name to LockedPackage(it, entry["resolved"].text()?.startsWith(REGISTRY) == true, real) }
    }

    private fun refuse(reason: String): Nothing = throw UnreadableManifest(reason)

    private fun JsonElement?.text(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.content
}
