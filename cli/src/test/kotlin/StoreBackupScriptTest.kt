package ch.nokillswit.anubis.cli

import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.concurrent.TimeUnit
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * `scripts/store.sh backup|backups|verify|restore` (0.29.0): the store's dumps. Offline and never near a real engine. A stub `docker`
 * records every call and answers like a small engine; its `run --entrypoint sh` really runs the in-container script on the host over
 * a temporary directory standing in for the backups volume (so the retention and the listing are held for real), with a stub
 * `pg_dump`. HOME is a temporary directory the script must leave empty.
 */
class StoreBackupScriptTest {
    private val repo = File(System.getProperty("repo.root"))
    private val tmp: Path = Files.createTempDirectory("anubis-store-backup-script").toRealPath()
    private val home: Path = Files.createDirectories(tmp.resolve("home"))
    private val volume: Path = Files.createDirectories(tmp.resolve("volume"))
    private val callsFile = tmp.resolve("docker.calls")
    private val bin: Path = Files.createDirectories(tmp.resolve("stub-bin")).also { dir ->
        install("store-docker-stub.sh", dir.resolve("docker"))
        install("store-pg-dump-stub.sh", dir.resolve("pg_dump"))
    }

    @AfterTest
    fun `remove the temporary directory`() {
        tmp.toFile().deleteRecursively()
    }

    private fun install(resource: String, target: Path) {
        checkNotNull(javaClass.getResourceAsStream("/$resource")).use { Files.copy(it, target, StandardCopyOption.REPLACE_EXISTING) }
        target.toFile().setExecutable(true)
    }

    private data class Result(val code: Int, val out: String, val err: String)

    private data class Call(val args: List<String>, val passwords: Int) {
        fun line() = args.joinToString(" ")
    }

    private fun store(
        vararg args: String,
        extra: Map<String, String> = emptyMap(),
        path: String = "$bin:${System.getenv("PATH")}",
    ): Result {
        val out = tmp.resolve("out.txt").toFile()
        val err = tmp.resolve("err.txt").toFile()
        val process = ProcessBuilder("bash", "scripts/store.sh", *args).directory(repo).redirectOutput(out).redirectError(err).apply {
            environment().apply {
                keys.filter { it.startsWith("ANUBIS_STORE") || it.startsWith("STUB_") || it.contains("PASSWORD", ignoreCase = true) }
                    .forEach { remove(it) }
                put("HOME", home.toString())
                put("PATH", path)
                put("STUB_CALLS", callsFile.toString())
                put("STUB_BACKUPS", volume.toString())
                putAll(extra)
            }
        }.start()
        assertTrue(process.waitFor(60, TimeUnit.SECONDS), "store.sh ${args.toList()} did not finish")
        assertEquals(emptyList(), home.toFile().list()!!.toList(), "the script makes no file on the host")
        return Result(process.exitValue(), out.readText(), err.readText())
    }

    private fun calls(): List<Call> = if (callsFile.exists()) {
        callsFile.readText().split('\u001e').dropLast(1).map { record ->
            val fields = record.split('\u001f').dropLast(1)
            Call(fields.drop(1), fields.first().removePrefix("passwords=").toInt())
        }
    } else {
        emptyList()
    }

    /** The `docker run` calls, after `run` and up to the image (the option list), then what follows it. */
    private fun runs(): List<Call> = calls().filter { it.args.first() == "run" }

    private fun dump(project: String, stamp: String, content: String = "old dump\n") =
        volume.resolve("$project-$stamp.dump").also { it.writeText(content) }

    /** Whether every scratch database a call created was dropped again by a later call. */
    private fun scratchDropped(): Boolean {
        val statements = runs().mapNotNull { step -> step.args.takeIf { "psql" in it }?.last() }
        val created = statements.filter { it.startsWith("CREATE DATABASE ") }.map { it.removePrefix("CREATE DATABASE ") }
        return created.isNotEmpty() && created.all { name -> statements.any { it == "DROP DATABASE IF EXISTS $name WITH (FORCE)" } }
    }

