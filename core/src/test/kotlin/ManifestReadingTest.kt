package ch.nokillswit.anubis

import ch.nokillswit.anubis.checks.GradleDependency
import ch.nokillswit.anubis.checks.LockedPackage
import ch.nokillswit.anubis.checks.ManifestFiles
import ch.nokillswit.anubis.checks.NpmLock
import ch.nokillswit.anubis.checks.SettingsLockfile
import ch.nokillswit.anubis.checks.UnreadableManifest
import ch.nokillswit.anubis.checks.VersionCatalog
import ch.nokillswit.anubis.model.RepoFile
import ch.nokillswit.anubis.model.RepoTree
import ch.nokillswit.anubis.registry.MavenModule
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ManifestReadingTest {
    private fun refusal(block: () -> Unit): String = assertFailsWith<UnreadableManifest> { block() }.reason

    private fun dependency(group: String, artifact: String, version: String, line: Int) =
        GradleDependency(MavenModule(group, artifact), version, line)

    // An excerpt of Hammurabi's catalog (2026-12-07): comments, versions, the three library forms, a BOM-versioned one, plugins.
    private val hammurabi = """
        [versions]
        angus-mail = "2.0.5"
        # detekt 1.23.x embeds a pre-2.x Kotlin compiler.
        detekt = "1.23.8"
        netty = "4.2.20.Final"
        opentelemetry-ktor = "2.33.1-alpha"
        guava = "33.8.0-jre"

        [libraries]
        angus-mail = { module = "org.eclipse.angus:angus-mail", version.ref = "angus-mail" }
        opentelemetry-ktor = { module = "io.opentelemetry.instrumentation:opentelemetry-ktor-3.0", version.ref = "opentelemetry-ktor" }
        postgresql = { module = "org.postgresql:postgresql", version = "42.7.14" }
        # No version.ref: versioned by the reactor-bom platform above.
        reactor-netty-core = { module = "io.projectreactor.netty:reactor-netty-core" }
        guava = { module = "com.google.guava:guava", version.ref = "guava" }

        [plugins]
        detekt = { id = "io.gitlab.arturbosch.detekt", version.ref = "detekt" }
        kotlin-jvm = { id = "org.jetbrains.kotlin.jvm", version.ref = "netty" } # a trailing comment
    """.trimIndent()

    @Test
    fun `a catalog is read into dependencies with their lines, versions by reference or inline, and the BOM-versioned one left out`() {
        assertEquals(
            listOf(
                dependency("org.eclipse.angus", "angus-mail", "2.0.5", 10),
                dependency("io.opentelemetry.instrumentation", "opentelemetry-ktor-3.0", "2.33.1-alpha", 11),
                dependency("org.postgresql", "postgresql", "42.7.14", 12),
                dependency("com.google.guava", "guava", "33.8.0-jre", 15),
                dependency("io.gitlab.arturbosch.detekt", "io.gitlab.arturbosch.detekt.gradle.plugin", "1.23.8", 18),
                dependency("org.jetbrains.kotlin.jvm", "org.jetbrains.kotlin.jvm.gradle.plugin", "4.2.20.Final", 19),
            ),
            VersionCatalog.parse(hammurabi),
        )
    }

    @Test
    fun `the other forms are read too, a version declared after its use, group and name, strings and tables with odd spacing`() {
        val text = """
            [libraries]
            late = { module = "g:late", version.ref = "later" }
            split = { group = "com.example", name = "split", version = "1.0" }
            string = "com.example:string:2.0"
            bare = "com.example:bare"
            spaced={module="g:spaced",version="3.1"}
            padded = {   module   =   "g:padded"  ,  version = "1.1"   }   # and a comment
            [versions]
            later = "9.9"
            [plugins]
            short = "org.example.plugin:1.4"
            unversioned = { id = "org.example.other" }
        """.trimIndent()
        assertEquals(
            listOf(
                dependency("g", "late", "9.9", 2),
                dependency("com.example", "split", "1.0", 3),
                dependency("com.example", "string", "2.0", 4),
                dependency("g", "spaced", "3.1", 6),
                dependency("g", "padded", "1.1", 7),
                dependency("org.example.plugin", "org.example.plugin.gradle.plugin", "1.4", 11),
            ),
            VersionCatalog.parse(text),
        )
    }

    @Test
    fun `a catalog line outside the subset is refused with its path and line`() {
        val table = "[libraries]\n"
        mapOf(
            "[bundles]\nx = [\"a\"]" to "gradle/libs.versions.toml:1: the table [bundles] is not read (only versions, libraries, plugins)",
            "a = \"1\"" to "gradle/libs.versions.toml:1: an entry outside a table",
            "[versions]\nthis is not toml" to "gradle/libs.versions.toml:2: this is not a key = value line",
            "[versions]\nx = { strictly = \"1\" }" to "gradle/libs.versions.toml:2: the version x is not a plain string",
            "[versions]\nx = \"1\"\nx = \"2\"" to "gradle/libs.versions.toml:3: the version x is declared twice",
            "[versions]\nx = '1'" to "gradle/libs.versions.toml:2: '\"' is expected at column 1 of the value",
            "[versions]\nx =" to "gradle/libs.versions.toml:2: '\"' is expected at column 1 of the value",
            "[versions]\nx = \"1" to "gradle/libs.versions.toml:2: a string is not closed",
            "[versions]\nx = \"1\\n\"" to "gradle/libs.versions.toml:2: an escape in a string is not read",
            "[versions]\nx = \"1\" \"2\"" to "gradle/libs.versions.toml:2: unexpected '\"2\"' after the value",
            "[versions]\nx = \"\"\"1\"\"\"" to "gradle/libs.versions.toml:2: unexpected '\"1\"\"\"' after the value",
            "${table}a = { module = \"g:a\"" to "gradle/libs.versions.toml:2: '}' is expected at column 17 of the value",
            "${table}a = { module = \"g:a\", }" to "gradle/libs.versions.toml:2: a key is expected in the table",
            "${table}a = { module \"g:a\" }" to "gradle/libs.versions.toml:2: '=' is expected at column 10 of the value",
            "${table}a = { module = \"g:a\", module = \"g:b\" }" to "gradle/libs.versions.toml:2: the key module is given twice",
            "${table}a = { module = \"g:a\", classifier = \"x\" }" to
                "gradle/libs.versions.toml:2: the key classifier is not read (only module, group, name, version, version.ref)",
            "${table}a = { module = \"g:a\", group = \"g\" }" to
                "gradle/libs.versions.toml:2: a library names either a module, or a group and a name",
            "${table}a = { group = \"g\" }" to "gradle/libs.versions.toml:2: a module is group:artifact",
            "${table}a = { name = \"n\" }" to "gradle/libs.versions.toml:2: a module is group:artifact",
            "${table}a = { }" to "gradle/libs.versions.toml:2: a library names either a module, or a group and a name",
            "${table}a = { module = \"g\" }" to "gradle/libs.versions.toml:2: a module is group:artifact",
            "${table}a = \"g\"" to "gradle/libs.versions.toml:2: 'g' is not group:artifact[:version]",
            "${table}a = \"g:a:1:2\"" to "gradle/libs.versions.toml:2: 'g:a:1:2' is not group:artifact[:version]",
            "${table}a = { module = \"g:a\", version = \"1\", version.ref = \"x\" }" to
                "gradle/libs.versions.toml:2: an entry has either version or version.ref",
            "${table}a = { module = \"g:a\", version.ref = \"nope\" }" to
                "gradle/libs.versions.toml:2: version.ref 'nope' is not in [versions]",
            "[plugins]\na = { version = \"1\" }" to "gradle/libs.versions.toml:2: a plugin needs an id",
            "[plugins]\na = { id = \"x\", group = \"g\" }" to
                "gradle/libs.versions.toml:2: the key group is not read (only id, version, version.ref)",
            "[plugins]\na = \"x\"" to "gradle/libs.versions.toml:2: 'x' is not id:version",
        ).forEach { (text, reason) -> assertEquals(reason, refusal { VersionCatalog.parse(text) }, text) }
        assertEquals("other.toml:1: an entry outside a table", refusal { VersionCatalog.parse("a = \"1\"", "other.toml") })
    }

    @Test
    fun `an imported catalog is read from the settings lockfile, comments and the empty line skipped`() {
        val text = """
            # This is a Gradle generated file for dependency locking.
            # Manual edits can break the build and are not advised.
            io.ktor:ktor-version-catalog:3.6.1=incomingCatalogForKtorLibs0
            empty=incomingCatalogForLibs0

            org.example:other-catalog:1.0.0=a,b
        """.trimIndent()
        assertEquals(
            listOf(dependency("io.ktor", "ktor-version-catalog", "3.6.1", 3), dependency("org.example", "other-catalog", "1.0.0", 6)),
            SettingsLockfile.parse(text),
        )
        assertEquals(emptyList(), SettingsLockfile.parse("empty=\n"))
        val reason = "settings-gradle.lockfile:2: this is not a locked dependency (group:artifact:version=configuration)"
        assertEquals(reason, refusal { SettingsLockfile.parse("empty=x\ngroup:artifact=conf") })
        val other = "s.lock:1: this is not a locked dependency (group:artifact:version=configuration)"
        assertEquals(other, refusal { SettingsLockfile.parse("x", "s.lock") })
    }

    // An excerpt of Lettuce's web/package-lock.json (2026-12-07): the root, three direct packages, a nested copy, a link and a git package.
    private val lock = """
        {
          "name": "web", "version": "0.0.0", "lockfileVersion": 3, "requires": true,
          "packages": {
            "": { "name": "web", "version": "0.0.0", "license": "MIT" },
            "node_modules/react": {
              "version": "19.3.0", "resolved": "https://registry.npmjs.org/react/-/react-19.3.0.tgz", "license": "MIT"
            },
            "node_modules/@types/react": {
              "version": "19.3.0", "resolved": "https://registry.npmjs.org/@types/react/-/react-19.3.0.tgz", "dev": true
            },
            "node_modules/typescript": { "version": "6.0.3", "resolved": "https://registry.npmjs.org/typescript/-/typescript-6.0.3.tgz" },
            "node_modules/react/node_modules/scheduler": {
              "version": "0.1.0", "resolved": "https://registry.npmjs.org/scheduler/-/s-0.1.0.tgz"
            },
            "node_modules/shared": { "resolved": "../shared", "link": true },
            "node_modules/forked": { "version": "1.0.0", "resolved": "git+ssh://git@github.com/example/forked.git#abc" },
            "node_modules/loose": { "version": "1.0.0" },
            "node_modules/numeric": { "version": 3 },
            "packages/web": { "version": "1.0.0" }
          }
        }
    """.trimIndent()

    @Test
    fun `a package lock is read by the packages installed at the top of node_modules, and where they came from`() {
        assertEquals(
            mapOf(
                "react" to LockedPackage("19.3.0", true),
                "@types/react" to LockedPackage("19.3.0", true),
                "typescript" to LockedPackage("6.0.3", true),
                "forked" to LockedPackage("1.0.0", false),
                "loose" to LockedPackage("1.0.0", false),
            ),
            NpmLock.parse(lock, "web/package-lock.json"),
        )
        val v2 = """{"lockfileVersion": 2, "packages": {"node_modules/a": {"version": "1.0.0"}}}"""
        assertEquals(setOf("a"), NpmLock.parse(v2, "p").keys)
    }

    @Test
    fun `a package lock that is not a v2 or v3 lock of packages is refused with its path`() {
        mapOf(
            "not json" to "web/package-lock.json is not valid JSON",
            "[]" to "web/package-lock.json is not a JSON object",
            "{}" to "web/package-lock.json has lockfileVersion null: only 2 and 3 are read",
            """{"lockfileVersion": 1, "dependencies": {}}""" to "web/package-lock.json has lockfileVersion 1: only 2 and 3 are read",
            """{"lockfileVersion": "x"}""" to "web/package-lock.json has lockfileVersion \"x\": only 2 and 3 are read",
            """{"lockfileVersion": {}}""" to "web/package-lock.json has lockfileVersion {}: only 2 and 3 are read",
            """{"lockfileVersion": 3}""" to "web/package-lock.json has no packages object",
            """{"lockfileVersion": 3, "packages": []}""" to "web/package-lock.json has no packages object",
            """{"lockfileVersion": 3, "packages": {"node_modules/a": 1}}""" to
                "web/package-lock.json: the entry node_modules/a is not an object",
        ).forEach { (text, reason) -> assertEquals(reason, refusal { NpmLock.parse(text, "web/package-lock.json") }, text) }
    }

    /** A tree of named files with the sizes the test says: what [ManifestFiles] checks before it reads. */
    private class SizedTree(private val sizes: Map<String, Long>, private val text: String?) : RepoTree {
        override val commit: String? = null
        override val files = sizes.map { RepoFile(it.key, it.value) }
        override val links = emptyMap<String, String>()
        var asked: Int? = null

        override fun head(path: String, maxBytes: Int): String? {
            asked = maxBytes
            return text
        }
    }

    @Test
    fun `a manifest is read whole, and refused when it is absent, over the bound or unreadable`() {
        val tree = SizedTree(mapOf("a.toml" to 10L, "big.json" to 5000L), "ten bytes!")
        assertEquals("ten bytes!", ManifestFiles.read(tree, "a.toml"))
        assertEquals(10, tree.asked)
        assertEquals("ten bytes!", ManifestFiles.read(tree, "big.json", maxBytes = 5000))
        assertEquals("big.json is 5000 bytes, over the 4999 bytes read", refusal { ManifestFiles.read(tree, "big.json", maxBytes = 4999) })
        assertEquals("nope.json is not in the repo", refusal { ManifestFiles.read(tree, "nope.json") })
        assertEquals(
            "a.toml is listed but cannot be read",
            refusal { ManifestFiles.read(SizedTree(mapOf("a.toml" to 10L), null), "a.toml") },
        )
        assertEquals(4 * 1024 * 1024, ManifestFiles.MAX_BYTES)
    }
}
