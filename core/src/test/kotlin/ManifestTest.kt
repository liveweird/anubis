package ch.nokillswit.anubis

import ch.nokillswit.anubis.engine.Catalog
import ch.nokillswit.anubis.git.GitException
import ch.nokillswit.anubis.manifest.GitPacks
import ch.nokillswit.anubis.manifest.ManifestException
import ch.nokillswit.anubis.manifest.PackManifests
import ch.nokillswit.anubis.manifest.PackSet
import ch.nokillswit.anubis.manifest.PackValidator
import ch.nokillswit.anubis.model.Bound
import ch.nokillswit.anubis.model.CheckId
import ch.nokillswit.anubis.model.MeasurementRef
import ch.nokillswit.anubis.model.Pack
import ch.nokillswit.anubis.model.PackId
import ch.nokillswit.anubis.model.PackStatus
import ch.nokillswit.anubis.model.Threshold
import ch.nokillswit.anubis.model.Trait
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.security.MessageDigest
import java.time.Clock
import java.time.Duration
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class ManifestTest {
    private val tmp: Path = Files.createTempDirectory("anubis-packs")

    @AfterTest
    fun `remove the temporary directory`() {
        tmp.toFile().setWritable(true)
        tmp.toFile().walkTopDown().forEach { it.setReadable(true) }
        tmp.toFile().deleteRecursively()
    }

    private val coverage = FakeCheck("coverage", measures = setOf("line_pct", "branch_pct")) { error("not run") }

    private fun manifest(
        id: String = "tests.v1",
        status: String = "available",
        checks: String = "  - id: coverage\n    thresholds:\n      - { measurement: line_pct, min: 90 }\n",
        changelog: String = "  - \"v1: initial (material)\"\n",
        extra: String = "",
    ) = "id: $id\ndimension: tests\nstatus: $status\nchecks:\n${checks}changelog:\n$changelog$extra"

    private fun write(root: Path, path: String, text: String) {
        root.resolve(path).also { it.parent.createDirectories() }.writeText(text)
    }

    private fun refused(text: String, path: String = "tests/v1/pack.yaml"): String =
        assertFailsWith<ManifestException> { PackManifests.parse(text, path) }.message.orEmpty()

    @Test
    fun `a ratchet threshold is written ratchet true, and reads into the ratchet bound`() {
        val pack = PackManifests.parse(
            manifest(checks = "  - id: coverage\n    thresholds:\n      - { measurement: line_pct, ratchet: true }\n"),
            "tests/v1/pack.yaml",
        )
        assertEquals(listOf(ratchet("coverage", "line_pct")), pack.thresholds)
        assertEquals("coverage.line_pct ratchet", pack.thresholds.single().toString())
    }

    @Test
    fun `adding a ratchet to a released pack is a material change`() {
        fun packWith(thresholds: String) =
            PackManifests.parse(manifest(checks = "  - id: coverage\n    thresholds:\n$thresholds"), "tests/v1/pack.yaml")
        val fixed = packWith("      - { measurement: line_pct, min: 90 }\n")
        val ratcheted = packWith("      - { measurement: line_pct, min: 90 }\n      - { measurement: branch_pct, ratchet: true }\n")
        val released = PackValidator.Released(PackSet(listOf(fixed), emptyList()), "v0.6.0")
        assertEquals(
            listOf(
                "tests/v1/pack.yaml: the checks, thresholds or appliesTo of tests.v1 changed since v0.6.0, a material change: " +
                    "ship it as the pack's next version, with a new or amended ADR (DESIGN.md §5.3)",
            ),
            PackValidator.problems(PackSet(listOf(ratcheted), emptyList()), listOf(coverage), released),
        )
    }

    @Test
    fun `a manifest reads into the pack it describes`() {
        val pack = PackManifests.parse(
            manifest(checks = "  - id: coverage\n    thresholds:\n      - { measurement: line_pct, min: 90 }\n" +
                "      - { measurement: branch_pct, max: 100 }\n  - id: flakes\n"),
            "tests/v1/pack.yaml",
        )
        assertEquals(
            Pack(
                PackId("tests.v1"), "tests", PackStatus.AVAILABLE, listOf(CheckId("coverage"), CheckId("flakes")),
                listOf(
                    Threshold(MeasurementRef(CheckId("coverage"), "line_pct"), Bound.AtLeast(90.0)),
                    Threshold(MeasurementRef(CheckId("coverage"), "branch_pct"), Bound.AtMost(100.0)),
                ),
            ),
            pack,
        )
        assertEquals("tests/v1/pack.yaml", PackManifests.pathOf(PackId("tests.v1")))
        assertEquals(null, PackManifests.pathOf(PackId("tests")))
    }

    @Test
    fun `a manifest is read strictly, and every refusal names the file`() {
        val path = "tests/v1/pack.yaml"
        assertTrue(refused(manifest(extra = "ratchet: down\n")).startsWith("$path: Unknown property 'ratchet'"))
        assertTrue(refused("id: tests.v1\n").startsWith("$path: "), refused("id: tests.v1\n"))
        mapOf(
            manifest(id = "Tests.v1") to "'Tests.v1' is not a pack id",
            manifest(id = "tests") to "the pack id tests must end in its version, like tests.v1",
            manifest(id = "tests.v2") to "pack tests.v2 belongs at tests/v2/pack.yaml",
            manifest(status = "stable") to "status 'stable' is none of incubating, available, deprecated",
            manifest(changelog = "").replace("changelog:\n", "changelog: []\n") to
                "pack tests.v1 needs a changelog",
            manifest(changelog = "  - \"v1: initial\"\n") to
                "the changelog entry 'v1: initial' does not end with (material) or (non-material)",
            manifest(checks = "  - id: Coverage\n") to "'Coverage' is not a check id",
            manifest(checks = "  - id: coverage\n    thresholds:\n      - { measurement: line_pct }\n") to
                "the threshold on coverage.line_pct needs exactly one of min, max, ratchet",
            manifest(checks = "  - id: coverage\n    thresholds:\n      - { measurement: line_pct, min: 1, max: 2 }\n") to
                "the threshold on coverage.line_pct needs exactly one of min, max, ratchet",
            manifest(checks = "  - id: coverage\n    thresholds:\n      - { measurement: line_pct, min: 1, ratchet: true }\n") to
                "the threshold on coverage.line_pct needs exactly one of min, max, ratchet",
            manifest(checks = "  - id: coverage\n    thresholds:\n      - { measurement: line_pct, max: 1, ratchet: true }\n") to
                "the threshold on coverage.line_pct needs exactly one of min, max, ratchet",
            manifest(checks = "  - id: coverage\n    thresholds:\n      - { measurement: line_pct, ratchet: false }\n") to
                "the threshold on coverage.line_pct says ratchet: false; write min or max, or ratchet: true",
            manifest(checks = "  - id: coverage\n    thresholds:\n      - { measurement: line_pct, min: 1, ratchet: false }\n") to
                "the threshold on coverage.line_pct says ratchet: false; write min or max, or ratchet: true",
            manifest(
                checks = "  - id: coverage\n    thresholds:\n      - { measurement: line_pct, ratchet: true }\n" +
                    "      - { measurement: line_pct, ratchet: true }\n",
            ) to "pack tests.v1 ratchets a measurement twice: coverage.line_pct",
            manifest(checks = "  - id: coverage\n") to "pack tests.v1 needs at least one threshold: a pack decides something",
        ).forEach { (text, message) -> assertEquals("$path: $message", refused(text), text) }
    }

    @Test
    fun `a directory yields its packs, and every misplaced or unreadable manifest is a problem`() {
        write(tmp, "tests/v1/pack.yaml", manifest())
        write(tmp, "tests/pack.yaml", manifest())
        write(tmp, "tests/v1/README.md", "notes")
        tmp.resolve("odd/v1/pack.yaml").createDirectories() // a pack.yaml that is a directory cannot be read, whoever runs the test
        val set = PackManifests.fromDirectory(tmp)
        assertEquals(listOf(PackId("tests.v1")), set.packs.map { it.id })
        assertEquals(
            listOf("odd/v1/pack.yaml: cannot be read", "tests/pack.yaml: pack tests.v1 belongs at tests/v1/pack.yaml"),
            set.problems,
        )
    }

    @Test
    fun `a directory that cannot be listed is a problem, not a crash`() {
        val locked = tmp.resolve("locked").createDirectories()
        Files.setPosixFilePermissions(locked, PosixFilePermissions.fromString("---------"))
        try {
            val set = PackManifests.fromDirectory(tmp)
            assertEquals(emptyList(), set.packs)
            assertTrue(set.problems.single().startsWith("$tmp cannot be listed: "), set.problems.toString())
        } finally {
            Files.setPosixFilePermissions(locked, PosixFilePermissions.fromString("rwx------"))
        }
    }

    @Test
    fun `the built-in packs come from the jar's index, and a broken jar is refused`() {
        assertEquals(
            listOf(
                PackId("buildtime.v0"), PackId("buildtime.v1"), PackId("buildtime.v2"), PackId("complexity.v1"), PackId("conventions.v1"),
                PackId("deps.v1"), PackId("deps.v2"), PackId("docs.v1"), PackId("docs.v2"), PackId("docs.v3"),
                PackId("tests.v1"), PackId("tests.v2"),
            ),
            PackManifests.builtIn().map { it.id },
        )
        assertEquals(null, PackManifests.resource("nowhere/v1/pack.yaml"))
        val files = mapOf("index" to "tests/v1/pack.yaml\n\n", "tests/v1/pack.yaml" to manifest())
        assertEquals(listOf(PackId("tests.v1")), PackManifests.manifestsFromResources(files::get).map { it.pack.id })
        assertEquals(
            "the built-in pack index is missing from the jar",
            assertFailsWith<IllegalStateException> { PackManifests.manifestsFromResources { null } }.message,
        )
        assertEquals(
            "the built-in packs are broken: tests/v2/pack.yaml: cannot be read",
            assertFailsWith<IllegalStateException> {
                PackManifests.manifestsFromResources(mapOf("index" to "tests/v2/pack.yaml")::get)
            }.message,
        )
    }

    @Test
    fun `the repo's own packs are valid against the checks Anubis ships`() {
        val packs = PackManifests.fromDirectory(File(System.getProperty("repo.root"), "packs").toPath())
        assertEquals(PackManifests.builtIn(), packs.packs)
        val checks = Catalog.checks(testClients(), Clock.systemUTC(),
        )
        assertEquals(emptyList(), PackValidator.problems(packs, checks))
    }

    @Test
    fun `every pack names checks Anubis has and measurements they declare`() {
        val unknownCheck = PackManifests.parse(
            manifest(checks = "  - id: coverage\n    thresholds:\n      - { measurement: line_pct, min: 90 }\n  - id: flakes\n"),
            "tests/v1/pack.yaml",
        )
        val undeclared = PackManifests.parse(
            manifest(id = "strict.v1", checks = "  - id: coverage\n    thresholds:\n      - { measurement: mutation_pct, min: 60 }\n"),
            "strict/v1/pack.yaml",
        )
        val set = PackSet(listOf(unknownCheck, undeclared), listOf("odd/pack.yaml: pack odd.v1 belongs at odd/v1/pack.yaml"))
        assertEquals(
            listOf(
                "odd/pack.yaml: pack odd.v1 belongs at odd/v1/pack.yaml",
                "tests/v1/pack.yaml: Anubis has no check flakes (it has: coverage)",
                "strict/v1/pack.yaml: check coverage does not declare the measurement mutation_pct (it declares: branch_pct, line_pct)",
            ),
            PackValidator.problems(set, listOf(coverage)),
        )
    }

    @Test
    fun `a released pack never disappears and never changes what decides it, unless it was incubating`() {
        fun pack(id: String, min: Double, status: String = "available", changelog: String = "  - \"v1: initial (material)\"\n") =
            PackManifests.parse(
                manifest(
                    id = id,
                    status = status,
                    changelog = changelog,
                    checks = "  - id: coverage\n    thresholds:\n      - { measurement: line_pct, min: $min }\n",
                ),
                PackManifests.pathOf(PackId(id))!!,
            )
        val released = PackValidator.Released(
            PackSet(
                listOf(pack("tests.v1", 90.0), pack("docs.v1", 90.0), pack("api.v1", 90.0, status = "incubating"), pack("old.v1", 1.0)),
                emptyList(),
            ),
            "v0.6.0",
        )
        val now = PackSet(
            listOf(
                pack("tests.v1", 80.0),
                pack(
                    "docs.v1",
                    90.0,
                    status = "deprecated",
                    changelog = "  - \"v1: initial (material)\"\n  - \"deprecated (non-material)\"\n",
                ),
                pack("api.v1", 50.0),
            ),
            emptyList(),
        )
        assertEquals(
            listOf(
                "tests/v1/pack.yaml: the checks, thresholds or appliesTo of tests.v1 changed since v0.6.0, a material change: " +
                    "ship it as the pack's next version, with a new or amended ADR (DESIGN.md §5.3)",
                "old/v1/pack.yaml: pack old.v1 was released in v0.6.0; deprecate it instead of removing it",
            ),
            PackValidator.problems(now, listOf(coverage), released),
        )
    }

    @Test
    fun `a released manifest this version cannot read is a problem, so the rule never goes quiet`() {
        val released = PackValidator.Released(PackSet(emptyList(), listOf("tests/v1/pack.yaml: Unknown property 'ratchet'")), "v0.6.0")
        assertEquals(
            listOf("as released in v0.6.0, tests/v1/pack.yaml: Unknown property 'ratchet': the material-change rule cannot check it"),
            PackValidator.problems(PackSet(emptyList(), emptyList()), listOf(coverage), released),
        )
    }

    @Test
    fun `a pack built in code without a version is named by its id`() {
        val unversioned = Pack(
            PackId("tests"), "tests", PackStatus.AVAILABLE, listOf(CheckId("flakes")),
            listOf(Threshold(MeasurementRef(CheckId("flakes"), "count"), Bound.AtMost(0.0))),
        )
        assertEquals(
            listOf(
                "tests: Anubis has no check flakes (it has: coverage)",
                "tests: pack tests was released in v1; deprecate it instead of removing it",
            ),
            PackValidator.problems(PackSet(listOf(unversioned), emptyList()), listOf(coverage)) +
                PackValidator.problems(
                    PackSet(emptyList(), emptyList()),
                    listOf(coverage),
                    PackValidator.Released(PackSet(listOf(unversioned), emptyList()), "v1"),
                ),
        )
    }

    @Test
    fun `a released version's packs are read from git, not from the work tree`() {
        TestGit.run(tmp, "init", "-q")
        TestGit.run(tmp, "-c", "user.name=t", "-c", "user.email=t@example.invalid", "commit", "-q", "--allow-empty", "-m", "before packs")
        TestGit.run(tmp, "tag", "v0.5.0")
        write(tmp, "packs/tests/v1/pack.yaml", manifest())
        write(tmp, "packs/tests/v1/notes.md", "notes")
        TestGit.run(tmp, "add", "packs")
        TestGit.run(tmp, "-c", "user.name=t", "-c", "user.email=t@example.invalid", "commit", "-q", "-m", "packs")
        TestGit.run(tmp, "tag", "v0.6.0")
        write(tmp, "packs/tests/v1/pack.yaml", manifest().replace("min: 90", "min: 80"))

        val packs = tmp.resolve("packs")
        val atRelease = GitPacks().read(packs, "v0.6.0")
        assertEquals(PackSet(listOf(PackManifests.parse(manifest(), "tests/v1/pack.yaml")), emptyList()), atRelease)
        assertEquals(PackSet(emptyList(), emptyList()), GitPacks().read(packs, "v0.5.0"))
        assertTrue(
            assertFailsWith<GitException> { GitPacks().read(packs, "v9.9.9") }.message.orEmpty()
                .startsWith("git ls-tree -r -z --name-only v9.9.9 -- packs/ failed: fatal: "),
        )
        assertEquals(
            "'--output=x' is not a git ref",
            assertFailsWith<IllegalArgumentException> { GitPacks().read(packs, "--output=x") }.message,
        )
        assertEquals("' ' is not a git ref", assertFailsWith<IllegalArgumentException> { GitPacks().read(packs, " ") }.message)
    }

    @Test
    fun `git that cannot start or does not finish is a GitException`() {
        val missing = assertFailsWith<GitException> { GitPacks(executable = tmp.resolve("no-git").toString()).read(tmp, "v1") }
        assertTrue(missing.message.orEmpty().startsWith("git cannot be started ("), missing.message)
        val slow = tmp.resolve("slow-git").also {
            it.writeText("#!/bin/sh\nsleep 5\n")
            it.toFile().setExecutable(true)
        }
        val silent = tmp.resolve("silent-git").also {
            it.writeText("#!/bin/sh\nexit 128\n")
            it.toFile().setExecutable(true)
        }
        assertEquals(
            "git ls-tree -r -z --name-only v1 -- ${tmp.fileName}/ failed: ",
            assertFailsWith<GitException> { GitPacks(silent.toString()).read(tmp, "v1") }.message,
        )
        assertEquals(
            "git ls-tree did not finish in 200 ms",
            assertFailsWith<GitException> { GitPacks(slow.toString(), Duration.ofMillis(200)).read(tmp, "v1") }.message,
        )
    }

    private fun withApplies(applies: String) =
        manifest(checks = "  - id: coverage\n    appliesTo: $applies\n    thresholds:\n      - { measurement: line_pct, min: 90 }\n")

    @Test
    fun `a check may say which traits a repo must all have, and omitting it means every repo`() {
        val pack = PackManifests.parse(
            manifest(
                checks = "  - id: coverage\n    appliesTo: [gradle, kotlin]\n    thresholds:\n" +
                    "      - { measurement: line_pct, min: 90 }\n" +
                    "  - id: flakes\n    appliesTo:\n      - react\n",
            ),
            "tests/v1/pack.yaml",
        )
        assertEquals(
            mapOf(CheckId("coverage") to setOf(Trait.GRADLE, Trait.KOTLIN), CheckId("flakes") to setOf(Trait.REACT)),
            pack.appliesTo,
        )
        assertEquals(emptyMap(), PackManifests.parse(manifest(), "tests/v1/pack.yaml").appliesTo)
    }

    @Test
    fun `an appliesTo that is empty, repeats a trait, names an unknown one or is no list is refused, naming the file`() {
        val path = "tests/v1/pack.yaml"
        val traits = Trait.entries.joinToString { it.id }
        mapOf(
            withApplies("[]") to "check coverage has an empty appliesTo: omit it to apply to every repo",
            withApplies("[kotlin, gradle, kotlin]") to "check coverage names the trait kotlin twice in appliesTo",
            withApplies("[cobol]") to "check coverage names the unknown trait 'cobol' in appliesTo; the traits are $traits",
            withApplies("[Kotlin]") to "check coverage names the unknown trait 'Kotlin' in appliesTo; the traits are $traits",
        ).forEach { (text, message) -> assertEquals("$path: $message", refused(text), text) }
        assertTrue(refused(withApplies("kotlin")).startsWith("$path: "), refused(withApplies("kotlin")))
        // The key with no value, or a null, is not "every repo": that is what leaving the key out says.
        listOf("", "~", "null").forEach {
            assertEquals("$path: check coverage: appliesTo needs at least one trait", refused(withApplies(it)), it)
        }
        assertTrue(refused(withApplies("{ a: b }")).startsWith("$path: "))
    }

    @Test
    fun `where a check applies is part of what decides a pack, so a released pack may not change it unless it was incubating`() {
        fun packWith(applies: String?, status: String = "available", id: String = "tests.v1") = PackManifests.parse(
            if (applies == null) {
                manifest(id = id, status = status)
            } else {
                withApplies(applies).replace("tests.v1", id).replace("available", status)
            },
            PackManifests.pathOf(PackId(id))!!,
        )
        fun problems(before: Pack, after: Pack) =
            PackValidator.problems(
                PackSet(listOf(after), emptyList()),
                listOf(coverage),
                PackValidator.Released(PackSet(listOf(before), emptyList()), "v0.6.0"),
            )
        val message = "tests/v1/pack.yaml: the checks, thresholds or appliesTo of tests.v1 changed since v0.6.0, a material change: " +
            "ship it as the pack's next version, with a new or amended ADR (DESIGN.md §5.3)"
        assertEquals(listOf(message), problems(packWith(null), packWith("[kotlin]")))
        assertEquals(listOf(message), problems(packWith("[kotlin]"), packWith(null)))
        assertEquals(listOf(message), problems(packWith("[kotlin]"), packWith("[kotlin, gradle]")))
        assertEquals(emptyList(), problems(packWith("[kotlin, gradle]"), packWith("[gradle, kotlin]")))
        assertEquals(emptyList(), problems(packWith(null, status = "incubating"), packWith("[kotlin]")))
    }

    @Test
    fun `buildtime v0 is byte for byte what was released, and has no appliesTo`() {
        val file = File(System.getProperty("repo.root"), "packs/buildtime/v0/pack.yaml")
        val digest = MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }
        assertEquals("5d5795f77f2629f035af0e0fd222965049df7d62ae57b12269661dd96a119108", digest)
        assertEquals(emptyMap(), PackManifests.builtIn().single { it.id == PackId("buildtime.v0") }.appliesTo)
    }
}