    private fun volumeFiles(): List<String> = volume.listDirectoryEntries().map { it.name }.sorted()

    private val old = listOf("20260101T000000Z", "20260102T000000Z", "20260103T000000Z", "20260104T000000Z", "20260105T000000Z")

    @Test
    fun `a wrong command line is a usage error and calls nothing`() {
        listOf(
            arrayOf(), arrayOf("bogus"), arrayOf("backup", "now"), arrayOf("backups", "-l"), arrayOf("verify"), arrayOf("verify", "a", "b"),
            arrayOf("restore"), arrayOf("restore", "--yes"), arrayOf("restore", "a", "b"), arrayOf("restore", "a", "--force"),
            arrayOf("up", "--yes"),
        ).forEach { args ->
            val result = store(*args)
            assertEquals(2, result.code, args.toList().toString())
            assertEquals(
                "usage: scripts/store.sh up | status | down | backup | backups | verify NAME | restore NAME [--yes]\n",
                result.err,
            )
        }
        assertEquals(emptyList(), calls())
    }

    @Test
    fun `backup dumps in a one-off container of the store's image on its network into the backups volume`() {
        val result = store("backup")
        assertEquals(0, result.code, result.err)
        val name = volumeFiles().single()
        assertTrue(Regex("""anubis-\d{8}T\d{6}Z\.dump""").matches(name), name)
        assertEquals("PGDMP-fake\n", volume.resolve(name).readText())
        assertEquals("store: backup $name (11 bytes) in volume anubis_backups\n", result.out)

        val c = calls()
        assertEquals(listOf("ps", "network", "compose", "run"), c.map { it.args.first() }, c.map { it.line() }.toString())
        assertEquals(listOf("network", "inspect", "anubis_default"), c[1].args)
        assertEquals(listOf("--images"), c[2].args.takeLast(1))
        val run = c[3].args
        val image = "postgres:stub@sha256:0"
        assertEquals(listOf("run", "--rm", "--network", "anubis_default", "--read-only", "--tmpfs", "/tmp:size=64m"), run.take(7))
        listOf(
            listOf("--cap-drop", "ALL"), listOf("--security-opt", "no-new-privileges:true"), listOf("--memory", "512m"),
            listOf("--pids-limit", "128"), listOf("-v", "anubis_backups:/backups"), listOf("--entrypoint", "sh", image, "-c"),
        ).forEach { options ->
            assertTrue(run.windowed(options.size).any { it == options }, "the container is given $options: ${run.take(30)}")
        }
        assertEquals(listOf("sh", name, "anubis", "14", "anubis_backups", "anubis-store", "anubis", "anubis"), run.takeLast(8))
        // The committed literal is the container's, as an argument; no password variable reached docker itself.
        assertTrue(run.contains("PGPASSWORD=anubis"))
        assertEquals(listOf(0, 0, 0, 0), c.map { it.passwords })
        listOf("--publish", "-p", "--privileged", "--user").forEach { assertFalse(it in run, "no $it") }
    }

    @Test
    fun `backup keeps the newest N dumps of its own project and deletes nothing else`() {
        old.forEach { dump("anubis", it) }
        // Not this project's: another project's dump, a name that only starts like it, a partial dump, a stray file.
        dump("anubis-care-check", "20250101T000000Z")
        dump("anubis-care", "20250102T000000Z")
        volume.resolve("anubis-20250103T000000Z.dump.partial").writeText("partial")
        volume.resolve("notes.txt").writeText("notes")

        val result = store("backup", extra = mapOf("ANUBIS_STORE_BACKUPS" to "3"))
        assertEquals(0, result.code, result.err)
        val kept = volumeFiles()
        val fresh = kept.single { Regex("""anubis-\d{8}T\d{6}Z\.dump""").matches(it) && it !in old.map { s -> "anubis-$s.dump" } }
        assertEquals(
            listOf(
                "anubis-20250103T000000Z.dump.partial", "anubis-care-20250102T000000Z.dump", "anubis-care-check-20250101T000000Z.dump",
                "anubis-20260104T000000Z.dump", "anubis-20260105T000000Z.dump", fresh, "notes.txt",
            ).sorted(),
            kept,
        )
        assertEquals(
            listOf("anubis-20260101T000000Z.dump", "anubis-20260102T000000Z.dump", "anubis-20260103T000000Z.dump"),
            Regex("""removed the older dump (\S+)""").findAll(result.out).map { it.groupValues[1] }.toList().sorted(),
        )
        assertTrue("(keeping the newest 3)" in result.out, result.out)
    }

