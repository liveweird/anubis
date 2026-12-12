package ch.nokillswit.anubis.checks

import ch.nokillswit.anubis.model.Finding
import ch.nokillswit.anubis.model.Severity

/** Where an image reference is written: the [base] and the [path] of the file that has it. */
internal data class Placed(val base: BaseImage, val path: String)

/**
 * The image references the files of one repo name, kept distinct while the files are read, and measured against Docker Hub
 * ([ImageGap]): what `base-image-gap` and `compose-image-gap` share (DESIGN.md M2-3b). The distinct dependencies stay in the order
 * they are first named, and the 21st ([MAX_REFERENCES]) is refused as it is met, before the other files are read (its own file,
 * within its byte bound, is read whole). Two references to one image and tag that differ only in their digest are one dependency,
 * unpinned when any of them is; `unpinned` counts placed references only. A file that names nothing it can measure is [skip]ped
 * and counts as one unresolved. [files] and [images] are only the words of the messages ("the Dockerfiles", "base images").
 */
internal class ImageDependencies(private val gap: ImageGap, private val files: String, private val images: String) {
    /** One distinct dependency: the first place that names it, and the first place that names it with no digest. */
    private class Seen(val first: Placed, var unpinned: Placed?)

    private val seen = LinkedHashMap<String, Seen>()
    private val skipped = mutableListOf<Skipped>()

    /** The file at [path] holds nothing to measure, for [reason]: one dependency not measured. */
    fun skip(path: String, reason: String) {
        skipped += Skipped(path, 1, reason)
    }

    /** [base], written in the file at [path]; [UnreadableManifest] when it is the 21st distinct dependency. */
    fun add(base: BaseImage, path: String) {
        val placed = Placed(base, path)
        val entry = seen.getOrPut(key(base)) { Seen(placed, null) }
        if (seen.size > MAX_REFERENCES) {
            throw UnreadableManifest("the $files name more than $MAX_REFERENCES distinct images: over the $MAX_REFERENCES read")
        }
        if (entry.unpinned == null && isUnpinned(base)) entry.unpinned = placed
    }

    /** What the references measure: each distinct one looked up, and the unpinned ones counted, each with a finding. */
    fun gathered(): Gathered {
        val found = seen.values.map { found(it.first) }
        if (found.isNotEmpty() && found.none { it.lookup !is Lookup.Unresolved }) {
            throw UnreadableManifest("none of its ${found.size} $images can be placed")
        }
        val unpinned = seen.values.mapNotNull { it.unpinned }
        return Gathered(
            found,
            skipped,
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
        /** The name of the measurement these checks add to the shared five. */
        const val UNPINNED = "unpinned"

        /** The most distinct image references asked about: a token, a list and a few dates each, under Docker Hub's own budget. */
        const val MAX_REFERENCES = 20

        private const val OFFICIAL = "library"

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
