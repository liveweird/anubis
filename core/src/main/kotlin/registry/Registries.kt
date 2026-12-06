package ch.nokillswit.anubis.registry

import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger

/**
 * A public registry refused, could not be reached or answered something unusable (a 5xx, a 429, a redirect, a time-out, a spent
 * [RequestBudget]): a check turns it into an `ERROR`, never into a partial sum. "No such module" is no failure: it is a `null`.
 */
class RegistryException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

/** A Maven coordinate without its version (a plugin's marker is `<id>:<id>.gradle.plugin`). */
data class MavenModule(val group: String, val artifact: String) {
    override fun toString(): String = "$group:$artifact"
}

/** Maven Central, as far as the update-gap checks read it. Every call blocks and may throw [RegistryException]. */
interface MavenRepository {
    /** Every version of [module] Central lists, or null when it has no such module (or the coordinate is not one). */
    fun versions(module: MavenModule): List<String>?

    /** When [version] of [module] was published, or null when Central has no such version (or the coordinate is not one). */
    fun publishedAt(module: MavenModule, version: String): Instant?
}

/** What the npm registry says about one package: its `latest` dist-tag and when each version was published. */
data class NpmPackument(val latest: String?, val published: Map<String, Instant>)

/** The public npm registry. Every call blocks and may throw [RegistryException]. */
interface NpmRegistry {
    /** The packument of [name], or null when the registry has no such package (or the name is not a package name). */
    fun packument(name: String): NpmPackument?
}

/** The number of requests a run may send to the registries in all; one is shared by both clients of a run. */
class RequestBudget(private val max: Int = DEFAULT_MAX) {
    private val spent = AtomicInteger()

    init {
        require(max >= 1) { "a request budget is at least 1" }
    }

    /** Counts one request to [host]; [RegistryException] when the budget is used up (the request is then not sent). */
    fun spend(host: String) {
        if (spent.incrementAndGet() > max) throw RegistryException("the budget of $max registry requests is used up (asking $host)")
    }

    companion object {
        const val DEFAULT_MAX = 1_000
    }
}
