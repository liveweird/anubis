package ch.nokillswit.anubis

import ch.nokillswit.anubis.checks.Target
import ch.nokillswit.anubis.checks.UnreadableManifest
import ch.nokillswit.anubis.checks.Use
import ch.nokillswit.anubis.checks.WorkflowUses
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The `uses:` of a workflow file, with the comments after them, and what each one points at. */
class WorkflowUsesTest {
    private val sha = "a".repeat(40)

    private fun uses(workflow: String): List<Use> = WorkflowUses.parse(".github/workflows/ci.yml", workflow.trimIndent())

    private fun action(value: String, comment: String? = null) = assertIs<Target.Action>(WorkflowUses.target(value, comment))

    private fun unplaced(value: String, comment: String? = null) = assertIs<Target.Unplaced>(WorkflowUses.target(value, comment)).reason

    @Test
    fun `every uses of a job and of a step is read with its line and the comment after it, and no other key is`() {
        val found = uses(
            """
            name: ci
            jobs:
              build:
                runs-on: ubuntu-latest
                steps:
                  - uses: actions/checkout@v6
                  - uses: actions/setup-java@$sha # v6.3.0 (pinned)
                  - uses: "actions/cache@v5" # quoted
                  - uses: 'actions/upload-artifact@v4'
                  - uses: ./.github/actions/local
                  - name: not a uses
                    run: |
                      uses: fake/in-a-script@v1
                    with:
                      uses: fake/in-with@v1
              call:
                uses: org/repo/.github/workflows/reuse.yml@v2 # v2.1.0
              empty:
                runs-on: ubuntu-latest
            """,
        )
        assertEquals(
            listOf(
                Use("actions/checkout@v6", null, ".github/workflows/ci.yml", 6),
                Use("actions/setup-java@$sha", "v6.3.0 (pinned)", ".github/workflows/ci.yml", 7),
                Use("actions/cache@v5", "quoted", ".github/workflows/ci.yml", 8),
                Use("actions/upload-artifact@v4", null, ".github/workflows/ci.yml", 9),
                Use("./.github/actions/local", null, ".github/workflows/ci.yml", 10),
                Use("org/repo/.github/workflows/reuse.yml@v2", "v2.1.0", ".github/workflows/ci.yml", 17),
            ),
            found,
        )
    }

    @Test
    fun `a value the raw line does not show as written has no comment, and a hash inside a value is no comment`() {
        val found = uses(
            """
            jobs:
              build:
                steps:
                  - uses: "actions/check\x6Fut@v6" # escaped
                  - uses: actions/checkout@v6#not-a-comment
                  - uses: >-
                      actions/cache@v5
            """,
        )
        assertEquals(listOf("actions/checkout@v6", "actions/checkout@v6#not-a-comment", "actions/cache@v5"), found.map { it.value })
        assertEquals(listOf(null, null, null), found.map { it.comment })
    }

    @Test(timeout = 30_000)
    fun `a file of fifty thousand uses is read in one pass, not once per use`() {
        val steps = (1..50_000).joinToString("") { "      - uses: actions/checkout@v6 # v6.0.$it\n" }
        val found = uses("jobs:\n  build:\n    steps:\n" + steps)
        assertEquals(50_000, found.size)
        assertEquals(4 to "v6.0.1", found.first().let { it.line to it.comment })
        assertEquals(50_003 to "v6.0.50000", found.last().let { it.line to it.comment })
    }

    @Test
    fun `a file with more than twenty anchors and aliases together is refused before it is parsed`() {
        val head = "x: &a 1\njobs:\n  build:\n    steps:\n"
        assertEquals(1, uses(head + (1..19).joinToString("") { "      - run: *a\n" } + "      - uses: actions/checkout@v6\n").size)
        val refused = assertFailsWith<UnreadableManifest> {
            uses(head + (1..20).joinToString("") { "      - run: *a\n" } + "      - uses: actions/checkout@v6\n")
        }
        assertEquals(".github/workflows/ci.yml cannot be read (it has more than 20 YAML anchors and aliases)", refused.reason)
    }