    @Test
    fun `backup keeps 14 by default, and a larger count removes none`() {
        (1..14).forEach { dump("anubis", "202601%02dT000000Z".format(it)) }
        assertEquals(0, store("backup").code)
        assertEquals(14, volumeFiles().size, "the 15th dump pushed the oldest out")
        assertFalse(volume.resolve("anubis-20260101T000000Z.dump").exists())

        assertEquals(0, store("backup", extra = mapOf("ANUBIS_STORE_BACKUPS" to "9999")).code)
        assertTrue(volumeFiles().size >= 14, "a count above the dumps there are removes none")
    }

    @Test
    fun `a bad ANUBIS_STORE_BACKUPS is refused with exit 64 before docker is called`() {
        listOf("0", "-1", "abc", "1.5", "007", "10000", " 5", "5 ").forEach { value ->
            val result = store("backup", extra = mapOf("ANUBIS_STORE_BACKUPS" to value))
            assertEquals(64, result.code, value)
            assertEquals("store: ANUBIS_STORE_BACKUPS must be a whole number from 1 to 9999 (how many dumps to keep)\n", result.err, value)
        }
        assertEquals(emptyList(), calls())
        assertEquals(emptyList(), volumeFiles())
    }

    @Test
    fun `backup, verify and restore refuse when the store is not running, or its network is gone, and run nothing`() {
        dump("anubis", old.first())
        val name = "anubis-${old.first()}.dump"
        listOf(arrayOf("backup"), arrayOf("verify", name), arrayOf("restore", name, "--yes"))
            .forEach { args ->
                val result = store(*args, extra = mapOf("STUB_STORE" to ""))
                assertEquals(1, result.code, args.toList().toString())
                assertEquals("store: the store is not running (project anubis): scripts/store.sh up\n", result.err)
            }
        val noNetwork = store("backup", extra = mapOf("STUB_NETWORK_EXIT" to "1"))
        assertEquals(1, noNetwork.code)
        assertEquals("store: the store's network anubis_default does not exist: scripts/store.sh up\n", noNetwork.err)
        assertEquals(emptyList(), runs())
        assertEquals(listOf("anubis-${old.first()}.dump"), volumeFiles())
    }

    @Test
    fun `backups needs only the volume, so it works with the store down and its network gone, on no network at all`() {
        dump("anubis", old.first(), "x".repeat(8))
        val result = store("backups", extra = mapOf("STUB_STORE" to "", "STUB_NETWORK_EXIT" to "1"))
        assertEquals(0, result.code, result.err)
        assertEquals("anubis-${old.first()}.dump  8 bytes  2026-01-01T00:00:00Z\n", result.out)
        assertEquals(listOf("volume", "compose", "run"), calls().map { it.args.first() }, "no ps, no network inspect")
        val run = runs().single().args
        assertEquals(listOf("--network", "none"), run.slice(2..3))
        assertFalse("anubis_default" in run)
    }

    @Test
    fun `a failed dump leaves no partial file and deletes no older dump`() {
        old.forEach { dump("anubis", it) }
        val result = store("backup", extra = mapOf("ANUBIS_STORE_BACKUPS" to "1", "STUB_DUMP_EXIT" to "1"))
        assertEquals(1, result.code)
        assertEquals(old.map { "anubis-$it.dump" }, volumeFiles(), "the older dumps stay: the new one never existed")
    }

