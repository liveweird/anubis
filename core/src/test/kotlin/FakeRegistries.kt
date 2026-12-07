package ch.nokillswit.anubis

import ch.nokillswit.anubis.registry.AnswerOverBound
import ch.nokillswit.anubis.registry.MavenModule
import ch.nokillswit.anubis.registry.MavenRepository
import ch.nokillswit.anubis.registry.NpmPackument
import ch.nokillswit.anubis.registry.NpmRegistry
import ch.nokillswit.anubis.registry.RegistryException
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
