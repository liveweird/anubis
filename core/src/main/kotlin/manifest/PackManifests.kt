package ch.nokillswit.anubis.manifest

import ch.nokillswit.anubis.model.Bound
import ch.nokillswit.anubis.model.CheckId
import ch.nokillswit.anubis.model.MeasurementRef
import ch.nokillswit.anubis.model.Pack
import ch.nokillswit.anubis.model.PackId
import ch.nokillswit.anubis.model.PackStatus
import ch.nokillswit.anubis.model.Threshold
import ch.nokillswit.anubis.model.Trait
import com.charleskorn.kaml.Yaml
import com.charleskorn.kaml.YamlConfiguration
import kotlinx.serialization.Serializable
import java.io.IOException
import java.io.UncheckedIOException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.invariantSeparatorsPathString

/** A pack manifest that cannot be read; the message starts with the file's path. */
class ManifestException(message: String, cause: Throwable? = null) : IllegalArgumentException(message, cause)

/** The packs read from one place, and one line per manifest that could not be read (its path first). */
data class PackSet(val packs: List<Pack>, val problems: List<String>)

/**
 * A manifest with the two things a [Pack] leaves out because no run needs them, and the catalogue page does: the [description], the
 * leading `#` comment block of the file (the marker and one space after it removed, the lines joined by `\n`; empty when the file
 * does not begin with a comment), and the [changelog] lines as written.
 */
data class PackManifest(val pack: Pack, val description: String, val changelog: List<String>)

/**
 * The pack manifests (DESIGN.md §6.1): one `pack.yaml` per pack version at `packs/<name>/<version>/pack.yaml`, changed by pull
 * request. They are read strictly: an unknown key, a missing field or a manifest in the wrong place is refused, never guessed.
 *
 * ```yaml
 * id: tests.v1
 * dimension: tests
 * status: available            # incubating | available | deprecated
 * checks:
 *   - id: coverage-line
 *     thresholds:
 *       - { measurement: line_pct, min: 90 }
 * changelog:
 *   - "v1: initial (material)"   # every entry says which kind of change it is (§5.3)
 * ```
 */
object PackManifests {
    const val FILE = "pack.yaml"

    /** A manifest's pack id: a name, then its version (`tests.v1`), which is also where the file sits. */
    private val VERSIONED_ID = Regex("""^([a-z0-9][a-z0-9_-]*)\.(v\d+)$""")
    private val CHANGE_KINDS = listOf("(material)", "(non-material)")
    private val yaml = Yaml(configuration = YamlConfiguration(strictMode = true))

    /** Where the manifest of [id] sits, relative to the packs directory, or null when [id] does not end in a version. */
    fun pathOf(id: PackId): String? = VERSIONED_ID.matchEntire(id.value)?.let { "${it.groupValues[1]}/${it.groupValues[2]}/$FILE" }

    /** One manifest; [path] is where it sits, relative to the packs directory (the messages name it, and the id must match it). */
    fun parse(text: String, path: String): Pack = parseManifest(text, path).pack

    /** One manifest with its description and changelog, read as strictly as [parse]. */
    fun parseManifest(text: String, path: String): PackManifest = try {
        // A byte order mark is no part of the file's text: left in, it would hide the first `#` line (and the YAML reader's first key).
        val body = text.removePrefix("\uFEFF")
        val document = yaml.decodeFromString(PackDocument.serializer(), body)
        PackManifest(document.toPack(path), descriptionOf(body), document.changelog)
    } catch (e: IllegalArgumentException) {
        // kaml's errors (unknown key, missing field, wrong type) are SerializationExceptions, which are IllegalArgumentExceptions.
        throw ManifestException("$path: ${e.message}", e)
    }

    /** Every `pack.yaml` under [dir], at any depth (one in the wrong place is a problem, not ignored). */
    fun fromDirectory(dir: Path): PackSet {
        val files = try {
            Files.walk(dir).use { paths -> paths.filter { it.fileName.toString() == FILE }.toList() }
        } catch (e: UncheckedIOException) {
            return PackSet(emptyList(), listOf("$dir cannot be listed: ${e.message}"))
        }
        val relative = files.map { dir.relativize(it).invariantSeparatorsPathString }.sorted()
        return read(relative) { path ->
            try {
                Files.readString(dir.resolve(path))
            } catch (_: IOException) {
                null
            }
        }
    }

    /** The manifests at [paths], read through [text] (null when a file cannot be read). */
    fun read(paths: List<String>, text: (String) -> String?): PackSet {
        val (manifests, problems) = readManifests(paths, text)
        return PackSet(manifests.map { it.pack }, problems)
    }

    /** The packs Anubis ships: `packs/` is copied into the jar with an index (a jar cannot be listed), see `core/build.gradle.kts`. */
    fun builtIn(): List<Pack> = builtInManifests().map { it.pack }

    /** The manifests Anubis ships, with their descriptions and changelogs (the catalogue pages' source). */
    fun builtInManifests(): List<PackManifest> = manifestsFromResources(::resource)

    /** A file of the jar's `packs/`, or null. */
    internal fun resource(path: String): String? = PackManifests::class.java.getResource("/packs/$path")?.readText()