    @Test
    fun `a failing docker fails the backup with its exit code, and a missing docker is refused`() {
        assertEquals(17, store("backup", extra = mapOf("STUB_COMPOSE_EXIT" to "17")).code)
        val bare = Files.createDirectories(tmp.resolve("bare-bin"))
        Files.createSymbolicLink(bare.resolve("dirname"), Path.of("/usr/bin/dirname"))
        val name = "anubis-20260101T000000Z.dump"
        listOf(arrayOf("backup"), arrayOf("backups"), arrayOf("verify", name), arrayOf("restore", name, "--yes"))
            .forEach { args ->
            val result = store(*args, path = bare.toString())
            assertEquals(1, result.code, args.toList().toString())
            assertEquals("store: docker is not on the PATH\n", result.err)
        }
    }

    @Test
    fun `backups lists the project's dumps newest first with their size and time, and nothing else`() {
        old.take(2).forEach { dump("anubis", it, "x".repeat(40)) }
        dump("anubis-care-check", "20250101T000000Z")
        volume.resolve("notes.txt").writeText("notes")
        val result = store("backups")
        assertEquals(0, result.code, result.err)
        assertEquals(
            "anubis-20260102T000000Z.dump  40 bytes  2026-01-02T00:00:00Z\nanubis-20260101T000000Z.dump  40 bytes  2026-01-01T00:00:00Z\n",
            result.out,
        )
        val run = runs().single().args
        assertTrue("anubis_backups:/backups:ro" in run, "the listing mounts the volume read-only")
    }

    @Test
    fun `backups says so when there is no dump, or no backups volume yet`() {
        assertEquals("store: no dumps of project anubis in volume anubis_backups\n", store("backups").out)
        Files.deleteIfExists(callsFile)
        val none = store("backups", extra = mapOf("STUB_VOLUME_EXIT" to "1"))
        assertEquals(0, none.code)
        assertEquals("store: no backups volume anubis_backups yet: scripts/store.sh backup makes it\n", none.out)
        assertEquals(emptyList(), runs(), "no volume, no container")
    }

    @Test
    fun `a name that is a path, a dot-dot, another project's or no dump is refused with exit 64 before anything runs`() {
        listOf(
            "../anubis-20260101T000000Z.dump", "/etc/passwd", "a/anubis-20260101T000000Z.dump", "anubis-..-20260101T000000Z.dump",
            "anubis-20260101T000000Z.dump/..", "other-20260101T000000Z.dump", "anubis-care-20260101T000000Z.dump.partial",
            "anubis-20260101.dump", "x", "anubis-20260101T000000Z.dump\nrm",
            // another project's name that only starts like this one's: project anubis is not anubis-care
            "anubis-care-20260101T000000Z.dump", "anubis-care-check-20260101T000000Z.dump",
        ).forEach { name ->
            listOf(arrayOf("verify", name), arrayOf("restore", name), arrayOf("restore", name, "--yes")).forEach { args ->
                val result = store(*args)
                assertEquals(64, result.code, args.toList().toString())
                assertTrue("is not a dump of project anubis" in result.err, result.err)
            }
        }
        assertEquals(emptyList(), calls())
    }

    @Test
    fun `a dump the volume does not hold is refused for verify and restore`() {
        val name = "anubis-${old.first()}.dump"
        listOf(arrayOf("verify", name), arrayOf("restore", name), arrayOf("restore", name, "--yes")).forEach { args ->
            val result = store(*args)
            assertEquals(1, result.code, args.toList().toString())
            assertEquals("store: $name is not in the volume anubis_backups (scripts/store.sh backups lists the dumps)\n", result.err)
        }
        val noVolume = store("restore", name, "--yes", extra = mapOf("STUB_VOLUME_EXIT" to "1"))
        assertEquals(1, noVolume.code)
        assertEquals("store: there is no backups volume anubis_backups: scripts/store.sh backup makes it\n", noVolume.err)
        assertTrue(runs().none { it.args.contains("pg_restore") }, "nothing was restored")
    }

