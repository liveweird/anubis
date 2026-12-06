package ch.nokillswit.anubis

import ch.nokillswit.anubis.checks.GradleUpdateGap
import ch.nokillswit.anubis.checks.NpmUpdateGap
import ch.nokillswit.anubis.engine.LazyRepoSource
import ch.nokillswit.anubis.model.CheckContext
import ch.nokillswit.anubis.model.CheckOutcome
import ch.nokillswit.anubis.model.Provenance
import ch.nokillswit.anubis.model.RepoRef
import ch.nokillswit.anubis.model.Severity
import ch.nokillswit.anubis.registry.MavenModule
import ch.nokillswit.anubis.registry.MavenRepository
import ch.nokillswit.anubis.registry.NpmPackument
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** What the update-gap checks measure, over repos held in memory and registries held in maps. */
class UpdateGapTest {
    private val repo = RepoRef.of("https://github.com/liveweird/flow")
    private val year = 31_557_600L
    private val day = 86_400L

    private fun at(seconds: Long): Instant = Instant.ofEpochSecond(seconds)

    private fun context(files: Map<String, String>): CheckContext =
        CheckContext(repo, LazyRepoSource(FakeWorkspace(mapOf(repo.name to MemoryTree(files))), repo))

    private fun gradle(catalog: String?, vararg more: Pair<String, String>): CheckContext =
        context(mapOf("build.gradle.kts" to "") + listOfNotNull(catalog?.let { "gradle/libs.versions.toml" to it }) + more)

    private fun measured(outcome: CheckOutcome): Map<String, Double> = outcome.measurements.associate { it.name to it.value }

    private fun lines(outcome: CheckOutcome): List<String> = outcome.findings.map { it.toString() }

    private fun releases(vararg versions: Pair<String, Long>): Map<String, Instant> = versions.associate { (v, s) -> v to at(s) }

    private val ktorCore = MavenModule("io.ktor", "ktor-server-core")

    // ---- Gradle

    private val catalog = """
        [versions]
        ktor = "3.5.0"
        kotlin = "2.5.0"

        [libraries]
        ktor-core = { module = "io.ktor:ktor-server-core", version.ref = "ktor" }
        guava = "com.google.guava:guava:33.8.0-jre"
        bom-member = "org.example:bom-member"

        [plugins]
        kotlin-jvm = { id = "org.jetbrains.kotlin.jvm", version.ref = "kotlin" }
    """.trimIndent()

    private val central = FakeMavenRepository(
        mapOf(
            ktorCore to releases("3.5.0" to 0, "3.6.2" to year, "3.7.0-beta1" to 5 * year, "3.4.0" to -year),
            MavenModule("com.google.guava", "guava") to
                releases("33.8.0-jre" to 0, "33.9.0-jre" to year / 2, "34.0.0-android" to 9 * year, "33.9.0-rc1-jre" to 9 * year),
            MavenModule("org.jetbrains.kotlin.jvm", "org.jetbrains.kotlin.jvm.gradle.plugin") to
                releases("2.5.0" to 0, "3.0.0" to 2 * year, "2.5.1" to day),
        ),
    )

    @Test
    fun `a gradle build is measured by the years between each version and the newest of its kind, and the majors it is behind`() {
        val check = GradleUpdateGap(central)
        val outcome = check.run(gradle(catalog))

        assertEquals(
            mapOf("libyears" to 3.5, "majors_behind" to 1.0, "outdated" to 3.0, "dependencies" to 3.0, "unresolved" to 0.0),
            measured(outcome),
        )
        assertEquals(listOf("years", "count", "count", "count", "count"), outcome.measurements.map { it.unit })
        assertTrue(outcome.measurements.map { it.name }.containsAll(check.measures), "every declared measurement is reported")
        assertEquals(
            listOf(
                "gradle/libs.versions.toml:11: org.jetbrains.kotlin.jvm:org.jetbrains.kotlin.jvm.gradle.plugin 2.5.0 -> 3.0.0: " +
                    "2.0 year(s) behind, a new major version",
                "gradle/libs.versions.toml:6: io.ktor:ktor-server-core 3.5.0 -> 3.6.2: 1.0 year(s) behind",
                "gradle/libs.versions.toml:7: com.google.guava:guava 33.8.0-jre -> 33.9.0-jre: 182 day(s) behind",
            ),
            lines(outcome),
        )
        assertEquals(Provenance("maven-central", "maven2"), outcome.provenance)
        assertEquals(
            listOf(
                "versions io.ktor:ktor-server-core", "publishedAt io.ktor:ktor-server-core:3.5.0",
                "publishedAt io.ktor:ktor-server-core:3.6.2",
            ),
            central.asked.take(3),
        )
    }

