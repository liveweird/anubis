package ch.nokillswit.anubis

import ch.nokillswit.anubis.registry.AnswerOverBound
import ch.nokillswit.anubis.registry.HubImage
import ch.nokillswit.anubis.registry.ImageRegistry
import ch.nokillswit.anubis.registry.MavenModule
import ch.nokillswit.anubis.registry.MavenRepository
import ch.nokillswit.anubis.registry.NpmPackument
import ch.nokillswit.anubis.registry.NpmRegistry
import ch.nokillswit.anubis.registry.RegistryException
import ch.nokillswit.anubis.registry.TagList
import java.time.Instant

/**
 * Maven Central in memory: the publication time of every version of each module. A module in [failing] answers with a
 * [RegistryException], as a 5xx would; one in [overBound] has an answer over the 2 MiB bound; every question asked is kept in [asked].
 */
class FakeMavenRepository(
    private val modules: Map<MavenModule, Map<String, Instant>> = emptyMap(),
    private val failing: Set<MavenModule> = emptySet(),
    private val overBound: Set<MavenModule> = emptySet(),
) : MavenRepository {
    val asked = mutableListOf<String>()

    override fun versions(module: MavenModule): List<String>? {
        asked += "versions $module"
        if (module in failing) throw RegistryException("repo1.maven.org answered 503 for $module")
        if (module in overBound) throw AnswerOverBound(2 * 1024 * 1024)
        return modules[module]?.keys?.toList()
    }

    override fun publishedAt(module: MavenModule, version: String): Instant? {
        asked += "publishedAt $module:$version"
        if (module in failing) throw RegistryException("repo1.maven.org answered 503 for $module")
        return modules[module]?.get(version)
    }
}

/**
 * The npm registry in memory: a packument per name. A name in [failing] answers with a [RegistryException], one in [overBound]
 * with an answer over the 64 MiB bound.
 */
class FakeNpmRegistry(
    private val packuments: Map<String, NpmPackument> = emptyMap(),
    private val failing: Set<String> = emptySet(),
    private val overBound: Set<String> = emptySet(),
) : NpmRegistry {
    val asked = mutableListOf<String>()

    override fun packument(name: String): NpmPackument? {
        asked += name
        if (name in failing) throw RegistryException("registry.npmjs.org answered 503 for $name")
        if (name in overBound) throw AnswerOverBound(64 * 1024 * 1024)
        return packuments[name]
    }
}

/**
 * Docker Hub in memory: the last push of every tag of each image (null: the tag is listed and has no date). An image in
 * [incomplete] lists with a next page, one in [failing] answers with a [RegistryException] as a 5xx would, one in [overBound]
 * has a list over the 4 MiB bound; every question asked is kept in [asked].
 */
class FakeImageRegistry(
    private val images: Map<HubImage, Map<String, Instant?>> = emptyMap(),
    private val incomplete: Set<HubImage> = emptySet(),
    private val failing: Set<HubImage> = emptySet(),
    private val overBound: Set<HubImage> = emptySet(),
) : ImageRegistry {
    val asked = mutableListOf<String>()

    override fun tags(image: HubImage): TagList? {
        asked += "tags $image"
        if (image in failing) throw RegistryException("registry-1.docker.io answered 503 for $image")
        if (image in overBound) throw AnswerOverBound(4 * 1024 * 1024)
        return images[image]?.let { TagList(it.keys.toList(), image !in incomplete) }
    }

    override fun pushedAt(image: HubImage, tag: String): Instant? {
        asked += "pushedAt $image:$tag"
        if (image in failing) throw RegistryException("hub.docker.com answered 503 for $image")
        return images[image]?.get(tag)
    }
}
