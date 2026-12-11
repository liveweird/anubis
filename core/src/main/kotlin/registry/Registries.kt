package ch.nokillswit.anubis.registry

import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger

/**
 * A public registry refused, could not be reached or answered something unusable (a 5xx, a 429, a redirect, a time-out, a spent
 * [RequestBudget]): a check turns it into an `ERROR`, never into a partial sum. "No such module" is no failure: it is a `null`;
 * an answer over the bound is an [AnswerOverBound].
 */
open class RegistryException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

/**
 * A registry's answer is longer than the bound ([limitBytes], counted after decoding). It is a [RegistryException] a caller that
 * can place the one dependency may catch: "the answer is too large to read" is not "there is no such module", and it is no
 * reason to lose the measurements of the rest. Uncaught, it is as any failure.
 */
class AnswerOverBound(val limitBytes: Int) : RegistryException("the answer is over the ${describe(limitBytes)} bound") {
    /** The bound for people: whole MiB as `2 MiB`, anything else in bytes. */
    val bound: String get() = describe(limitBytes)

    private companion object {
        const val MIB = 1024 * 1024

        fun describe(bytes: Int): String = if (bytes % MIB == 0) "${bytes / MIB} MiB" else "$bytes bytes"
    }
}

/** A Maven coordinate without its version (a plugin's marker is `<id>:<id>.gradle.plugin`). */
data class MavenModule(val group: String, val artifact: String) {
    override fun toString(): String = "$group:$artifact"
}

/** Maven Central, as far as the update-gap checks read it. Every call blocks and may throw [RegistryException]. */
interface MavenRepository {
    /**
     * Every version of [module] Central lists, or null when it has no such module (or the coordinate is not one);
     * [AnswerOverBound] when the list is longer than the bound.
     */
    fun versions(module: MavenModule): List<String>?

    /** When [version] of [module] was published, or null when Central has no such version (or the coordinate is not one). */
    fun publishedAt(module: MavenModule, version: String): Instant?
}

/** What the npm registry says about one package: its `latest` dist-tag and when each version was published. */
data class NpmPackument(val latest: String?, val published: Map<String, Instant>)

/** The public npm registry. Every call blocks and may throw [RegistryException]. */
interface NpmRegistry {
    /**
     * The packument of [name], or null when the registry has no such package (or the name is not a package name);
     * [AnswerOverBound] when the document is longer than the bound.
     */
    fun packument(name: String): NpmPackument?
}

/** A repository of Docker Hub: its [namespace] (`library` for an official image) and [name]. */
data class HubImage(val namespace: String, val name: String) {
    override fun toString(): String = "$namespace/$name"
}

/** The tag names of one repository, as one answer lists them; [complete] is false when the registry says there is a next page. */
data class TagList(val names: List<String>, val complete: Boolean)

/** Docker Hub, as far as the base-image check reads it. Every call blocks and may throw [RegistryException]. */
interface ImageRegistry {
    /**
     * Every tag name of [image], or null when there is no such public repository (or the name is not one);
     * [AnswerOverBound] when the list is longer than the bound.
     */
    fun tags(image: HubImage): TagList?

    /** When [tag] of [image] was last pushed, or null when there is no such tag (or the name is not one). */
    fun pushedAt(image: HubImage, tag: String): Instant?
}

/** The number of requests a run may send to the registries in all; one is shared by the clients of a run that are given it. */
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
