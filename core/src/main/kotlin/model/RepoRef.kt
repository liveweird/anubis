package ch.nokillswit.anubis.model

import java.nio.file.Path

/**
 * A repository to assess: a short [name] for reports and its [address]. An https or http URL is kept in the canonical form of
 * `conformance/v1` §6.2 (`https://host/path`, host lowercased, no trailing `/` or `.git`), so it compares equal to Toadie's
 * `repository`; the SSH and scp forms are not handled yet. Anything else is a local path, made absolute and normalised, so
 * `.` and the same directory spelled out are one repo.
 */
data class RepoRef(val name: String, val address: String) {
    init {
        require(name.isNotBlank() && '/' !in name) { "a repo name is one non-blank path segment" }
    }

    override fun toString(): String = name

    companion object {
        private val HTTP_URL = Regex("^(?i)https?://([^/]+)(/.*)?$")
        private val OTHER_SCHEME = Regex("^[A-Za-z][A-Za-z0-9+.-]*://")

        /** The repo at [address]; its name is the address's last path segment without `.git`. */
        fun of(address: String): RepoRef {
            val trimmed = address.trim()
            require(trimmed.isNotEmpty()) { "a repo address must not be blank" }
            val url = HTTP_URL.matchEntire(trimmed)
            require(url != null || !OTHER_SCHEME.containsMatchIn(trimmed)) {
                "only https:// repository addresses are supported, not '$trimmed'"
            }
            val canonical = if (url == null) {
                Path.of(trimmed).toAbsolutePath().normalize().toString()
            } else {
                val path = url.groupValues[2].trimEnd('/').removeSuffix(".git")
                require(path.isNotEmpty()) { "the URL '$trimmed' names no repository" }
                "https://${url.groupValues[1].lowercase()}$path"
            }
            val name = canonical.substringAfterLast('/').removeSuffix(".git")
            require(name.isNotEmpty()) { "the repo address '$trimmed' has no last path segment to name it by" }
            return RepoRef(name, canonical)
        }
    }
}
