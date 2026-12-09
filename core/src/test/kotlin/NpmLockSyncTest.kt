package ch.nokillswit.anubis

import ch.nokillswit.anubis.checks.NpmLock
import ch.nokillswit.anubis.checks.NpmLockSync
import ch.nokillswit.anubis.checks.UnreadableManifest
import ch.nokillswit.anubis.engine.LazyRepoSource
import ch.nokillswit.anubis.model.CheckContext
import ch.nokillswit.anubis.model.CheckOutcome
import ch.nokillswit.anubis.model.Provenance
import ch.nokillswit.anubis.model.ReadsRepo
import ch.nokillswit.anubis.model.RepoRef
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Whether a lockfile still records the ranges its package.json declares, over repos held in memory. */
class NpmLockSyncTest {
    private val repo = RepoRef.of("https://github.com/liveweird/flow")

    private fun context(files: Map<String, String>): CheckContext =
        CheckContext(repo, LazyRepoSource(FakeWorkspace(mapOf(repo.name to MemoryTree(files))), repo))

    private fun section(name: String, ranges: Map<String, String>): String =
        if (ranges.isEmpty()) "" else ""","$name":{${ranges.entries.joinToString(",") { """"${it.key}":"${it.value}"""" }}}"""

    private fun sections(
        dependencies: Map<String, String>,
        dev: Map<String, String>,
        optional: Map<String, String>,
        peer: Map<String, String>,
    ): String = section("dependencies", dependencies) + section("devDependencies", dev) +
        section("optionalDependencies", optional) + section("peerDependencies", peer)

    private fun manifest(
        dependencies: Map<String, String> = emptyMap(),
        dev: Map<String, String> = emptyMap(),
        optional: Map<String, String> = emptyMap(),
        peer: Map<String, String> = emptyMap(),
    ) = """{"name":"web"${sections(dependencies, dev, optional, peer)}}"""

    private fun lock(
        dependencies: Map<String, String> = emptyMap(),
        dev: Map<String, String> = emptyMap(),
        optional: Map<String, String> = emptyMap(),
        peer: Map<String, String> = emptyMap(),
    ) = """{"name":"web","lockfileVersion":3,"packages":{"":{"name":"web"${sections(dependencies, dev, optional, peer)}}}}"""

    private fun measured(outcome: CheckOutcome): Map<String, Double> = outcome.measurements.associate { it.name to it.value }

    private fun lines(outcome: CheckOutcome): List<String> = outcome.findings.map { it.toString() }

    @Test
    fun `a lockfile that records the ranges of its package json is in sync, nested ones too`() {
        val check = NpmLockSync()
        assertIs<ReadsRepo>(check)
        val deps = mapOf("react" to "^19.2.0", "react-dom" to "^19.2.0")
        val dev = mapOf("typescript" to "^6.0.0")
        val outcome = check.run(
            context(
                mapOf(
                    "package.json" to manifest(deps, dev),
                    "package-lock.json" to lock(deps, dev),
                    "web/package.json" to manifest(peer = mapOf("react" to ">=18"), optional = mapOf("fsevents" to "2")),
                    "web/package-lock.json" to lock(peer = mapOf("react" to ">=18"), optional = mapOf("fsevents" to "2")),
                ),
            ),
        )
        assertEquals(mapOf("out_of_sync" to 0.0, "dependencies" to 5.0, "unlocked" to 0.0), measured(outcome))
        assertEquals(emptyList(), outcome.findings)
        assertEquals(Provenance("repo-files", "npm-lock-sync-1"), outcome.provenance)
        assertEquals(check.measures, outcome.measurements.map { it.name }.toSet())
        assertEquals(NpmLockSync.ID, check.id)
        assertEquals("npm-lock-sync", check.id.value)
    }