    @Test
    fun `restore without --yes says what it would replace with both versions, exits 64 and changes nothing`() {
        val name = dump("anubis", old.first()).name
        val result = store("restore", name)
        assertEquals(64, result.code, result.err)
        assertEquals("", result.out)
        listOf(
            "restore $name would REPLACE the contents of the database anubis of project anubis with that dump",
            "now:  Flyway version 6, 12 runs, 34 results", "dump: Flyway version 6, 12 runs, 34 results",
            "the Flyway versions agree: the version check passes", "pg_restore --clean --if-exists --single-transaction",
            "an object the dump does not hold is left as it is",
            "refuses while another container runs on anubis_default", "never stops or starts one",
            "nothing was changed: scripts/store.sh restore $name --yes does it",
        ).forEach { assertTrue(it in result.err, "$it in ${result.err}") }
        assertFalse("every table is dropped" in result.err, "the old, wrong wording is gone")
        assertTrue(runs().none { it.args.contains("--clean") }, "the store's own database was never restored into")
        assertEquals(listOf(name), volumeFiles())
        assertTrue(scratchDropped(), "the scratch database the check used is dropped again")
    }

    @Test
    fun `restore without --yes says it would be refused when the dump is of another Flyway version`() {
        val name = dump("anubis", old.first()).name
        val result = store("restore", name, extra = mapOf("STUB_FACTS" to "5|3|9"))
        assertEquals(64, result.code, result.err)
        assertTrue("now:  Flyway version 6, 12 runs, 34 results" in result.err, result.err)
        assertTrue("dump: Flyway version 5, 3 runs, 9 results" in result.err, result.err)
        assertTrue("it would be REFUSED: $name holds Flyway version 5 but the store is at 6" in result.err, result.err)
        assertFalse("the version check passes" in result.err, result.err)
    }

    @Test
    fun `restore without --yes on a store with no schema says so, and the check passes`() {
        val name = dump("anubis", old.first()).name
        val result = store("restore", name, extra = mapOf("STUB_STORE_NO_SCHEMA" to "1", "STUB_FACTS" to "5|3|9"))
        assertEquals(64, result.code, result.err)
        assertTrue("now:  no schema (an empty database)" in result.err, result.err)
        assertTrue("dump: Flyway version 5, 3 runs, 9 results" in result.err, result.err)
        assertTrue("the store has no schema yet: the version check passes" in result.err && "REFUSED" !in result.err, result.err)
    }

    @Test
    fun `restore --yes checks the dump twice, in a scratch database too, then restores it in one transaction, and prints the counts`() {
        val name = dump("anubis", old.first()).name
        val result = store("restore", name, "--yes")
        assertEquals(0, result.code, result.err)
        assertEquals("store: restored $name into anubis (project anubis): Flyway version 6, 12 runs, 34 results\n", result.out)

        val steps = runs().map { it.args }
        val verbs = steps.map { step ->
            when {
                "sh" in step -> "exists"
                "--list" in step -> "list"
                "--exit-on-error" in step -> "scratch restore"
                "--clean" in step -> "restore"
                else -> (step.last { it.isNotEmpty() }.let { sql -> sql.substringBefore(' ') })
            }
        }
        assertEquals(
            listOf("exists", "list", "CREATE", "scratch restore", "SELECT", "DROP", "SELECT", "SELECT", "restore", "SELECT"),
            verbs,
            "exists, --list, scratch (create, restore, read, drop), the store's schema and version, restore, counts",
        )
        assertEquals(listOf("--list", "/backups/$name"), steps[1].takeLast(2))
        assertTrue("anubis_backups:/backups:ro" in steps[1])
        assertEquals(
            listOf(
                "--clean", "--if-exists", "--single-transaction", "--no-acl", "-h", "anubis-store", "-U", "anubis", "-d", "anubis",
                "/backups/$name",
            ),
            steps[8].takeLast(11),
        )
        assertEquals(0, calls().count { it.passwords != 0 })
    }