    internal fun manifestsFromResources(resource: (String) -> String?): List<PackManifest> {
        val index = checkNotNull(resource("index")) { "the built-in pack index is missing from the jar" }
        val (manifests, problems) = readManifests(index.lines().filter { it.isNotBlank() }, resource)
        check(problems.isEmpty()) { "the built-in packs are broken: ${problems.joinToString("; ")}" }
        return manifests
    }

    private fun PackDocument.toPack(path: String): Pack {
        val packId = requireNotNull(PackId.parse(id)) { "'$id' is not a pack id" }
        val expected = requireNotNull(pathOf(packId)) { "the pack id $id must end in its version, like tests.v1" }
        require(path == expected) { "pack $id belongs at $expected" }
        val packStatus = requireNotNull(PackStatus.entries.firstOrNull { it.name.lowercase() == status }) {
            "status '$status' is none of incubating, available, deprecated"
        }
        require(changelog.isNotEmpty()) { "pack $id needs a changelog" }
        changelog.firstOrNull { entry -> CHANGE_KINDS.none { entry.trimEnd().endsWith(it) } }?.let {
            throw IllegalArgumentException("the changelog entry '$it' does not end with (material) or (non-material)")
        }
        val checkIds = checks.map { requireNotNull(CheckId.parse(it.id)) { "'${it.id}' is not a check id" } }
        val thresholds = checks.zip(checkIds).flatMap { (check, checkId) -> check.thresholds.map { it.toThreshold(checkId) } }
        val appliesTo = checks.zip(checkIds).filter { (check, _) -> check.appliesTo !== NO_APPLIES_TO }
            .map { (check, checkId) -> checkId to traitsOf(check.id, check.appliesTo) }
        return Pack(packId, dimension, packStatus, checkIds, thresholds, appliesTo.toMap())
    }
}

/** The traits a check's `appliesTo` names: at least one, each once, each one Anubis knows. */
private fun traitsOf(check: String, ids: List<String>?): Set<Trait> {
    requireNotNull(ids) { "check $check: appliesTo needs at least one trait" }
    require(ids.isNotEmpty()) { "check $check has an empty appliesTo: omit it to apply to every repo" }
    ids.groupingBy { it }.eachCount().entries.firstOrNull { it.value > 1 }?.let {
        throw IllegalArgumentException("check $check names the trait ${it.key} twice in appliesTo")
    }
    return ids.map { id ->
        requireNotNull(Trait.of(id)) {
            "check $check names the unknown trait '$id' in appliesTo; the traits are ${Trait.entries.joinToString { it.id }}"
        }
    }.toSet()
}

private fun ThresholdDocument.toThreshold(check: CheckId): Threshold {
    val ref = MeasurementRef(check, measurement)
    require(ratchet != false) { "the threshold on $ref says ratchet: false; write min or max, or ratchet: true" }
    val bound = when {
        min != null && max == null && ratchet == null -> Bound.AtLeast(min)
        max != null && min == null && ratchet == null -> Bound.AtMost(max)
        ratchet == true && min == null && max == null -> Bound.Ratchet
        else -> throw IllegalArgumentException("the threshold on $ref needs exactly one of min, max, ratchet")
    }
    return Threshold(ref, bound)
}

/** The leading `#` lines of [text], each without its marker and the one space after it, joined by newlines. */
private fun descriptionOf(text: String): String =
    text.lineSequence().takeWhile { it.startsWith("#") }.joinToString("\n") { it.removePrefix("#").removePrefix(" ") }

private fun readManifests(paths: List<String>, text: (String) -> String?): Pair<List<PackManifest>, List<String>> {
    val manifests = mutableListOf<PackManifest>()
    val problems = mutableListOf<String>()
    for (path in paths) {
        val content = text(path)
        if (content == null) {
            problems += "$path: cannot be read"
            continue
        }
        try {
            manifests += PackManifests.parseManifest(content, path)
        } catch (e: ManifestException) {
            problems += "${e.message}"
        }
    }
    return manifests to problems
}

/**
 * A pack id's name and its version number (`docs.v1` is `docs` and 1), from where its manifest sits; null for an id without a
 * version, or one whose number is not written plainly (`v02` would sit beside `v2` and name the same version).
 */
fun PackId.nameAndVersion(): Pair<String, Int>? {
    val path = PackManifests.pathOf(this) ?: return null
    val parts = path.split("/")
    return parts[1].removePrefix("v").toIntOrNull()?.takeIf { "v$it" == parts[1] }?.let { parts[0] to it }
}

@Serializable
private data class PackDocument(
    val id: String,
    val dimension: String,
    val status: String,
    val checks: List<CheckDocument>,
    val changelog: List<String>,
)

/**
 * What `appliesTo` is when the key is absent, compared by identity: `appliesTo:` with no value, or `~`, decodes to null, which must
 * not read as "every repo" (a decoded list is always a new object, so none is this one).
 */
private val NO_APPLIES_TO: List<String> = ArrayList()

@Serializable
private data class CheckDocument(
    val id: String,
    val appliesTo: List<String>? = NO_APPLIES_TO,
    val thresholds: List<ThresholdDocument> = emptyList(),
)

@Serializable
private data class ThresholdDocument(
    val measurement: String,
    val min: Double? = null,
    val max: Double? = null,
    val ratchet: Boolean? = null,
)