    @Test
    fun `a dependency at the newest version of its kind is current, and costs no date lookup`() {
        val current = FakeMavenRepository(mapOf(ktorCore to releases("3.5.0" to 0, "3.7.0-beta1" to year, "4.0.0.Final" to 0)))
        val outcome = GradleUpdateGap(current).run(gradle("[libraries]\nktor = \"io.ktor:ktor-server-core:4.0.0.Final\""))
        assertEquals(
            mapOf("libyears" to 0.0, "majors_behind" to 0.0, "outdated" to 0.0, "dependencies" to 1.0, "unresolved" to 0.0),
            measured(outcome),
        )
        assertEquals(emptyList(), outcome.findings)
        assertEquals(listOf("versions io.ktor:ktor-server-core"), current.asked)
    }

    @Test
    fun `a dependency is counted once per version, and the settings lockfile is read when there is one`() {
        val modules = mapOf(
            ktorCore to releases("3.5.0" to 0, "3.6.0" to day, "3.6.2" to 3 * day),
            MavenModule("io.ktor", "ktor-version-catalog") to releases("3.5.0" to 0, "3.6.2" to 10 * day),
        )
        val maven = FakeMavenRepository(modules)
        val lockfile = "# This is a Gradle generated file\nio.ktor:ktor-version-catalog:3.5.0=incomingCatalogForKtorLibs0\nempty=x\n"
        val outcome = GradleUpdateGap(maven).run(
            gradle(
                """
                [libraries]
                a = "io.ktor:ktor-server-core:3.5.0"
                b = { group = "io.ktor", name = "ktor-server-core", version = "3.5.0" }
                c = "io.ktor:ktor-server-core:3.6.0"
                """.trimIndent(),
                "settings-gradle.lockfile" to lockfile,
            ),
        )
        assertEquals(3.0, measured(outcome).getValue("outdated"))
        assertEquals(3.0, measured(outcome).getValue("dependencies"))
        assertEquals(
            listOf(
                "settings-gradle.lockfile:2: io.ktor:ktor-version-catalog 3.5.0 -> 3.6.2: 10 day(s) behind",
                "gradle/libs.versions.toml:2: io.ktor:ktor-server-core 3.5.0 -> 3.6.2: 3 day(s) behind",
                "gradle/libs.versions.toml:4: io.ktor:ktor-server-core 3.6.0 -> 3.6.2: 2 day(s) behind",
            ),
            lines(outcome),
        )
        assertEquals(1, maven.asked.count { it == "publishedAt io.ktor:ktor-server-core:3.5.0" })
    }

    @Test
    fun `only the ten largest gaps are findings, the largest first, and the sum has them all`() {
        val modules = (1..12).associate { MavenModule("g", "m$it") to releases("1.0" to 0, "1.1" to it * day) }
        val text = "[libraries]\n" + (1..12).joinToString("\n") { "m$it = \"g:m$it:1.0\"" }
        val outcome = GradleUpdateGap(FakeMavenRepository(modules)).run(gradle(text))
        assertEquals(78.0 * day / year, measured(outcome).getValue("libyears"))
        assertEquals(12.0, measured(outcome).getValue("outdated"))
        assertEquals(
            (12 downTo 3).map { "gradle/libs.versions.toml:${it + 1}: g:m$it 1.0 -> 1.1: $it day(s) behind" },
            lines(outcome),
        )
        assertEquals(setOf(Severity.LOW), outcome.findings.map { it.severity }.toSet())
    }

    /** [maven], except that it has no release date for [undatedVersion] of the module [undated] (`group:artifact`). */
    private fun withoutDate(maven: MavenRepository, undated: String, undatedVersion: String): MavenRepository =
        object : MavenRepository by maven {
            override fun publishedAt(module: MavenModule, version: String): Instant? =
                if ("$module" == undated && version == undatedVersion) null else maven.publishedAt(module, version)
        }

