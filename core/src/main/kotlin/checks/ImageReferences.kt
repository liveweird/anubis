package ch.nokillswit.anubis.checks

import ch.nokillswit.anubis.registry.HubImage

/** What an image reference points at: a repository of Docker Hub, or something else this check never asks. */
internal sealed interface ImageReference {
    /** Whether the reference names its image by a `sha256` digest, which the tag beside it cannot move away from. */
    val pinned: Boolean

    /** The repository [image] of Docker Hub at [tag]. */
    data class OnHub(val image: HubImage, val tag: String, override val pinned: Boolean) : ImageReference

    /** A reference that is not a repository of Docker Hub, or names no tag to compare: never fetched. */
    data class Elsewhere(val reason: String, override val pinned: Boolean) : ImageReference
}

/**
 * An image reference (`[host/]path[:tag][@digest]`) read as text and classified, never fetched (DESIGN.md M2-3b). Only a missing
 * host, `docker.io` and `index.docker.io` (in any case: a registry name is case-insensitive) mean Docker Hub; any other host
 * (`ghcr.io`, `localhost:5000`) is [ImageReference.Elsewhere],
 * so the repo's text cannot steer a request to another registry. A bare name is an official image (`node` is `library/node`);
 * a reference with no tag and no digest is `latest`.
 */
internal object ImageReferences {
    private val DOCKER_HUB_HOSTS = setOf("docker.io", "index.docker.io")
    private val DIGEST = Regex("sha256:[0-9a-fA-F]{64}")
    private val HOST_TEXT = Regex("[A-Za-z0-9.:_-]{1,253}")

    private const val OFFICIAL = "library"
    private const val LATEST = "latest"
    private const val BARE = 1
    private const val NAMESPACED = 2

    private fun elsewhere(host: String): String =
        "a registry other than Docker Hub (${host.takeIf { HOST_TEXT.matches(it) } ?: "?"}) is not measured"

    /** The reference's parts: its registry [host] (null: none written), the [repository] path, the [tag] and the [digest]. */
    private data class Parts(val host: String?, val repository: List<String>, val tag: String?, val digest: String?)

    private fun split(reference: String): Parts {
        val name = reference.substringBefore('@')
        val colon = name.indexOf(':', name.lastIndexOf('/') + 1)
        val path = (if (colon >= 0) name.substring(0, colon) else name).split('/')
        val host = path.first().takeIf { path.size > 1 && ('.' in it || ':' in it || it == "localhost") }
        return Parts(
            host,
            path.drop(if (host == null) 0 else 1),
            if (colon >= 0) name.substring(colon + 1) else null,
            if ('@' in reference) reference.substringAfter('@') else null,
        )
    }

    /** Why a reference is not a repository of Docker Hub at a tag, or null when it is one. */
    private fun rejection(parts: Parts): String? = when {
        parts.host != null && parts.host.lowercase() !in DOCKER_HUB_HOSTS -> elsewhere(parts.host)
        parts.tag == null && parts.digest != null -> "a digest with no tag names no version"
        parts.repository.size > NAMESPACED -> "the reference is not a Docker Hub repository name"
        else -> null
    }

    fun parse(reference: String): ImageReference {
        val parts = split(reference)
        val pinned = parts.digest != null && DIGEST.matches(parts.digest)
        val reason = rejection(parts)
        val repository = parts.repository
        return when {
            reason != null -> ImageReference.Elsewhere(reason, pinned)
            repository.size == BARE -> ImageReference.OnHub(HubImage(OFFICIAL, repository[0]), parts.tag ?: LATEST, pinned)
            else -> ImageReference.OnHub(HubImage(repository[0], repository[1]), parts.tag ?: LATEST, pinned)
        }
    }
}
