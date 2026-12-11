package ch.nokillswit.anubis.checks

import ch.nokillswit.anubis.registry.HubImage
import ch.nokillswit.anubis.registry.ImageRegistry
import ch.nokillswit.anubis.registry.ImageTag
import ch.nokillswit.anubis.registry.NewerTags
import java.time.Instant

/**
 * How far behind the newest tag of a Docker Hub repository a used tag is: the lookup of `base-image-gap` (DESIGN.md M2-3b). The
 * tags that compete with the used one are ordered by [ImageTag]; the newest above it is the LATER-PUSHED of the newest overall and
 * the newest of its own major line (a line that is still rebuilt can be pushed after a higher version of an older line), and the
 * gap is the time between the two tags' last pushes: push dates, not release dates (Docker Hub gives no other without reading a
 * manifest). A tag the list does not hold, a list over one page, a tag that names no version and a tag with no push date are
 * unresolved; the registry is asked for the list of the repository once and for a date per tag at most once (it remembers).
 */
internal class ImageGap(private val images: ImageRegistry) {
    fun lookup(image: HubImage, tag: String): Lookup = UpdateGaps.resolving { compare(image, tag) }

    private fun compare(image: HubImage, tag: String): Lookup {
        val used = ImageTag.parse(tag)
        val list = used?.let { images.tags(image) }
        return when {
            used == null -> Lookup.Unresolved("the tag $tag names no version this check can order")
            list == null -> Lookup.Unresolved("Docker Hub has no public repository $image")
            !list.complete -> Lookup.Unresolved("Docker Hub lists the tags of $image over more than one page")
            tag !in list.names -> Lookup.Unresolved("Docker Hub lists no tag $tag of $image")
            else -> newest(image, used, list.names)
        }
    }

    private fun newest(image: HubImage, used: ImageTag, names: List<String>): Lookup {
        val newer = ImageTag.newerThan(used, names)
        return if (newer == null) Lookup.Current else dated(image, used, newer)
    }

    /**
     * The gap from [used] to the later-pushed of the [newer] tags; unresolved at the first tag it needs that has no push date,
     * with the others not asked after it (each date is a request of Docker Hub's own budget).
     */
    private fun dated(image: HubImage, used: ImageTag, newer: NewerTags): Lookup {
        val dates = HashMap<ImageTag, Instant>()
        val missing = listOfNotNull(used, newer.newest, newer.inLine).firstOrNull { tag ->
            pushed(image, tag)?.also { dates[tag] = it } == null
        }
        return if (missing != null) noDate(image, missing) else gap(used, newer, dates)
    }

    /** The target is the line's newest when it was pushed after the newest overall; a higher major then rides beside it, named. */
    private fun gap(used: ImageTag, newer: NewerTags, dates: Map<ImageTag, Instant>): Lookup {
        val newMajor = newer.newest.major > used.major
        val inLine = newer.inLine?.takeIf { dates.getValue(it) > dates.getValue(newer.newest) }
        val target = inLine ?: newer.newest
        val named = newer.newest.raw.takeIf { newMajor && inLine != null }
        return UpdateGaps.behind(target.raw, dates.getValue(used), dates.getValue(target), newMajor, newerMajor = named)
    }

    private fun pushed(image: HubImage, tag: ImageTag): Instant? = images.pushedAt(image, tag.raw)

    private fun noDate(image: HubImage, tag: ImageTag) = Lookup.Unresolved("Docker Hub has no push date for $image:${tag.raw}")
}
