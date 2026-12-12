package ch.nokillswit.anubis.checks

import ch.nokillswit.anubis.model.Check
import ch.nokillswit.anubis.model.CheckContext
import ch.nokillswit.anubis.model.CheckId
import ch.nokillswit.anubis.model.CheckKind
import ch.nokillswit.anubis.model.CheckOutcome
import ch.nokillswit.anubis.model.Provenance
import ch.nokillswit.anubis.model.ReadsRepo
import ch.nokillswit.anubis.model.RepoSource
import ch.nokillswit.anubis.registry.ImageRegistry

/**
 * How far behind the newest tags the Docker images a repo's compose files run are (DESIGN.md M2-3b, `deps.v2`): the `image:` of
 * every service of every compose file of the repo's own ([ComposeFiles]) against the tags of the image's repository on Docker Hub
 * ([ImageGap]), through the same client, tag ordering, memo and budget as [BaseImageGap]. An image is a service, not a base
 * (a Postgres major is a data migration), so its bars are decided apart. Only Docker Hub is asked; an image of another registry, a
 * tag that names no version (`latest`) and a variable with no default are unresolved; a digest is never resolved, as for
 * [BaseImageGap]. A service that `build:`s an image names a tag of its own and is not measured; nor is one that `extends:` another
 * (compose takes its image or its build from elsewhere), nor a service whose name `build:`s or `extends:` in another compose file of
 * the same directory (an override file adds an `image:` to the base file's build). Known limits: a file of several YAML documents
 * cannot be read (an error), `include:`, `profiles:` and `.env` are not followed, and a `build:` of the same service name in a compose file
 * of the same directory that is no override of this one hides this file's `image:`.
 *
 * A repo with no compose file, or with images none of which can be placed, is an error (nothing would be measured), as is one with
 * more than [MAX_COMPOSE_FILES] compose files, a compose file over [ManifestFiles.MAX_COMPOSE_BYTES], more than [MAX_REFERENCES]
 * distinct references (the 21st is refused as it is met) and a compose file that cannot be read (not YAML, refused by [YamlGuard],
 * its top level or its services not a mapping): an error that names the file, never a skipped file, for a skipped file is a
 * measurement that holds only what the file's author left in it. A repo whose services all build their own measures zeros.
 *
 * Measurements: `libyears`, `majors_behind`, `outdated`, `dependencies`, `unresolved` (see [UpdateGaps.MEASURES]) and `unpinned`.
 */
class ComposeImageGap(images: ImageRegistry) : Check, ReadsRepo {
    override val id = ID
    override val kind = CheckKind.TOOL
    override val measures = UpdateGaps.MEASURES + UNPINNED

    private val gap = ImageGap(images)

    override fun run(context: CheckContext): CheckOutcome = UpdateGaps.run(PROVENANCE) { gather(context.source) }

    /** The compose files of the repo: at least one, and at most [MAX_COMPOSE_FILES]. */
    private fun composeFiles(source: RepoSource): List<String> {
        val paths = source.facts.composeFiles
        if (paths.isEmpty()) throw UnreadableManifest("the repo has no compose file")
        if (paths.size > MAX_COMPOSE_FILES) {
            throw UnreadableManifest("the repo has ${paths.size} compose files: over the $MAX_COMPOSE_FILES read")
        }
        return paths
    }

    private fun gather(source: RepoSource): Gathered {
        val references = ImageDependencies(gap, "compose files", "images")
        val files = composeFiles(source).map { path ->
            val file = ComposeFiles.parse(ManifestFiles.read(source.tree, path, ManifestFiles.MAX_COMPOSE_BYTES))
            file.problem?.let { throw UnreadableManifest("$path: the compose file cannot be read ($it)") }
            path to file
        }
        // A service that builds in one file of a directory is built in all of them: an override file only adds an `image:` to it.
        val builders = files.groupBy({ directory(it.first) }, { it.second.builders }).mapValues { it.value.flatten().toSet() }
        files.forEach { (path, file) ->
            file.images.filterNot { it.service in builders.getValue(directory(path)) }.forEach { references.add(it.base, path) }
        }
        return references.gathered()
    }

    private fun directory(path: String): String = path.substringBeforeLast('/', "")

    companion object {
        val ID = CheckId("compose-image-gap")

        /** The name of the measurement this check adds to the shared five. */
        const val UNPINNED = ImageDependencies.UNPINNED

        /** The most compose files read. */
        const val MAX_COMPOSE_FILES = 100

        /** The most distinct image references asked about, shared with `base-image-gap`'s. */
        const val MAX_REFERENCES = ImageDependencies.MAX_REFERENCES

        private val PROVENANCE = Provenance("docker-hub", "registry-v2")
    }
}