    @Test
    fun `restore --yes refuses a dump of another Flyway version, naming both and the release, and restores nothing`() {
        val name = dump("anubis", old.first()).name
        val result = store("restore", name, "--yes", extra = mapOf("STUB_FACTS" to "5|3|9"))
        assertEquals(1, result.code)
        assertEquals(
            "store: restore refused: $name holds Flyway version 5 but the store is at 6: only a dump of the store's own version " +
                "restores cleanly (the release that wrote version 5 is Anubis 0.26.0, before its V6; the store's is 0.26.0): " +
                "take a new backup, or restore with that release\n",
            result.err,
        )
        assertTrue(runs().none { it.args.contains("--clean") }, "nothing was restored")
        assertTrue(scratchDropped(), "the scratch database is dropped on the refusal too")

        // A newer dump is just as foreign to an older store.
        val newer = store("restore", name, "--yes", extra = mapOf("STUB_FACTS" to "9|1|1", "STUB_FACTS_STORE" to "4|2|2"))
        assertEquals(1, newer.code)
        assertTrue(
            "holds Flyway version 9 but the store is at 4" in newer.err && "a release that has migration V9" in newer.err &&
                "the store's is 0.22.0" in newer.err,
            newer.err,
        )
    }

    @Test
    fun `restore fails closed, so a store whose schema query fails is never treated as fresh, in the dry run too`() {
        val name = dump("anubis", old.first()).name
        listOf(
            mapOf("STUB_STORE_QUERY_FAIL" to "1") to "could not tell whether the store has a schema (its answer failed)",
            mapOf("STUB_STORE_FACTS_FAIL" to "1") to "could not read the store's Flyway version (its answer failed)",
        ).forEach { (failure, line) ->
            listOf(arrayOf("restore", name, "--yes"), arrayOf("restore", name)).forEach { args ->
                Files.deleteIfExists(callsFile)
                val result = store(*args, extra = failure + ("STUB_FACTS" to "5|3|9"))
                assertEquals(1, result.code, "${args.toList()} $failure: ${result.err}")
                // psql's own complaint comes first, the script's one line last.
                assertTrue(result.err.endsWith("store: restore refused: $line: nothing was changed\n"), result.err)
                assertEquals("", result.out)
                assertTrue(runs().none { it.args.contains("--clean") }, "the store's own database was never restored into")
                assertTrue(scratchDropped(), "the scratch database is dropped on the refusal")
            }
        }
    }

    @Test
    fun `restore treats a store as fresh only when the server positively says it has no Flyway table`() {
        val name = dump("anubis", old.first()).name
        val fresh = store("restore", name, "--yes", extra = mapOf("STUB_STORE_NO_SCHEMA" to "1", "STUB_FACTS" to "5|3|9"))
        assertEquals(0, fresh.code, fresh.err)
        val queries = runs().mapNotNull { step -> step.args.takeIf { "psql" in it }?.last() }
        assertTrue(queries.any { it == "SELECT to_regclass('public.flyway_schema_history') IS NULL" }, queries.toString())
        // A populated store (the server says there is a table) is compared, not waved through.
        Files.deleteIfExists(callsFile)
        val populated = store("restore", name, "--yes", extra = mapOf("STUB_FACTS" to "5|3|9"))
        assertEquals(1, populated.code)
        assertTrue("holds Flyway version 5 but the store is at 6" in populated.err, populated.err)
    }

    @Test
    fun `restore --yes into a store with no schema yet takes a dump of any version`() {
        val name = dump("anubis", old.first()).name
        val result = store("restore", name, "--yes", extra = mapOf("STUB_STORE_NO_SCHEMA" to "1", "STUB_FACTS" to "5|3|9"))
        // The store has no schema to read, so the counts after cannot be read either: the restore itself ran.
        assertTrue(runs().any { it.args.contains("--clean") }, "the restore ran: ${result.err}")
    }

