package ch.nokillswit.anubis

import ch.nokillswit.anubis.checks.InvalidWorkflow
import ch.nokillswit.anubis.checks.TimeOut
import ch.nokillswit.anubis.checks.WorkflowJob
import ch.nokillswit.anubis.checks.WorkflowJobs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WorkflowJobsTest {
    private val ci = ".github/workflows/ci.yml"

    private fun parse(text: String, files: Map<String, String> = emptyMap()) = WorkflowJobs.parse(ci, text.trimIndent(), files::get)

    private fun refusal(text: String): String? = assertFailsWith<InvalidWorkflow> { parse(text) }.reason

    @Test
    fun `a job is named by its name, else its id, and has its timeout-minutes`() {
        val jobs = parse(
            """
            name: ci
            on: [push]
            jobs:
              backend:
                name: Backend
                runs-on: ubuntu-latest
                timeout-minutes: 20
              lint:
                timeout-minutes: 2.5
              plain:
                name: ""
                runs-on: ubuntu-latest
              nameless:
                name:
            """,
        )
        assertEquals(ci, jobs.path)
        assertEquals(
            listOf(
                WorkflowJob("Backend", TimeOut.Minutes(20.0), false, ci, 4),
                WorkflowJob("lint", TimeOut.Minutes(2.5), false, ci, 8),
                WorkflowJob("plain", TimeOut.Missing, false, ci, 10),
                WorkflowJob("nameless", TimeOut.Missing, false, ci, 13),
            ),
            jobs.jobs,
        )
    }

    @Test
    fun `a timeout that is an expression or not a positive number is unknown, never a guess`() {
        val unknown = TimeOut.Unknown("timeout-minutes is not a positive number")
        val jobs = parse(
            """
            jobs:
              expr:
                timeout-minutes: ${'$'}{{ inputs.minutes }}
              zero:
                timeout-minutes: 0
              negative:
                timeout-minutes: -5
              infinite:
                timeout-minutes: 1e999
              list:
                timeout-minutes: [1]
            """,
        )
        assertEquals(List(5) { unknown }, jobs.jobs.map { it.timeout })
    }

    @Test
    fun `a job that calls a local reusable workflow is named caller slash callee, with the callee's timeout`() {
        val callee = """
            on: workflow_call
            jobs:
              e2e:
                timeout-minutes: 30
              Named:
                name: Journeys
                timeout-minutes: 45
        """.trimIndent()
        val jobs = parse(
            """
            jobs:
              e2e:
                name: Browser journeys
                uses: ./.github/workflows/e2e.yml
              build:
                runs-on: ubuntu-latest
                timeout-minutes: 10
            """,
            mapOf(".github/workflows/e2e.yml" to callee),
        )
        val called = ".github/workflows/e2e.yml"
        assertEquals(
            listOf(
                WorkflowJob("Browser journeys / e2e", TimeOut.Minutes(30.0), false, called, 3),
                WorkflowJob("Browser journeys / Journeys", TimeOut.Minutes(45.0), false, called, 5),
                WorkflowJob("build", TimeOut.Minutes(10.0), false, ci, 5),
            ),
            jobs.jobs,
        )
        assertEquals(30.0 to called, jobs.find("Browser journeys / e2e")?.let { (it.timeout as TimeOut.Minutes).value to it.path })
        assertNull(jobs.find("e2e"))
    }

    /** A workflow of [count] jobs that each call the workflow at [callee]. */
    private fun callers(count: Int, callee: String = ".github/workflows/shared.yml") =
        "jobs:\n" + (1..count).joinToString("") { "  c$it:\n    uses: ./$callee\n" }

    private fun jobsOf(count: Int) = "on: workflow_call\njobs:\n" + (1..count).joinToString("") { "  j$it:\n    timeout-minutes: $it\n" }

    @Test
    fun `a reusable workflow is read once however many jobs call it, and over 2,000 jobs in all is refused`() {
        val shared = ".github/workflows/shared.yml"
        val reads = mutableListOf<String>()
        val files = mapOf(shared to jobsOf(3))
        val reader = WorkflowJobs.reader { path -> files[path].also { reads += path } }
        // 665 callers of 3 jobs are 1,995 and the 3 of the callee itself: 1,998, within the 2,000.
        val within = reader.parse(ci, callers(665))
        assertEquals(1_995, within.jobs.size)
        assertEquals(listOf(shared), reads)
        assertEquals("c665 / j3", within.jobs.last().name)
        assertEquals(3.0, (within.jobs.last().timeout as TimeOut.Minutes).value)
        // The reader keeps count across the workflows of a run: the next one passes the 2,000 on its first jobs, and the callee is
        // not read again.
        val e2e = ".github/workflows/e2e.yml"
        val over = assertFailsWith<InvalidWorkflow> { reader.parse(e2e, callers(2)) }
        assertEquals("$e2e would have more than 2000 jobs, counting those of the reusable workflows it calls", over.reason)
        assertEquals(listOf(shared), reads)
        // One workflow of its own: 667 callers are 2,001 and the callee's 3.
        assertEquals(
            "$ci would have more than 2000 jobs, counting those of the reusable workflows it calls",
            assertFailsWith<InvalidWorkflow> { parse(callers(667), files) }.reason,
        )
        // A file that is not in the repo is asked for once, and its callers are unknown jobs, each one counted.
        val missing = mutableListOf<String>()
        val unknown = WorkflowJobs.reader { path -> null.also { missing += path } }.parse(ci, callers(500))
        assertEquals(500, unknown.jobs.size)
        assertEquals(listOf(shared), missing)
    }

    @Test(timeout = 60_000)
    fun `the fan-out of reusable workflows is refused with a constant reason, however wide, having built next to nothing`() {
        // 999 callers (the most a map holds) of a callee of 999 jobs: a million jobs were built before this was bounded.
        val callee = mapOf(".github/workflows/shared.yml" to jobsOf(999))
        val (failure, cost) = YamlShapes.measured { assertFailsWith<InvalidWorkflow> { parse(callers(999), callee) } }
        assertEquals("$ci would have more than 2000 jobs, counting those of the reusable workflows it calls", failure.reason)
        assertTrue(cost.megabytes < 64 && cost.millis < 20_000, "${cost.megabytes} MB in ${cost.millis} ms")
        // The thousands of jobs that the YAML guard refuses already, before any workflow is called.
        assertEquals(
            "$ci cannot be read (it has a map of more than 1000 entries)",
            assertFailsWith<InvalidWorkflow> { parse(callers(5_000), callee) }.reason,
        )
        assertEquals(
            ".github/workflows/shared.yml cannot be read (it has a map of more than 1000 entries)",
            assertFailsWith<InvalidWorkflow> { parse(callers(2), mapOf(".github/workflows/shared.yml" to jobsOf(1_500))) }.reason,
        )
    }

    @Test
    fun `a reusable workflow that cannot be followed makes the jobs it names unknown`() {
        val jobs = parse(
            """
            jobs:
              remote:
                uses: acme/shared/.github/workflows/build.yml@v1
              missing:
                name: Gone
                uses: ./.github/workflows/gone.yml
              chain:
                uses: ./.github/workflows/outer.yml
            """,
            mapOf(".github/workflows/outer.yml" to "jobs:\n  inner:\n    uses: ./.github/workflows/inner.yml\n"),
        )
        val other = "acme/shared/.github/workflows/build.yml@v1"
        assertEquals(
            listOf(
                "remote / \${{ any }}" to TimeOut.Unknown("the reusable workflow $other is not in this repo"),
                "Gone / \${{ any }}" to TimeOut.Unknown("the reusable workflow .github/workflows/gone.yml is not in the repo"),
                "chain / inner / \${{ any }}" to TimeOut.Unknown("a reusable workflow that calls another one is not followed"),
            ),
            jobs.jobs.map { it.name to it.timeout },
        )
        assertEquals("chain", jobs.find("chain / inner / anything")?.name?.substringBefore(" / "))
        assertEquals("remote", jobs.find("remote / build")?.name?.substringBefore(" / "))
    }

    @Test
    fun `a matrix job's legs, and a name with an expression, map to the job's own declaration`() {
        val jobs = parse(
            """
            jobs:
              test:
                timeout-minutes: 12
                strategy:
                  matrix:
                    os: [ubuntu, macos]
              named:
                name: Build on ${'$'}{{ matrix.os }}
                timeout-minutes: 7
                strategy:
                  matrix: ${'$'}{{ fromJSON(needs.plan.outputs.matrix) }}
              literal:
                name: Docs
                timeout-minutes: 3
                strategy:
                  fail-fast: false
              exact:
                timeout-minutes: 9
            """,
        )
        assertEquals(listOf(true, true, false, false), jobs.jobs.map { it.matrix })
        assertEquals(12.0, (jobs.find("test (ubuntu)")?.timeout as TimeOut.Minutes).value)
        assertEquals(12.0, (jobs.find("test (ubuntu, 21)")?.timeout as TimeOut.Minutes).value)
        assertEquals(12.0, (jobs.find("test")?.timeout as TimeOut.Minutes).value)
        assertEquals(7.0, (jobs.find("Build on macos")?.timeout as TimeOut.Minutes).value)
        assertEquals(7.0, (jobs.find("Build on macos (extra)")?.timeout as TimeOut.Minutes).value)
        assertEquals(3.0, (jobs.find("Docs")?.timeout as TimeOut.Minutes).value)
        assertEquals(9.0, (jobs.find("exact")?.timeout as TimeOut.Minutes).value)
        assertNull(jobs.find("Docs (a)"))
        assertNull(jobs.find("test (ubuntu"))
        assertNull(jobs.find("Build on "))
        assertNull(jobs.find("unknown"))
    }

    @Test
    fun `an exact name wins over a template that also matches it`() {
        val jobs = parse(
            """
            jobs:
              wide:
                name: ${'$'}{{ inputs.name }}
                timeout-minutes: 99
              narrow:
                name: server
                timeout-minutes: 5
            """,
        )
        assertEquals(5.0, (jobs.find("server")?.timeout as TimeOut.Minutes).value)
    }

    @Test
    fun `a template made only of expressions is never a fallback match, one with literal text is`() {
        val jobs = parse(
            """
            jobs:
              wide:
                name: ${'$'}{{ inputs.name }}
                timeout-minutes: 99
              legs:
                name: ${'$'}{{ matrix.os }}
                timeout-minutes: 98
                strategy:
                  matrix:
                    os: [a]
              spaced:
                name: ${'$'}{{ a }} ${'$'}{{ b }}
                timeout-minutes: 97
              narrow:
                name: server
                timeout-minutes: 5
              partial:
                name: Build ${'$'}{{ inputs.name }}
                timeout-minutes: 7
            """,
        )
        assertEquals(listOf(false, false, false, true, true), jobs.jobs.map { it.literal })
        assertNull(jobs.find("web"))
        assertNull(jobs.find("ubuntu"))
        assertNull(jobs.find("a b"))
        assertEquals(5.0, (jobs.find("server")?.timeout as TimeOut.Minutes).value)
        assertEquals(7.0, (jobs.find("Build web")?.timeout as TimeOut.Minutes).value)
    }

    @Test
    fun `an anchor and its alias resolve to the same time-out`() {
        val jobs = parse(
            """
            jobs:
              first:
                timeout-minutes: &t 9
              second:
                timeout-minutes: *t
              third:
                timeout-minutes: &expr ${'$'}{{ inputs.minutes }}
              fourth:
                timeout-minutes: *expr
            """,
        )
        val unknown = TimeOut.Unknown("timeout-minutes is not a positive number")
        assertEquals(listOf(TimeOut.Minutes(9.0), TimeOut.Minutes(9.0), unknown, unknown), jobs.jobs.map { it.timeout })
    }

    @Test
    fun `a job that merges another mapping has an unknown time-out unless it sets one itself, never a missing one`() {
        val merged = TimeOut.Unknown("a merge key (<<) may bring in timeout-minutes, which is not followed")
        val jobs = parse(
            """
            defaults: &defaults
              runs-on: ubuntu-latest
            limits: &limits
              timeout-minutes: 5
            jobs:
              plain:
                <<: *defaults
              bringing:
                <<: *limits
              own:
                <<: *limits
                timeout-minutes: 12
              own-with-defaults:
                <<: *defaults
                timeout-minutes: 3
              none:
                runs-on: ubuntu-latest
            """,
        )
        assertEquals(
            listOf(merged, merged, TimeOut.Minutes(12.0), TimeOut.Minutes(3.0), TimeOut.Missing),
            jobs.jobs.map { it.timeout },
        )
    }

    @Test
    fun `a workflow that is not valid YAML or has no jobs is refused with the reason`() {
        assertEquals("$ci is not valid YAML", refusal("jobs: [unclosed"))
        assertEquals("$ci is not valid YAML", refusal(""))
        assertEquals("$ci is not valid YAML", refusal("a: b\na: c"))
        assertEquals("$ci is not valid YAML", refusal("jobs: {a: 1}\n\u0000"))
        assertEquals("$ci has no jobs", refusal("on: push"))
        assertEquals("$ci has no jobs", refusal("just text"))
        assertEquals("$ci has no jobs", refusal("jobs: []"))
        // The job's id is the repo's text: the reason does not hold it.
        assertEquals("$ci: a job is not a mapping", refusal("jobs:\n  build: nope"))
        assertEquals("$ci: a job is not a mapping", refusal("jobs:\n  \"b\\u001build\": nope"))
        assertEquals(emptyList(), parse("jobs: {}").jobs)
    }

    @Test
    fun `a directive, a tag, merge keys that cost too much or over 32 levels is refused, and what a real workflow holds is not`() {
        val jobs = "jobs:\n  build:\n    timeout-minutes: 9\n"
        val refusals = mapOf(
            "%TAG !e! tag:x,\n---\n$jobs" to "it has a YAML directive (%TAG or %YAML)",
            "$jobs    x: !secret value\n" to "it has an explicit YAML tag",
            jobs + "    x: &m {" + (0 until 1_001).joinToString(",") { "k$it" } + "}\n    y:\n      <<: *m\n" to
                "it has a map of more than 1000 entries",
            "$jobs    x: " + "[".repeat(40) + "]".repeat(40) + "\n" to "it is nested more than 32 levels deep",
        )
        refusals.forEach { (text, reason) -> assertEquals("$ci cannot be read ($reason)", refusal(text), text.take(30)) }
        // The aliases are kaml's own 100: 30 anchors and aliases are read, which `actions-update-gap` would refuse.
        val aliased = "x: &a 1\n" + jobs + (1..29).joinToString("") { "    y$it: *a\n" }
        assertEquals(9.0, (parse(aliased).jobs.single().timeout as TimeOut.Minutes).value)
        val over = "x: &a 1\n" + jobs + (1..101).joinToString("") { "    y$it: *a\n" }
        assertEquals("$ci is not valid YAML", refusal(over))
        // A merge key is read as before; a shell script in a block scalar holds what the guard counts elsewhere.
        val script = jobs + "    steps:\n      - run: |\n          ! grep '&x' f && echo *.txt <<EOF\n" +
            "          %TAG !x [[[ [[[\n          EOF\n"
        assertEquals(9.0, (parse(script).jobs.single().timeout as TimeOut.Minutes).value)
    }

    private val tail = "jobs:\n  build:\n    timeout-minutes: 9\n"

    @Test(timeout = 60_000)
    fun `the reviewer's shapes are refused before kaml copies anything, up to 4 MiB, and the worst a workflow may be is read`() {
        val refused = mapOf(
            "19 aliases of 1,200 items 14 deep" to YamlShapes.deepAliased(1_200),
            "the same behind glued comments" to YamlShapes.hiddenAliases(15_000),
            "19 aliases of a list of 100,000 items 14 deep" to YamlShapes.deepAliased(100_000),
            "19 merges of a map of 53 keys in one list" to YamlShapes.mergedList(53),
            "the same behind glued comments" to YamlShapes.hiddenMerges(53),
            "a map of 100,000 colliding keys" to YamlShapes.collidingMap("c", 100_000, 1),
            "101 copies of 1,000 colliding keys" to YamlShapes.collidingMap("c", 1_000, 1, "m") + "d: [" + "*m, ".repeat(99) + "*m]\n",
            "closers the parser never sees" to YamlShapes.unseenClosers(3, 1_000),
        )
        refused.forEach { (label, shape) ->
            val (reason, cost) = YamlShapes.measured { refusal(shape + tail) }
            assertTrue(reason.orEmpty().startsWith("$ci cannot be read ("), "$label: $reason")
            // The pass reads the events up to the budget (a few hundred thousand nodes) and keeps none: its allocation is garbage. What
            // it allocates is the bound; the time is only a backstop, for a machine's speed is not what the guard promises.
            assertTrue(cost.megabytes < 512 && cost.millis < 20_000, "$label took ${cost.millis} ms and ${cost.megabytes} MB")
        }
        val read = mapOf(
            "19 aliases of 400 items 14 deep" to YamlShapes.deepAliased(400),
            "a list merged 19 times, 52 keys" to YamlShapes.mergedList(52),
            "99 copies of 998 colliding keys" to YamlShapes.collidingMap("c", 998, 1, "m") + "d: [" + "*m, ".repeat(97) + "*m]\n",
        )
        read.forEach { (label, shape) ->
            val (jobs, cost) = YamlShapes.measured { parse(shape + tail) }
            assertEquals(1, jobs.jobs.size, label)
            assertTrue(cost.megabytes < 256 && cost.millis < 20_000, "$label took ${cost.millis} ms and ${cost.megabytes} MB")
        }
    }
}
