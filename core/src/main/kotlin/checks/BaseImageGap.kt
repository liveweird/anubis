package ch.nokillswit.anubis.checks

import ch.nokillswit.anubis.model.Check
import ch.nokillswit.anubis.model.CheckContext
import ch.nokillswit.anubis.model.CheckId
import ch.nokillswit.anubis.model.CheckKind
import ch.nokillswit.anubis.model.CheckOutcome
import ch.nokillswit.anubis.model.Finding
import ch.nokillswit.anubis.model.Provenance
import ch.nokillswit.anubis.model.ReadsRepo
import ch.nokillswit.anubis.model.RepoSource
import ch.nokillswit.anubis.model.Severity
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

    /** Where a reference is written: the base and the Dockerfile that has it. */
    private data class Placed(val base: BaseImage, val path: String)

    /** One distinct dependency: the first place that names it, and the first place that names it with no digest. */
    private class Seen(val first: Placed, var unpinned: Placed?)

    /** The Dockerfiles of the repo: at least one, and at most [MAX_DOCKERFILES]. */
    private fun dockerfiles(source: RepoSource): List<String> {
        val paths = source.facts.dockerfiles
        if (paths.isEmpty()) throw UnreadableManifest("the repo has no Dockerfile")
        if (paths.size > MAX_DOCKERFILES) throw UnreadableManifest("the repo has ${paths.size} Dockerfiles: over the $MAX_DOCKERFILES read")
        return paths
    }

    /**
     * The distinct dependencies of the Dockerfiles, in the order they are first named, kept while the files are read: the 21st
     * is refused ([MAX_REFERENCES]) before the other files are read (its own file, within its byte bound, is read whole). Two
     * references to one image and tag that differ only in their digest are one dependency, unpinned when any of them is.
     */
    private class References(private val source: RepoSource) {
        val seen = LinkedHashMap<String, Seen>()
        val skipped = mutableListOf<Skipped>()

        fun read(path: String) {
            val file = Dockerfiles.parse(ManifestFiles.read(source.tree, path, ManifestFiles.MAX_DOCKERFILE_BYTES))
            unreadable(file)?.let { skipped += Skipped(path, 1, it) }
            file.bases.forEach { add(Placed(it, path)) }
        }

        /** Why a file measures nothing though it is a Dockerfile, or null when it names its images. */
        private fun unreadable(file: Dockerfile): String? = when {
            file.problem != null -> "the Dockerfile cannot be read (${file.problem})"
            file.froms == 0 -> "no FROM instruction"
            else -> null
        }

        private fun add(placed: Placed) {
            val entry = seen.getOrPut(key(placed.base)) { Seen(placed, null) }
            if (seen.size > MAX_REFERENCES) {
                throw UnreadableManifest("the Dockerfiles name more than $MAX_REFERENCES distinct images: over the $MAX_REFERENCES read")
            }
            if (entry.unpinned == null && isUnpinned(placed.base)) entry.unpinned = placed
        }
    }

    private fun gather(source: RepoSource): Gathered {
        val references = References(source)
        dockerfiles(source).forEach(references::read)
        val found = references.seen.values.map { found(it.first) }
        if (found.isNotEmpty() && found.none { it.lookup !is Lookup.Unresolved }) {
            throw UnreadableManifest("none of its ${found.size} base images can be placed")
        }
        val unpinned = references.seen.values.mapNotNull { it.unpinned }
        return Gathered(
            found,
            references.skipped,
            extraMeasurements = listOf(UpdateGaps.count(UNPINNED, unpinned.size)),
            extraFindings = unpinned.map { (base, path) ->
                Finding(path, base.line, Severity.LOW, "${(base as BaseImage.Named).reference} has no sha256 digest: its tag can move")
            },
        )
    }

    private fun found(reference: Placed): Found {
        val (base, path) = reference
        return when (base) {
            is BaseImage.Unknown -> Found(Declared(base.written, null, path, base.line), Lookup.Unresolved(base.reason))
            is BaseImage.Named -> when (val parsed = ImageReferences.parse(base.reference)) {
                is ImageReference.OnHub -> {
                    val name = if (parsed.image.namespace == OFFICIAL) parsed.image.name else "${parsed.image}"
                    Found(Declared(name, parsed.tag, path, base.line), gap.lookup(parsed.image, parsed.tag))
                }
                is ImageReference.Elsewhere ->
                    Found(Declared(base.reference, null, path, base.line), Lookup.Unresolved(parsed.reason))
            }
        }
    }

    companion object {
        val ID = CheckId("base-image-gap")

        /** The name of the measurement this check adds to the shared five. */
        const val UNPINNED = "unpinned"

        /** The most Dockerfiles read. */
        const val MAX_DOCKERFILES = 100

        /** The most distinct image references asked about: a token, a list and a few dates each, under Docker Hub's own budget. */
        const val MAX_REFERENCES = 20

        private const val OFFICIAL = "library"
        private val PROVENANCE = Provenance("docker-hub", "registry-v2")

        /** What makes two references one dependency: the image and the tag, whatever the digest or how the image is spelled. */
        private fun key(base: BaseImage): String = when (base) {
            is BaseImage.Unknown -> base.written
            is BaseImage.Named -> when (val parsed = ImageReferences.parse(base.reference)) {
                is ImageReference.OnHub -> "${parsed.image}:${parsed.tag}"
                is ImageReference.Elsewhere -> base.reference.substringBefore('@')
            }
        }

        private fun isUnpinned(base: BaseImage): Boolean = base is BaseImage.Named && !ImageReferences.parse(base.reference).pinned
    }
}