    @Test
    fun `restore --yes refuses while another container runs on the store's network, and stops and starts nothing itself`() {
        val name = dump("anubis", old.first()).name
        val busy = "store123 anubis-postgres-1\nrun456 anubis-schedule-anubis-runner-1\napp789 anubis-app-app-1\n"
        val result = store("restore", name, "--yes", extra = mapOf("STUB_NETWORK_CONTAINERS" to busy))
        assertEquals(1, result.code)
        assertEquals(
            "store: restore refused: these containers run on anubis_default: anubis-schedule-anubis-runner-1 anubis-app-app-1. " +
                "Stop them (scripts/schedule.sh down, scripts/app.sh down), restore, then start them again\n",
            result.err,
        )
        assertTrue(
            runs().none { it.args.contains("--clean") || it.args.contains("--exit-on-error") },
            "nothing was restored, not even into a scratch database",
        )
        // A restarting container counts too: the lookup of what runs on the network has no status filter.
        val lookups = calls().filter { it.args.first() == "ps" && it.args.any { arg -> arg == "network=anubis_default" } }
        assertTrue(lookups.isNotEmpty() && lookups.none { call -> call.args.any { it.startsWith("status=") } }, lookups.toString())
        // The flag order does not matter, and the refusal is the same.
        assertEquals(1, store("restore", "--yes", name, extra = mapOf("STUB_NETWORK_CONTAINERS" to busy)).code)
        assertTrue(
            calls().none { it.args.first() in setOf("stop", "start", "kill", "rm", "restart", "pause") },
            "the script never stops, starts or removes a container",
        )
    }

    @Test
    fun `restore --yes refuses a dump pg_restore cannot read, before it touches the database`() {
        val name = dump("anubis", old.first()).name
        val result = store("restore", name, "--yes", extra = mapOf("STUB_LIST_EXIT" to "1"))
        assertEquals(1, result.code)
        assertEquals("store: $name is not a readable dump: nothing was changed\n", result.err)
        assertTrue(runs().none { it.args.contains("--clean") }, "the restore never ran")
    }

    @Test
    fun `a restore that fails halfway fails the command, and prints no counts`() {
        val name = dump("anubis", old.first()).name
        val result = store("restore", name, "--yes", extra = mapOf("STUB_RESTORE_EXIT" to "1"))
        assertEquals(1, result.code)
        assertFalse("restored" in result.out, result.out)
    }

    @Test
    fun `verify restores into a scratch database, prints what it holds, and drops it again`() {
        val name = dump("anubis", old.first()).name
        val result = store("verify", name)
        assertEquals(0, result.code, result.err)
        val scratch = Regex("""it restored into (verify_\d{14}_\d+) \(dropped again\): Flyway version 6, 12 runs, 34 results""")
            .find(result.out)?.groupValues?.get(1) ?: error(result.out)
        assertTrue(result.out.startsWith("store: verified $name: "), result.out)

        val steps = runs().map { it.args }
        val statements = steps.mapNotNull { step -> step.takeIf { "psql" in it }?.last() }
        assertEquals(
            listOf("CREATE DATABASE $scratch", "SELECT", "DROP DATABASE IF EXISTS $scratch WITH (FORCE)"),
            statements.map { if (it.startsWith("SELECT")) "SELECT" else it },
        )
        val restore = steps.single { "--exit-on-error" in it }
        assertEquals(
            listOf("--exit-on-error", "--no-acl", "-h", "anubis-store", "-U", "anubis", "-d", scratch, "/backups/$name"),
            restore.takeLast(9),
        )
        assertTrue("--clean" !in restore, "verify never cleans: it restores into a database of its own")
        assertTrue(
            steps.none { step -> "-d" in step && step[step.indexOf("-d") + 1] == "anubis" && "pg_restore" in step },
            "never into the store's own database",
        )
    }

    @Test
    fun `verify drops the scratch database even when the restore fails, and fails`() {
        val name = dump("anubis", old.first()).name
        val result = store("verify", name, extra = mapOf("STUB_RESTORE_EXIT" to "1"))
        assertEquals(1, result.code)
        val statements = runs().mapNotNull { step -> step.args.takeIf { "psql" in it }?.last() }
        assertTrue(statements.last().startsWith("DROP DATABASE IF EXISTS verify_"), statements.toString())
        assertFalse("verified" in result.out, result.out)
    }

