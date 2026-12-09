package ch.nokillswit.anubis.cli

import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/**
 * `scripts/schedule.sh baseline list|accept` (DESIGN.md Q15), over the stub `docker` of [ScheduleScriptBase]: the one-off container
 * that re-accepts a ratchet's baseline, on the store's network only, with no key, no token and no Toadie.
 */
class ScheduleBaselineScriptTest : ScheduleScriptBase() {
    private val storeUrl = "ANUBIS_STORE_URL=jdbc:postgresql://anubis-store:5432/anubis"

    /** The `docker run` arguments of a baseline command in the store project [storeProject]'s network, up to the image. */
    private fun oneOff(storeProject: String = "anubis") = listOf(
        "run", "--rm", "--network", "${storeProject}_default", "--read-only", "--tmpfs", "/tmp:size=128m", "--cap-drop", "ALL",
        "--security-opt", "no-new-privileges:true", "--memory", "1g", "--pids-limit", "256", "--dns-search", ".",
        "--dns-option", "ndots:0", "--env", storeUrl, "--entrypoint", "/app/bin/anubis", "stub-runner-image",
    )

    @Test
    fun `baseline runs the CLI in a one-off container of the runner's image, on the store's network only, with its arguments intact`() {
        val reason = "a \"quoted\" reason; \$(touch pwned) \$HOME  and  spaces"
        val result = schedule("baseline", "accept", "--repo", "https://github.com/acme/widgets", "--value", "8", "--reason", reason)
        assertEquals(0, result.code, result.err)
        assertEquals("stub build output\n", result.err, "the image's build output goes to stderr")
        val command = listOf("baseline", "accept", "--repo", "https://github.com/acme/widgets", "--value", "8", "--reason", reason)
        assertEquals("stub run: ${(oneOff() + command).joinToString(" ")}\n", result.out)

        val c = calls()
        assertEquals(listOf("ps", "network", "compose", "compose", "run"), c.map { it.first }, c.map { it.line() }.toString())
        assertEquals(listOf("network", "inspect", "anubis_default"), c[1].args)
        val compose = listOf("compose", "-p", "anubis-schedule", "-f", "$repo/ops/schedule/compose.yaml")
        assertEquals(compose + listOf("build", "anubis-runner"), c[2].args)
        assertEquals(compose + listOf("config", "--images"), c[3].args)
        assertEquals(oneOff() + command, c[4].args)
        assertFalse(File(repo, "pwned").exists() || File("pwned").exists())
        // No Toadie network, no mount, no key, no token, no published port among what the container is given.
        val given = c[4].line()
        listOf("toadie", "secrets", "--volume", "-v ", "--mount", "--publish", "-p ", "github.token", "report.key", "--user").forEach {
            assertFalse(it in given, "the one-off container is given $it: $given")
        }
        assertEquals(emptyList(), composeCalls().filter { it.composeVerb() in setOf("up", "run", "exec") })
    }

    @Test
    fun `store-prune runs the CLI's store prune in the same one-off container, with its arguments intact`() {
        val result = schedule("store-prune", "--older-than", "60", "--yes")
        assertEquals(0, result.code, result.err)
        assertEquals("stub run: ${(oneOff() + listOf("store", "prune", "--older-than", "60", "--yes")).joinToString(" ")}\n", result.out)
        val c = calls()
        assertEquals(listOf("ps", "network", "compose", "compose", "run"), c.map { it.first })
        assertEquals(listOf("store", "prune", "--older-than", "60", "--yes"), c.last().args.takeLast(5))
        assertEquals(emptyList(), composeCalls().filter { it.composeVerb() in setOf("up", "run", "exec") })

        // Under the fuse like baseline: a throwaway project never prunes the real store.
        Files.deleteIfExists(callsFile)
        assertRefused(
            schedule("store-prune", "--older-than", "60", extra = throwaway() - "ANUBIS_STORE_PROJECT"),
            "$project may not use the real store (project anubis): $onlyDefault",
        )
        assertEquals(emptyList(), calls(), "the fuse trips before any docker call")
        assertEquals(1, schedule("store-prune", "--older-than", "60", extra = mapOf("STUB_STORE" to "")).code)
    }