    @Test
    fun `a directive, a tag, costly merge keys or a deep nesting is refused before it is parsed, with no text of the file in the reason`() {
        val steps = "jobs:\n  build:\n    steps:\n      - uses: actions/checkout@v6\n"
        val refusals = mapOf(
            "%TAG !e! tag:x,\n---\n$steps" to "it has a YAML directive (%TAG or %YAML)",
            "%YAML 1.2\n---\n$steps" to "it has a YAML directive (%TAG or %YAML)",
            "x: !secret-tag value\n$steps" to "it has an explicit YAML tag",
            steps + "      - &m {" + (0 until 1_001).joinToString(",") { "k$it" } + "}\n      - { <<: *m }\n" to
                "it has a map of more than 1000 entries",
            "x: " + "[".repeat(40) + "]".repeat(40) + "\n$steps" to "it is nested more than 32 levels deep",
        )
        refusals.forEach { (text, reason) ->
            val refused = assertFailsWith<UnreadableManifest> { uses(text) }
            assertEquals(".github/workflows/ci.yml cannot be read ($reason)", refused.reason)
        }
        // What no real workflow has, a shell script in a block scalar has: none of it counts.
        val script = steps + "      - run: |\n          ! grep -q '&& *x' f; echo \"done!\" <<EOF\n" +
            "          %TAG [[[[ !x &a *b\n          EOF\n"
        assertEquals(1, uses(script).size)
    }

    @Test
    fun `whatever kaml or its engine throws is one reason with no text of the file in it`() {
        listOf("jobs:\n  a:\n    steps: [\"x\n\"]b\n", "jobs: {a: 1}\n\u0000", "# \u001b[2J\njobs: {}\n\u0007").forEach { text ->
            val refused = assertFailsWith<UnreadableManifest> { WorkflowUses.parse(".github/workflows/ci.yml", text) }
            assertEquals(".github/workflows/ci.yml is not valid YAML", refused.reason)
        }
    }

    @Test
    fun `a file that is not YAML, has no jobs or is not a mapping is refused with its path`() {
        listOf(
            "jobs: [a" to ".github/workflows/ci.yml is not valid YAML",
            "name: ci\n" to ".github/workflows/ci.yml has no jobs",
            "- a\n- b\n" to ".github/workflows/ci.yml has no jobs",
            "jobs: none\n" to ".github/workflows/ci.yml has no jobs",
        ).forEach { (text, reason) ->
            val refused = assertFailsWith<UnreadableManifest> { WorkflowUses.parse(".github/workflows/ci.yml", text) }
            assertEquals(reason, refused.reason)
        }
        assertEquals(emptyList(), uses("jobs:\n  a:\n    runs-on: x\n    steps: none\n  b: text\n"))
    }

    @Test
    fun `a major or a minor is the newest release that starts with it, three numbers are one release`() {
        val major = action("actions/checkout@v6")
        assertEquals(listOf("actions", "checkout"), listOf(major.owner, major.name))
        assertEquals(listOf("v6", "6", false), listOf(major.pin.label, major.pin.version.raw, major.pin.exact))
        assertEquals(false, action("actions/checkout@6.1").pin.exact)
        val exact = action("actions/checkout@v6.0.1")
        assertEquals(listOf("v6.0.1", "6.0.1", true), listOf(exact.pin.label, exact.pin.version.raw, exact.pin.exact))
        assertEquals(true, action("actions/checkout@v6.0.1.2").pin.exact)
        // The subdirectory of an action, and the file of a reusable workflow, are not part of the repository.
        assertEquals(listOf("github", "codeql-action"), action("github/codeql-action/init@v3").let { listOf(it.owner, it.name) })
        assertEquals(listOf("org", "repo"), action("org/repo/.github/workflows/x.yml@v1").let { listOf(it.owner, it.name) })
    }