    @Test
    fun `what the registry cannot tell is unresolved, with a low finding where it is declared, and the rest is still measured`() {
        val partial = FakeMavenRepository(
            mapOf(
                MavenModule("g", "undated-used") to releases("1.0" to 0, "1.1" to day).minus("1.0"),
                MavenModule("g", "undated-newest") to releases("1.0" to 0, "1.1" to day),
                MavenModule("g", "fine") to releases("1.0" to 0, "2.0" to year),
            ),
        )
        val text = """
            [libraries]
            ranged = "g:ranged:[1.0,2.0)"
            missing = "g:missing:1.0"
            undated-used = "g:undated-used:1.0"
            undated-newest = "g:undated-newest:1.0"
            fine = "g:fine:1.0"
        """.trimIndent()
        val outcome = GradleUpdateGap(withoutDate(partial, "g:undated-newest", "1.1")).run(gradle(text))
        assertEquals(
            mapOf("libyears" to 1.0, "majors_behind" to 1.0, "outdated" to 1.0, "dependencies" to 5.0, "unresolved" to 4.0),
            measured(outcome),
        )
        assertEquals(
            listOf(
                "gradle/libs.versions.toml:6: g:fine 1.0 -> 2.0: 1.0 year(s) behind, a new major version",
                "gradle/libs.versions.toml:2: g:ranged [1.0,2.0): the version is not one this check can order",
                "gradle/libs.versions.toml:3: g:missing 1.0: Maven Central has no g:missing",
                "gradle/libs.versions.toml:4: g:undated-used 1.0: Maven Central has no release date for version 1.0",
                "gradle/libs.versions.toml:5: g:undated-newest 1.0: Maven Central has no release date for version 1.1",
            ),
            lines(outcome),
        )
        assertEquals(setOf(Severity.MEDIUM, Severity.LOW), outcome.findings.map { it.severity }.toSet())
    }

    @Test
    fun `a registry that fails, or a manifest that cannot be read, is an error with no measurements, never a partial sum`() {
        val failing = FakeMavenRepository(mapOf(ktorCore to releases("3.5.0" to 0)), failing = setOf(ktorCore))
        val down = GradleUpdateGap(failing).run(gradle("[libraries]\nktor = \"io.ktor:ktor-server-core:3.5.0\""))
        assertEquals("repo1.maven.org answered 503 for io.ktor:ktor-server-core", down.error)
        assertEquals(emptyList(), down.measurements)
        assertEquals(Provenance("maven-central", "maven2"), down.provenance)

        val noCatalog = GradleUpdateGap(central).run(gradle(null))
        assertEquals("the repo has no gradle/libs.versions.toml", noCatalog.error)
        val bundles = GradleUpdateGap(central).run(gradle("[bundles]\nx = []"))
        assertEquals("gradle/libs.versions.toml:1: the table [bundles] is not read (only versions, libraries, plugins)", bundles.error)
        val badLock = GradleUpdateGap(central).run(gradle(catalog, "settings-gradle.lockfile" to "nonsense"))
        assertEquals("settings-gradle.lockfile:1: this is not a locked dependency (group:artifact:version=configuration)", badLock.error)
    }

    // ---- npm

    private fun packageJson(names: List<String>) =
        """{"dependencies":{${names.joinToString(",") { "\"$it\":\"^1\"" }}}}"""

    private fun lock(vararg packages: String) =
        """{"lockfileVersion":3,"packages":{"":{},${packages.joinToString(",")}}}"""

    private fun locked(name: String, version: String, registry: String = "https://registry.npmjs.org/") =
        """"node_modules/$name":{"version":"$version","resolved":"$registry$name/-/$name-$version.tgz"}"""

    private fun packument(latest: String?, vararg releases: Pair<String, Long>) =
        NpmPackument(latest, releases.associate { (v, s) -> v to at(s) })

    @Test
    fun `an npm project is measured at the versions its lockfile installs, dev dependencies included, against the latest dist-tag`() {
        val registry = FakeNpmRegistry(
            mapOf(
                "react" to packument("20.0.0", "19.2.0" to 0, "20.0.0" to 2 * year, "21.0.0-rc.1" to 3 * year),
                "vite" to packument("8.1.0", "8.0.0" to 0, "8.1.0" to year / 2),
                "typescript" to packument("6.0.0", "6.0.0" to 0),
                "@playwright/test" to packument("1.59.0", "1.60.0" to day, "1.59.0" to 0),
            ),
        )
        val check = NpmUpdateGap(registry)
        val outcome = check.run(
            context(
                mapOf(
                    "package.json" to """{"dependencies":{"react":"^19"},"devDependencies":{"vite":"^8"}}""",
                    "package-lock.json" to lock(locked("react", "19.2.0"), locked("vite", "8.0.0")),
                    "web/package.json" to packageJson(listOf("react", "typescript", "@playwright/test")),
                    "web/package-lock.json" to
                        lock(locked("react", "19.2.0"), locked("typescript", "6.0.0"), locked("@playwright/test", "1.60.0")),
                ),
            ),
        )
        assertEquals(
            mapOf("libyears" to 2.5, "majors_behind" to 1.0, "outdated" to 2.0, "dependencies" to 4.0, "unresolved" to 0.0),
            measured(outcome),
        )
        assertTrue(outcome.measurements.map { it.name }.containsAll(check.measures), "every declared measurement is reported")
        assertEquals(
            listOf(
                "package.json: react 19.2.0 -> 20.0.0: 2.0 year(s) behind, a new major version",
                "package.json: vite 8.0.0 -> 8.1.0: 182 day(s) behind",
            ),
            lines(outcome),
        )
        assertEquals(Provenance("npm-registry", "packument"), outcome.provenance)
        // react at one version in two package.json files is asked once, so is each of the others.
        assertEquals(listOf("@playwright/test", "react", "typescript", "vite"), registry.asked.sorted())
    }