    @Test
    fun `a range the two spell differently, or only one has, is out of sync, in every section, both ways`() {
        val outcome = NpmLockSync().run(
            context(
                mapOf(
                    "package.json" to manifest(
                        dependencies = mapOf("react" to "^19.2.0", "added" to "^1.0.0", "same" to "1"),
                        dev = mapOf("typescript" to "^5.0.0"),
                        optional = mapOf("fsevents" to "2"),
                        peer = mapOf("vite" to ">=7"),
                    ),
                    "package-lock.json" to lock(
                        dependencies = mapOf("react" to "^19.0.0", "removed" to "^2.0.0", "same" to "1"),
                        dev = mapOf("typescript" to "^4.9.5"),
                        optional = mapOf("fsevents" to "2"),
                        peer = mapOf("vite" to ">=7", "rollup" to "4"),
                    ),
                ),
            ),
        )
        assertEquals(mapOf("out_of_sync" to 5.0, "dependencies" to 6.0, "unlocked" to 0.0), measured(outcome))
        assertEquals(
            listOf(
                "package.json: added (dependencies): package.json asks ^1.0.0, the lockfile does not list it",
                "package.json: react (dependencies): package.json asks ^19.2.0, the lockfile recorded ^19.0.0",
                "package.json: removed (dependencies): the lockfile lists ^2.0.0, package.json does not",
                "package.json: typescript (devDependencies): package.json asks ^5.0.0, the lockfile recorded ^4.9.5",
                "package.json: rollup (peerDependencies): the lockfile lists 4, package.json does not",
            ),
            lines(outcome),
        )
    }

    @Test
    fun `a name in both dependencies and optionalDependencies is optional only, as npm writes the lockfile`() {
        val files = mapOf(
            "package.json" to manifest(mapOf("react" to "^19.2.0", "fsevents" to "2"), optional = mapOf("fsevents" to "2")),
            "package-lock.json" to lock(mapOf("react" to "^19.2.0"), optional = mapOf("fsevents" to "2")),
        )
        val outcome = NpmLockSync().run(context(files))
        assertEquals(mapOf("out_of_sync" to 0.0, "dependencies" to 2.0, "unlocked" to 0.0), measured(outcome))
        assertEquals(emptyList(), outcome.findings)
        // A lockfile that does still list the duplicate under dependencies is out of sync: npm would have dropped it.
        val twice = lock(mapOf("react" to "^19.2.0", "fsevents" to "2"), optional = mapOf("fsevents" to "2"))
        val stale = NpmLockSync().run(context(files + ("package-lock.json" to twice)))
        assertEquals(listOf("package.json: fsevents (dependencies): the lockfile lists 2, package.json does not"), lines(stale))
    }

    @Test
    fun `a dependency moved from one section to another counts on both sides`() {
        val outcome = NpmLockSync().run(
            context(
                mapOf(
                    "package.json" to manifest(dev = mapOf("vite" to "^8.0.0")),
                    "package-lock.json" to lock(dependencies = mapOf("vite" to "^8.0.0")),
                ),
            ),
        )
        assertEquals(2.0, measured(outcome).getValue("out_of_sync"))
        assertEquals(
            listOf(
                "package.json: vite (dependencies): the lockfile lists ^8.0.0, package.json does not",
                "package.json: vite (devDependencies): package.json asks ^8.0.0, the lockfile does not list it",
            ),
            lines(outcome),
        )
    }

    @Test
    fun `only the ten first entries are findings, and one line counts the rest`() {
        val names = (1..12).associate { "p%02d".format(it) to "^1.0.0" }
        val outcome = NpmLockSync().run(context(mapOf("package.json" to manifest(names), "package-lock.json" to lock())))
        assertEquals(12.0, measured(outcome).getValue("out_of_sync"))
        assertEquals(11, outcome.findings.size)
        assertEquals("package.json: p10 (dependencies): package.json asks ^1.0.0, the lockfile does not list it", lines(outcome)[9])
        assertEquals("package.json: and 2 more out of sync", lines(outcome).last())
        val ten = manifest(names.toList().take(10).toMap())
        val exactly = NpmLockSync().run(context(mapOf("package.json" to ten, "package-lock.json" to lock())))
        assertEquals(10, exactly.findings.size)
    }

