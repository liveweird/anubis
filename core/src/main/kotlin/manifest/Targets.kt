package ch.nokillswit.anubis.manifest

import ch.nokillswit.anubis.model.RepoRef
import com.charleskorn.kaml.Yaml
import com.charleskorn.kaml.YamlConfiguration
import kotlinx.serialization.Serializable
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path

/**
 * The targets file (DESIGN.md §5.5): the repos `anubis run --all` sweeps, read as strictly as the pack manifests: an unknown
 * key, a missing or empty list, an address that is not the canonical `https://` form of [RepoRef.of], or an address or a repo name
 * listed twice is refused, naming the file ([ManifestException]).
 *
 * ```yaml
 * repos:
 *   - { url: https://github.com/liveweird/lettuce }
 * ```
 */
object Targets {
    const val FILE = "targets.yaml"

    private val yaml = Yaml(configuration = YamlConfiguration(strictMode = true))

    /** The repos of [text], in file order; [file] is what the messages call it. */
    fun parse(text: String, file: String): List<RepoRef> = try {
        yaml.decodeFromString(TargetsDocument.serializer(), text).toRepos()
    } catch (e: IllegalArgumentException) {
        // kaml's errors (unknown key, missing field, wrong type) are SerializationExceptions, which are IllegalArgumentExceptions.
        throw ManifestException("$file: ${e.message}", e)
    }

    /** The repos of the file at [path]. */
    fun fromFile(path: Path): List<RepoRef> = parse(
        try {
            Files.readString(path)
        } catch (e: IOException) {
            throw ManifestException("$path: cannot be read: ${e.message}", e)
        },
        path.toString(),
    )

    /** The repos Anubis ships: `targets.yaml` is copied into the jar (`core/build.gradle.kts`). */
    fun builtIn(): List<RepoRef> = fromResource(resource())

    /** The jar's copy of [name], or null. */
    internal fun resource(name: String = FILE): String? = Targets::class.java.getResource("/$name")?.readText()

    internal fun fromResource(text: String?): List<RepoRef> {
        checkNotNull(text) { "the built-in targets file is missing from the jar" }
        return try {
            parse(text, FILE)
        } catch (e: ManifestException) {
            throw IllegalStateException("the built-in targets are broken: ${e.message}", e)
        }
    }

    private fun TargetsDocument.toRepos(): List<RepoRef> {
        require(repos.isNotEmpty()) { "repos must list at least one repository" }
        val refs = repos.map { it.toRepo() }
        refs.groupingBy { it.address }.eachCount().entries.firstOrNull { it.value > 1 }?.let {
            throw IllegalArgumentException("the repository ${it.key} is listed twice")
        }
        refs.groupingBy { it.name }.eachCount().entries.firstOrNull { it.value > 1 }?.let {
            throw IllegalArgumentException("two repositories are both called ${it.key}; reports could not tell them apart")
        }
        return refs
    }

    private fun TargetDocument.toRepo(): RepoRef {
        require(url.startsWith("https://")) { "'$url' is not an https:// address" }
        // A credential would be printed in every report; a query or fragment would end up in the repo's name.
        require(url.none { it in URL_EXTRAS }) { "'$url' carries a user, query or fragment: name the bare repository address" }
        val repo = RepoRef.of(url)
        require(repo.address == url) { "'$url' is not in the canonical form ${repo.address}" }
        return repo
    }
}

@Serializable
private data class TargetsDocument(val repos: List<TargetDocument> = emptyList())

@Serializable
private data class TargetDocument(val url: String)

private const val URL_EXTRAS = "@?#"
