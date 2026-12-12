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
 * How far behind the newest tags the Docker base images a repo builds from are (DESIGN.md M2-3b, `deps.v2`): the `FROM` of every
 * Dockerfile of the repo's own ([Dockerfiles]) against the tags of the image's repository on Docker Hub ([ImageGap]). Only Docker
 * Hub is asked, at its three fixed hosts; an image of another registry, a tag that names no version (`latest`) and a build
 * argument with no default are unresolved. A digest is never resolved or dated: the tag beside it gives the version, as an
 * action's SHA takes its version from its comment. The gaps are summed as for the other update-gap checks, and the check adds
 * `unpinned`: the references with no `sha256` digest, each with a finding.
 *
 * A repo with no Dockerfile, or with images none of which can be placed, is an error (nothing would be measured), as is one with
 * more than [MAX_DOCKERFILES] Dockerfiles, a Dockerfile over [ManifestFiles.MAX_DOCKERFILE_BYTES] or more than [MAX_REFERENCES]
 * distinct references (the 21st is refused as it is met, before the rest is read). A repo whose Dockerfiles name only earlier
 * stages and `scratch` measures zeros; a Dockerfile with no `FROM`, or one BuildKit would not read (a heredoc never closed), is
 * skipped and counts as one unresolved. Two references to one image and tag that differ only in their digest are one dependency,
 * unpinned when any of them is; `unpinned` counts placed references only.
 *
 * Measurements: `libyears`, `majors_behind`, `outdated`, `dependencies`, `unresolved` (see [UpdateGaps.MEASURES]) and `unpinned`.
 */
class BaseImageGap(images: ImageRegistry) : Check, ReadsRepo {
    override val id = ID
    override val kind = CheckKind.TOOL
    override val measures = UpdateGaps.MEASURES + UNPINNED

    private val gap = ImageGap(images)

    override fun run(context: CheckContext): CheckOutcome = UpdateGaps.run(PROVENANCE) { gather(context.source) }

    /** The Dockerfiles of the repo: at least one, and at most [MAX_DOCKERFILES]. */
    private fun dockerfiles(source: RepoSource): List<String> {
        val paths = source.facts.dockerfiles
        if (paths.isEmpty()) throw UnreadableManifest("the repo has no Dockerfile")
        if (paths.size > MAX_DOCKERFILES) throw UnreadableManifest("the repo has ${paths.size} Dockerfiles: over the $MAX_DOCKERFILES read")
        return paths
    }

    private fun gather(source: RepoSource): Gathered {
        val references = ImageDependencies(gap, "Dockerfiles", "base images")
        dockerfiles(source).forEach { path ->
            val file = Dockerfiles.parse(ManifestFiles.read(source.tree, path, ManifestFiles.MAX_DOCKERFILE_BYTES))
            unreadable(file)?.let { references.skip(path, it) }
            file.bases.forEach { references.add(it, path) }
        }
        return references.gathered()
    }

    /** Why a file measures nothing though it is a Dockerfile, or null when it names its images. */
    private fun unreadable(file: Dockerfile): String? = when {
        file.problem != null -> "the Dockerfile cannot be read (${file.problem})"
        file.froms == 0 -> "no FROM instruction"
        else -> null
    }

    companion object {
        val ID = CheckId("base-image-gap")

        /** The name of the measurement this check adds to the shared five. */
        const val UNPINNED = ImageDependencies.UNPINNED

        /** The most Dockerfiles read. */
        const val MAX_DOCKERFILES = 100

        /** The most distinct image references asked about: a token, a list and a few dates each, under Docker Hub's own budget. */
        const val MAX_REFERENCES = ImageDependencies.MAX_REFERENCES

        private val PROVENANCE = Provenance("docker-hub", "registry-v2")
    }
}