    @Test
    fun `an npm dependency the registry cannot place is unresolved, with a low finding at its package json`() {
        val registry = FakeNpmRegistry(
            mapOf(
                "no-latest" to packument(null, "1.0.0" to 0),
                "odd-latest" to packument("next", "1.0.0" to 0),
                "no-used-date" to packument("1.1.0", "1.1.0" to day),
                "no-latest-date" to packument("1.1.0", "1.0.0" to 0),
                "ahead" to packument("1.0.0", "1.0.0" to 0, "1.1.0-rc.1" to day),
                "equal" to packument("1.0.0", "1.0.0" to 0),
            ),
        )
        val names = listOf(
            "not-in-lock", "elsewhere", "unknown", "no-latest", "odd-latest", "no-used-date", "no-latest-date", "ahead", "equal",
        )
        val outcome = NpmUpdateGap(registry).run(
            context(
                mapOf(
                    "web/package.json" to packageJson(names + "date-version"),
                    "web/package-lock.json" to lock(
                        locked("elsewhere", "1.0.0", "git+ssh://example.invalid/"),
                        locked("unknown", "1.0.0"),
                        locked("no-latest", "1.0.0"),
                        locked("odd-latest", "1.0.0"),
                        locked("no-used-date", "1.0.0"),
                        locked("no-latest-date", "1.0.0"),
                        locked("ahead", "1.1.0-rc.1"),
                        locked("equal", "1.0.0"),
                        locked("date-version", "01.0.0"),
                    ),
                ),
            ),
        )
        assertEquals(
            mapOf("libyears" to 0.0, "majors_behind" to 0.0, "outdated" to 0.0, "dependencies" to 10.0, "unresolved" to 8.0),
            measured(outcome),
        )
        assertEquals(
            listOf(
                // The names are in the order package.json is read in: sorted.
                "web/package.json: date-version 01.0.0: the version is not a semantic version",
                "web/package.json: elsewhere 1.0.0: it does not come from the public npm registry",
                "web/package.json: no-latest 1.0.0: the npm registry names no usable latest version",
                "web/package.json: no-latest-date 1.0.0: the npm registry has no release date for version 1.1.0",
                "web/package.json: no-used-date 1.0.0: the npm registry has no release date for version 1.0.0",
                "web/package.json: not-in-lock: the lockfile does not install it",
                "web/package.json: odd-latest 1.0.0: the npm registry names no usable latest version",
                "web/package.json: unknown 1.0.0: the npm registry has no package unknown",
            ),
            lines(outcome),
        )
    }

    @Test
    fun `an npm project that cannot be read, or a registry that fails, is an error`() {
        val registry = FakeNpmRegistry(failing = setOf("react"))
        val down = NpmUpdateGap(registry).run(
            context(mapOf("package.json" to packageJson(listOf("react")), "package-lock.json" to lock(locked("react", "19.2.0")))),
        )
        assertEquals("registry.npmjs.org answered 503 for react", down.error)
        assertEquals(emptyList(), down.measurements)

        val none = NpmUpdateGap(registry).run(context(mapOf("build.gradle.kts" to "")))
        assertEquals("the repo has no package.json", none.error)
        val unlocked = NpmUpdateGap(registry).run(context(mapOf("web/package.json" to packageJson(listOf("react")))))
        assertEquals("the package.json in web has no lockfile beside it", unlocked.error)
        val yarn = NpmUpdateGap(registry).run(
            context(mapOf("package.json" to packageJson(listOf("react")), "yarn.lock" to "# yarn lockfile v1")),
        )
        assertEquals("yarn.lock is not valid JSON", yarn.error)
        val old = NpmUpdateGap(registry).run(
            context(
                mapOf("package.json" to packageJson(listOf("react")), "package-lock.json" to """{"lockfileVersion":1,"packages":{}}"""),
            ),
        )
        assertEquals("package-lock.json has lockfileVersion 1: only 2 and 3 are read", old.error)
        assertEquals(listOf("react"), registry.asked)
    }
}