    @Test
    fun `a SHA takes its version from the first word of its comment, and without one it is unresolved`() {
        assertEquals("v6.0.1", action("actions/checkout@$sha", "v6.0.1").pin.label)
        assertEquals("v6.0.1", action("actions/checkout@$sha", "  v6.0.1 (latest), pinned").pin.label)
        assertEquals("v6.0.1", action("actions/checkout@$sha", "v6.0.1,pinned").pin.label)
        assertEquals(false, action("actions/checkout@$sha", "v6").pin.exact)
        assertEquals("6.0.1", action("actions/checkout@${"B".repeat(64)}", "6.0.1").pin.label)
        val none = "a commit SHA with no version comment"
        assertEquals(none, unplaced("actions/checkout@$sha"))
        assertEquals(none, unplaced("actions/checkout@$sha", ""))
        assertEquals(none, unplaced("actions/checkout@$sha", "pinned"))
        assertEquals(none, unplaced("actions/checkout@$sha", "v6.0.1-rc1"))
        // A comment on a reference that is not a SHA is not read.
        assertEquals("v6", action("actions/checkout@v6", "v5").pin.label)
    }

    @Test
    fun `what is no release of a repository is unresolved with its reason, and a local file is no dependency`() {
        assertNull(WorkflowUses.target("./.github/actions/local", null))
        assertNull(WorkflowUses.target("./", "v1"))
        assertEquals("a Docker image is not measured", unplaced("docker://alpine:3.20"))
        assertEquals("the reference is an expression", unplaced("actions/checkout@\${{ inputs.ref }}"))
        assertEquals("the reference is an expression", unplaced("\${{ inputs.action }}@v1"))
        assertEquals("the reference is not owner/repo@version", unplaced("actions/checkout"))
        assertEquals("the reference is not owner/repo@version", unplaced("checkout@v1"))
        assertEquals("main is a branch or a tag that is no version", unplaced("actions/checkout@main"))
        assertEquals("${"a".repeat(39)} is a branch or a tag that is no version", unplaced("actions/checkout@${"a".repeat(39)}"))
        assertEquals("v1-beta is a branch or a tag that is no version", unplaced("actions/checkout@v1-beta"))
        val long = "v" + "1.".repeat(40) + "1"
        assertEquals("$long is a branch or a tag that is no version", unplaced("actions/checkout@$long"))
    }

    private val tail = "jobs:\n  b:\n    runs-on: ubuntu-latest\n    steps:\n      - uses: actions/checkout@v6\n"

    @Test(timeout = 60_000)
    fun `the reviewer's shapes are refused before kaml copies anything, and the worst a workflow may be is read within bounds`() {
        val refused = mapOf(
            "19 aliases of 1,200 items 14 deep" to YamlShapes.deepAliased(1_200),
            "the same behind glued comments" to YamlShapes.hiddenAliases(15_000),
            "19 aliases of a list of 10,000 items 14 deep" to YamlShapes.deepAliased(10_000),
            "19 merges of a map of 53 keys in one list" to YamlShapes.mergedList(53),
            "the same behind glued comments" to YamlShapes.hiddenMerges(53),
            "a map of 30,000 colliding keys" to YamlShapes.collidingMap("c", 30_000, 1),
            "closers the parser never sees" to YamlShapes.unseenClosers(3, 1_000),
        )
        refused.forEach { (label, shape) ->
            val (failure, cost) = YamlShapes.measured {
                assertFailsWith<UnreadableManifest> { WorkflowUses.parse(".github/workflows/ci.yml", shape + tail) }
            }
            assertTrue(failure.reason.startsWith(".github/workflows/ci.yml cannot be read ("), "$label: ${failure.reason}")
            // The pass reads the events up to the budget (a few hundred thousand nodes) and keeps none: its allocation is garbage. What
            // it allocates is the bound; the time is only a backstop, for a machine's speed is not what the guard promises.
            assertTrue(cost.megabytes < 512 && cost.millis < 20_000, "$label took ${cost.millis} ms and ${cost.megabytes} MB")
        }
        val read = mapOf(
            "19 aliases of 400 items 14 deep" to YamlShapes.deepAliased(400),
            "a list merged 19 times, 52 keys" to YamlShapes.mergedList(52),
            "19 aliases of 998 colliding keys" to YamlShapes.collidingMap("c", 998, 1, "m") + "d: [" + "*m, ".repeat(18) + "*m]\n",
        )
        read.forEach { (label, shape) ->
            val (found, cost) = YamlShapes.measured { WorkflowUses.parse(".github/workflows/ci.yml", shape + tail) }
            assertEquals(1, found.size, label)
            assertTrue(cost.megabytes < 256 && cost.millis < 20_000, "$label took ${cost.millis} ms and ${cost.megabytes} MB")
        }
    }
}