    @Test
    fun `a package json with another tool's lockfile or none is not compared and counts as unlocked, with one finding`() {
        val outcome = NpmLockSync().run(
            context(
                mapOf(
                    "package.json" to manifest(mapOf("react" to "^19.0.0")),
                    "package-lock.json" to lock(mapOf("react" to "^19.0.0")),
                    "apps/yarn/package.json" to manifest(mapOf("a" to "1", "b" to "1", "c" to "1")),
                    "apps/yarn/yarn.lock" to "# yarn lockfile v1",
                    "apps/bun/package.json" to manifest(mapOf("d" to "1")),
                    "apps/bun/bun.lock" to "{}",
                    "packages/vendored/package.json" to manifest(mapOf("a" to "1", "b" to "1")),
                    "packages/empty/package.json" to "{}",
                ),
            ),
        )
        assertEquals(mapOf("out_of_sync" to 0.0, "dependencies" to 1.0, "unlocked" to 6.0), measured(outcome))
        assertEquals(
            listOf(
                "apps/bun/package.json: an unsupported lockfile, bun.lock: 1 dependency not compared",
                "apps/yarn/package.json: an unsupported lockfile, yarn.lock: 3 dependencies not compared",
                "packages/vendored/package.json: no lockfile beside it: 2 dependencies not compared",
            ),
            lines(outcome),
        )
    }

    @Test
    fun `a repo with no package json, or none beside a package lock, is an error and measures nothing`() {
        val check = NpmLockSync()
        listOf(
            mapOf("build.gradle.kts" to "") to "the repo has no package.json",
            mapOf("package.json" to manifest(), "yarn.lock" to "") to
                "no package.json has a package-lock.json beside it: package.json (an unsupported lockfile, yarn.lock)",
            mapOf("package.json" to manifest(), "web/package.json" to manifest()) to
                "no package.json has a package-lock.json beside it: package.json (no lockfile beside it), " +
                "web/package.json (no lockfile beside it)",
        ).forEach { (files, reason) ->
            val outcome = check.run(context(files))
            assertEquals(reason, outcome.error)
            assertEquals(emptyList(), outcome.measurements)
        }
    }

    @Test
    fun `a lockfile or a package json that cannot be read as such is an error naming the file`() {
        val ok = manifest(mapOf("react" to "^19.0.0"))
        val check = NpmLockSync()
        listOf(
            mapOf("package.json" to ok, "package-lock.json" to "{") to "package-lock.json is not valid JSON",
            mapOf("package.json" to ok, "package-lock.json" to "[]") to "package-lock.json is not a JSON object",
            mapOf("package.json" to ok, "package-lock.json" to """{"lockfileVersion":1,"dependencies":{}}""") to
                "package-lock.json has lockfileVersion 1: only 2 and 3 are read",
            mapOf("package.json" to ok, "package-lock.json" to """{"lockfileVersion":3}""") to "package-lock.json has no packages object",
            mapOf("package.json" to ok, "package-lock.json" to """{"lockfileVersion":3,"packages":{"node_modules/a":{"version":"1"}}}""") to
                "package-lock.json has no root entry",
            mapOf("package.json" to ok, "package-lock.json" to """{"lockfileVersion":3,"packages":{"":{"dependencies":["a"]}}}""") to
                "package-lock.json: the root entry: dependencies is not an object",
            mapOf("package.json" to ok, "package-lock.json" to """{"lockfileVersion":3,"packages":{"":{"dependencies":{"a":1}}}}""") to
                "package-lock.json: the root entry: the range of a in dependencies is not text",
            mapOf("package.json" to """{"dependencies":{"a":{"x":1}}}""", "package-lock.json" to lock()) to
                "package.json: the range of a in dependencies is not text",
        ).forEach { (files, reason) ->
            val outcome = check.run(context(files))
            assertEquals(reason, outcome.error, files.toString())
            assertEquals(emptyList(), outcome.measurements)
        }
    }

    @Test
    fun `the ranges of a package json and of a lockfile's root entry are read by section, an absent section being empty`() {
        val declared = NpmLock.manifestRanges("""{"dependencies":{"a":"^1"},"scripts":{"x":"y"}}""", "package.json")
        assertEquals(NpmLock.SECTIONS, declared.keys.toList())
        assertEquals(mapOf("a" to "^1"), declared.getValue("dependencies"))
        assertEquals(emptyMap(), declared.getValue("peerDependencies"))
        val refused = assertFailsWith<UnreadableManifest> { NpmLock.manifestRanges("[]", "package.json") }
        assertTrue(refused.reason.endsWith("is not a JSON object"), refused.reason)
    }
}
