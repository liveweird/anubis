package ch.nokillswit.anubis

import ch.nokillswit.anubis.github.Release
import ch.nokillswit.anubis.registry.HubImage
import ch.nokillswit.anubis.registry.MavenModule
import ch.nokillswit.anubis.registry.NpmPackument
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant

/** One release in `github-releases.json`: its tag, when it was published and whether GitHub flags it a prerelease. */
@Serializable
internal class ReleaseAnswer(val tag: String, val published: String, val prerelease: Boolean = false)

/** One package in `npm.json`: its `latest` dist-tag and the time each version was published, in the registry's order. */
@Serializable
internal class PackumentAnswer(val latest: String? = null, val published: Map<String, String> = emptyMap())

/**
 * The completed `ci.yml` runs of a fixture repo as a series: [count] of them, one every [hours], the newest that long before the
 * clock, numbered from the oldest. The runs in [rerun] passed on their second attempt, after the `build` job failed at "Run tests";
 * those in [failed] failed, the `images` job at "Build images"; those in [retried] are a manual run of the commit of the run before
 * them. [about] is for the reader.
 */
@Serializable
internal class RunSeries(
    val count: Int,
    val hours: Long,
    val about: String? = null,
    val rerun: Set<Int> = emptySet(),
    val failed: Set<Int> = emptySet(),
    val retried: Set<Int> = emptySet(),
)

/**
 * What GitHub says of one fixture repo, `fixtures/answers/<repo>/github.json`: the seconds each successful `ci.yml` run's `build`
 * job took, oldest first ([builds]), the days each open Dependabot pull request has waited, oldest first ([bumps]), and the
 * completed runs. A repo with no file has no runs and no pull requests.
 */
@Serializable
internal class RepoAnswers(
    val builds: List<Long> = emptyList(),
    val bumps: List<Long> = emptyList(),
    val completed: RunSeries? = null,
)

@Serializable
private class ClockAnswer(val now: String)

/**
 * The canned answers of the goldens, read from `fixtures/answers` (`fixtures/README.md`): the clock, what GitHub says of each
 * fixture repo, and what GitHub, Maven Central, the npm registry and Docker Hub say of what the fixture repos use. A file is
 * decoded strictly (a key nobody reads is an error), and a map keeps the order of its file, which is the order a registry
 * answers in. The files are read through `repo.root`, never relative to the test's working directory.
 */
internal object AnswerFiles {
    private val root: Path = Path.of(System.getProperty("repo.root"), "fixtures", "answers")

    private inline fun <reified T> read(file: String): T = Json.decodeFromString(Files.readString(root.resolve(file)))

    /** The fixed time of every golden. */
    fun now(): Instant = Instant.parse(read<ClockAnswer>("clock.json").now)

    /** The releases of each GitHub repository (`owner/name`) in the API's order. */
    fun releases(): Map<String, List<Release>> =
        read<Map<String, List<ReleaseAnswer>>>("github-releases.json").mapValues { (_, releases) ->
            releases.map { Release(it.tag, it.prerelease, Instant.parse(it.published)) }
        }

    /** The publication time of each version of each Maven module (`group:artifact`). */
    fun maven(): Map<MavenModule, Map<String, Instant>> =
        read<Map<String, Map<String, String>>>("maven.json").entries.associate { (module, versions) ->
            MavenModule(module.substringBefore(':'), module.substringAfter(':')) to instants(versions)
        }

    /** The packument of each npm package. */
    fun npm(): Map<String, NpmPackument> = read<Map<String, PackumentAnswer>>("npm.json").mapValues { (_, packument) ->
        NpmPackument(packument.latest, instants(packument.published))
    }

    /** The last push of each tag of each Docker Hub repository (`namespace/name`). */
    fun images(): Map<HubImage, Map<String, Instant?>> =
        read<Map<String, Map<String, String>>>("docker-hub.json").entries.associate { (image, tags) ->
            HubImage(image.substringBefore('/'), image.substringAfter('/')) to instants(tags)
        }

    /** What GitHub says of the fixture repo [repo]; nothing when it has no file. */
    fun repo(repo: String): RepoAnswers =
        if (Files.exists(root.resolve("$repo/$GITHUB"))) read<RepoAnswers>("$repo/$GITHUB") else RepoAnswers()

    /** The directories of `fixtures/answers` that are a repo's, by name, and every file in them. */
    fun repoFiles(): Map<String, List<String>> = Files.list(root).use { entries ->
        entries.filter(Files::isDirectory).toList().associate { dir ->
            dir.fileName.toString() to Files.list(dir).use { files -> files.map { it.fileName.toString() }.toList().sorted() }
        }
    }

    private fun instants(times: Map<String, String>): Map<String, Instant> = times.mapValues { Instant.parse(it.value) }

    const val GITHUB = "github.json"
}