    @Test
    fun `baseline needs neither the key nor the token, nor the runner, and its exit code is the command's`() {
        Files.delete(key)
        Files.delete(token)
        listOf("0", "1", "2", "3").forEach { exit ->
            Files.deleteIfExists(callsFile)
            val result = schedule("baseline", "list", extra = mapOf("STUB_RUN_EXIT" to exit, "STUB_RUNNING" to "0"))
            assertEquals(exit.toInt(), result.code, result.err)
            assertEquals("stub run: ${(oneOff() + "baseline" + "list").joinToString(" ")}\n", result.out)
        }
    }

    @Test
    fun `baseline in a throwaway project uses that project's store, and never the real one or Toadie's network`() {
        val throwaway = throwaway()
        val result = schedule("baseline", "list", extra = throwaway)
        assertEquals(0, result.code, result.err)
        val c = calls()
        assertEquals(listOf("network", "inspect", "anubis-check_default"), c[1].args)
        assertEquals(listOf("compose", "-p", "anubis-check-schedule"), c[2].args.take(3))
        assertEquals("anubis-check", c[2].env.getValue("ANUBIS_STORE_PROJECT"))
        assertEquals(oneOff("anubis-check") + listOf("baseline", "list"), c.last().args)

        Files.deleteIfExists(callsFile)
        assertRefused(
            schedule("baseline", "list", extra = throwaway - "ANUBIS_STORE_PROJECT"),
            "$project may not use the real store (project anubis): $onlyDefault",
        )
        assertRefused(
            schedule("baseline", "list", extra = throwaway + ("ANUBIS_STORE_PROJECT" to "toadie")),
            "$project may not take Toadie's network toadie_default as its store's (store project toadie): $onlyDefault",
        )
        assertEquals(emptyList(), calls(), "the fuse trips before any docker call")
    }

    @Test
    fun `baseline stops, saying why, with no store or network, an image that is not built or named, or no docker`() {
        assertRefused(
            schedule("baseline", "list", extra = mapOf("STUB_STORE" to "")),
            "the store is not running (project anubis): scripts/store.sh up",
        )
        assertEquals(listOf("ps"), calls().map { it.first })

        Files.delete(callsFile)
        assertRefused(
            schedule("baseline", "list", extra = mapOf("STUB_NETWORK_EXIT" to "1")),
            "the store's network anubis_default does not exist: scripts/store.sh up",
        )
        assertEquals(listOf("ps", "network"), calls().map { it.first })

        Files.delete(callsFile)
        val unbuilt = schedule("baseline", "list", extra = mapOf("STUB_BUILD_EXIT" to "1"))
        assertEquals(1, unbuilt.code)
        assertEquals(listOf("ps", "network", "compose"), calls().map { it.first }, "nothing runs on an image that did not build")

        Files.delete(callsFile)
        val unnamed = schedule("baseline", "list", extra = mapOf("STUB_IMAGE" to ""))
        assertEquals(1, unnamed.code)
        assertEquals("stub build output\nschedule: could not tell the runner's image (project anubis-schedule)\n", unnamed.err)
        assertEquals(listOf("ps", "network", "compose", "compose"), calls().map { it.first })

        val bare = Files.createDirectories(tmp.resolve("bare-bin"))
        listOf("id", "dirname", "basename", "ls").forEach { tool ->
            val real = listOf("/usr/bin", "/bin").map { Path.of("$it/$tool") }.first { it.exists() }
            Files.createSymbolicLink(bare.resolve(tool), real)
        }
        assertRefused(schedule("baseline", "list", path = bare.toString()), "docker is not on the PATH")
    }
}