    @Test
    fun `verify says so when the scratch database cannot be dropped, and a dump that is unreadable never creates one`() {
        val name = dump("anubis", old.first()).name
        val stuck = store("verify", name, extra = mapOf("STUB_PSQL_FAIL_ON" to "DROP DATABASE"))
        assertEquals(0, stuck.code)
        assertTrue("could not drop the scratch database verify_" in stuck.err, stuck.err)

        Files.deleteIfExists(callsFile)
        val unreadable = store("verify", name, extra = mapOf("STUB_LIST_EXIT" to "1"))
        assertEquals(1, unreadable.code)
        assertTrue(runs().none { it.args.contains("psql") }, "no scratch database for a dump that cannot be listed")
    }

    @Test
    fun `a scratch database that CREATE did not make is never dropped, and its name carries the process id`() {
        val name = dump("anubis", old.first()).name
        val failed = store("verify", name, extra = mapOf("STUB_PSQL_FAIL_ON" to "CREATE DATABASE"))
        assertEquals(1, failed.code)
        val statements = runs().mapNotNull { step -> step.args.takeIf { "psql" in it }?.last() }
        assertEquals(1, statements.size, "only the CREATE ran: $statements")
        assertTrue(statements.single().matches(Regex("""CREATE DATABASE verify_\d{14}_\d+""")), statements.toString())
    }

    @Test
    fun `every migration has its release in the script, so a new one cannot be forgotten`() {
        val script = File(repo, "scripts/store.sh").readText().substringAfter("release_of() {").substringBefore("\n}\n")
        val versions = File(repo, "core/src/main/resources/db/migration").listFiles()!!
            .map { Regex("""^V(\d+)__""").find(it.name)!!.groupValues[1].toInt() }.sorted()
        assertEquals((1..versions.max()).toList(), versions)
        versions.forEach {
            assertTrue(Regex("""^\s+$it\) echo """", RegexOption.MULTILINE).containsMatchIn(script), "release_of knows V$it")
        }
    }

    @Test
    fun `a throwaway project has its own network, volume and dumps`() {
        val project = "anubis-care-check"
        dump(project, old.first())
        val result = store("backups", extra = mapOf("ANUBIS_STORE_PROJECT" to project))
        assertEquals(0, result.code, result.err)
        assertTrue(result.out.startsWith("$project-${old.first()}.dump"), result.out)
        val run = runs().single().args
        assertTrue("${project}_backups:/backups:ro" in run, run.toString())
        // The real project's name never appears among what the throwaway's container is given.
        assertFalse(run.any { it == "anubis_default" || it.startsWith("anubis_backups") })
        // The network of a command that needs the store is the throwaway's own.
        Files.deleteIfExists(callsFile)
        val name = dump(project, old.first()).name
        store("restore", name, extra = mapOf("ANUBIS_STORE_PROJECT" to project))
        assertTrue(runs().all { call -> call.args.windowed(2).any { it == listOf("--network", "${project}_default") } }, runs().toString())
    }

    @Test
    fun `no subcommand ever removes a volume, a container or an image`() {
        val name = dump("anubis", old.first()).name
        store("backup")
        store("backups")
        store("verify", name)
        store("restore", name)
        store("restore", name, "--yes")
        store("down")
        calls().forEach { call ->
            assertFalse(call.args.first() in setOf("rm", "rmi", "kill", "stop", "prune"), call.line())
            assertFalse(call.args.take(2) in listOf(listOf("volume", "rm"), listOf("volume", "prune")), call.line())
            assertFalse(call.args.contains("-v") && call.args.first() == "compose", call.line())
            assertFalse(call.args.contains("--volumes"), call.line())
        }
        assertTrue(volume.isDirectory())
    }

    @Test
    fun `the script's password is the compose file's committed literal`() {
        val literal = Regex("""POSTGRES_PASSWORD: (\S+)""").find(File(repo, "ops/postgres/compose.yaml").readText())!!.groupValues[1]
        val script = File(repo, "scripts/store.sh").readText()
        assertEquals("store_password=$literal", Regex("""^store_password=\S+$""", RegexOption.MULTILINE).find(script)!!.value)
    }
}
