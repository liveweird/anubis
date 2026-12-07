package ch.nokillswit.anubis

import ch.nokillswit.anubis.engine.Assessor
import ch.nokillswit.anubis.engine.Catalog
import ch.nokillswit.anubis.engine.CheckRuntime
import ch.nokillswit.anubis.engine.Evaluator
import ch.nokillswit.anubis.engine.LazyRepoSource
import ch.nokillswit.anubis.engine.Planner
import ch.nokillswit.anubis.model.Check
import ch.nokillswit.anubis.model.CheckContext
import ch.nokillswit.anubis.model.CheckId
import ch.nokillswit.anubis.model.CheckOutcome
import ch.nokillswit.anubis.model.CheckResult
import ch.nokillswit.anubis.model.Pack
import ch.nokillswit.anubis.model.ReadsRepo
import ch.nokillswit.anubis.model.RepoRef
import ch.nokillswit.anubis.model.RepoSource
import ch.nokillswit.anubis.model.RepoUnreadable
import ch.nokillswit.anubis.model.Run
import ch.nokillswit.anubis.model.ThresholdOutcome
import ch.nokillswit.anubis.model.ThresholdResult
import ch.nokillswit.anubis.model.Trait
import ch.nokillswit.anubis.model.Verdict
import ch.nokillswit.anubis.model.oneLine
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class ApplicabilityTest {
    private val repo = RepoRef.of("/src/svc")
    private val web = RepoRef.of("/src/web")

    private fun measured(check: String, vararg values: Pair<String, Double>) =
        CheckResult(CheckId(check), CheckOutcome(values.map { (n, v) -> measurement(n, v) }), 1)

    private val gated = pack(
        "gated.v1",
        atLeast("coverage", "line_pct", 90.0),
        atLeast("e2e", "pass_pct", 100.0),
        appliesTo = mapOf("coverage" to setOf(Trait.KOTLIN, Trait.GRADLE), "e2e" to setOf(Trait.REACT)),
    )

    @Test
    fun `thresholds of a check that does not apply are left out of the verdict and the score`() {
        val r = Evaluator.evaluate(
            repo,
            gated,
            listOf(measured("coverage", "line_pct" to 95.0)),
            mapOf(CheckId("e2e") to "needs react"),
        )
        assertEquals(Verdict.PASS, r.verdict)
        assertEquals(100, r.score)
        assertEquals(listOf(ThresholdOutcome.HOLDS, ThresholdOutcome.NOT_APPLICABLE), r.thresholds.map { it.outcome })
        assertEquals("needs react", r.thresholds[1].notApplicable)
        assertNull(r.thresholds[1].value)
        assertNull(r.thresholds[1].margin)
        assertEquals(listOf(CheckId("coverage")), r.checks.map { it.check })
        assertEquals(mapOf(CheckId("e2e") to "needs react"), r.notApplicable)
    }

    @Test
    fun `what applies still decides, and FAIL outranks ERROR outranks PASS`() {
        val skipped = mapOf(CheckId("e2e") to "needs react")
        val broken = Evaluator.evaluate(repo, gated, listOf(measured("coverage", "line_pct" to 50.0)), skipped)
        assertEquals(Verdict.FAIL, broken.verdict)
        assertEquals(0, broken.score)
        val noReport = CheckResult(CheckId("coverage"), CheckOutcome.failed("no report"), 1)
        val unmeasured = Evaluator.evaluate(repo, gated, listOf(noReport), skipped)
        assertEquals(Verdict.ERROR, unmeasured.verdict)
        assertEquals(0, unmeasured.score)
    }

    @Test
    fun `a pack none of whose thresholds applies is NOT_APPLICABLE and has no score`() {
        val all = mapOf(CheckId("coverage") to "needs gradle, kotlin", CheckId("e2e") to "needs react")
        val r = Evaluator.evaluate(web, gated, emptyList(), all)
        assertEquals(Verdict.NOT_APPLICABLE, r.verdict)
        assertNull(r.score)
        assertEquals(emptyList(), r.checks)
        assertEquals(listOf(ThresholdOutcome.NOT_APPLICABLE, ThresholdOutcome.NOT_APPLICABLE), r.thresholds.map { it.outcome })
    }

    @Test
    fun `a check neither measured nor declared not applicable is still missing`() {
        val e = assertFailsWith<IllegalArgumentException> { Evaluator.evaluate(repo, gated, emptyList(), mapOf(CheckId("e2e") to "x")) }
        assertEquals("no result for the checks of pack gated.v1: coverage", e.message)
    }

    @Test
    fun `a threshold that does not apply has no value, a pack names only checks it lists, and an empty trait set is refused`() {
        val threshold = atLeast("c", "n", 1.0)
        assertEquals(
            "a threshold that does not apply has no value",
            assertFailsWith<IllegalArgumentException> { ThresholdResult(threshold, 1.0, "needs react") }.message,
        )
        assertEquals(
            "pack p.v1 has appliesTo on checks it does not list: other",
            assertFailsWith<IllegalArgumentException> {
                pack("p.v1", threshold, appliesTo = mapOf("other" to setOf(Trait.KOTLIN)))
            }.message,
        )
        assertEquals(
            "pack p.v1 has an empty appliesTo: omit it to apply to every repo",
            assertFailsWith<IllegalArgumentException> { pack("p.v1", threshold, appliesTo = mapOf("c" to emptySet())) }.message,
        )
    }

    private fun assess(
        workspace: FakeWorkspace,
        checks: List<Check>,
        packs: List<Pack>,
        repos: List<RepoRef> = listOf(repo),
    ): Run {
        val plan = Planner(Catalog(packs, checks)).plan(repos, packs.map { it.id })
        return Assessor(CheckRuntime(Duration.ofSeconds(5)), "9.9.9", workspace = workspace).run(plan)
    }

    private val coverage = { FakeCheck.measuring("coverage", "line_pct" to 95.0) }
    private val e2e = { FakeCheck.measuring("e2e", "pass_pct" to 100.0) }

    @Test
    fun `a run whose packs have no appliesTo never opens the workspace`() {
        val workspace = FakeWorkspace()
        val plain = pack("plain.v1", atLeast("coverage", "line_pct", 90.0))
        val run = assess(workspace, listOf(coverage()), listOf(plain))
        assertEquals(0, workspace.opens.get())
        assertEquals(Verdict.PASS, run.results.single().verdict)
    }

    /** A check that says it reads the repo's files. */
    private class ReadingCheck(val inner: FakeCheck) : Check by inner, ReadsRepo

    @Test
    fun `a check that reads the repo opens the workspace, once, even in a pack without appliesTo`() {
        val workspace = FakeWorkspace(mapOf("svc" to FakeWorkspace.kotlinTree()))
        val reading = ReadingCheck(FakeCheck("reading", setOf("files")) { context ->
            CheckOutcome(listOf(measurement("files", context.source.tree.files.size.toDouble())))
        })
        val both = pack("a.v1", atLeast("reading", "files", 1.0), atLeast("coverage", "line_pct", 90.0))
        val run = assess(workspace, listOf(reading, coverage()), listOf(both))
        assertEquals(1, workspace.opens.get())
        assertEquals(Verdict.PASS, run.results.single().verdict)
        assertEquals(1, reading.inner.runs.get())

        val unreadable = FakeWorkspace(failure = RepoUnreadable("svc: gone"))
        val broken = ReadingCheck(FakeCheck("reading", setOf("files")) { context ->
            CheckOutcome(listOf(measurement("files", context.source.tree.files.size.toDouble())))
        })
        val failed = assess(unreadable, listOf(broken), listOf(pack("b.v1", atLeast("reading", "files", 1.0))))
        assertEquals(Verdict.ERROR, failed.results.single().verdict)
        assertEquals(1, unreadable.opens.get())
    }

    @Test
    fun `a check the repo's traits do not satisfy is not run, and its thresholds are not applicable`() {
        val workspace = FakeWorkspace(mapOf("svc" to FakeWorkspace.kotlinTree()))
        val (cov, end) = coverage() to e2e()
        val result = assess(workspace, listOf(cov, end), listOf(gated)).results.single()
        assertEquals(Verdict.PASS, result.verdict)
        assertEquals(100, result.score)
        assertEquals(mapOf(CheckId("e2e") to "needs react"), result.notApplicable)
        assertEquals(1, cov.runs.get())
        assertEquals(0, end.runs.get())
        assertEquals(1, workspace.opens.get())
    }

    @Test
    fun `a pack whose every check is not applicable is NOT_APPLICABLE, and none of its checks run`() {
        val workspace = FakeWorkspace(mapOf("web" to FakeWorkspace.reactTree()))
        val (cov, end) = coverage() to e2e()
        val gradleOnly = pack(
            "gradle.v1",
            atLeast("coverage", "line_pct", 90.0),
            appliesTo = mapOf("coverage" to setOf(Trait.GRADLE, Trait.KOTLIN)),
        )
        val result = assess(workspace, listOf(cov, end), listOf(gradleOnly), listOf(web)).results.single()
        assertEquals(Verdict.NOT_APPLICABLE, result.verdict)
        assertNull(result.score)
        assertEquals(mapOf(CheckId("coverage") to "needs gradle, kotlin"), result.notApplicable)
        assertEquals(0, cov.runs.get())
    }

    @Test
    fun `the repo is read once per repo, however many packs and checks ask for its files`() {
        val workspace = FakeWorkspace(mapOf("svc" to FakeWorkspace.kotlinTree(), "web" to FakeWorkspace.reactTree()))
        val reading = FakeCheck("reading", setOf("files")) { context ->
            CheckOutcome(listOf(measurement("files", context.source.tree.files.size.toDouble() + context.source.facts.traits.size)))
        }
        val also = FakeCheck("also-reading", setOf("files")) { context ->
            CheckOutcome(listOf(measurement("files", context.source.facts.languages.size.toDouble())))
        }
        val one = pack("one.v1", atLeast("reading", "files", 1.0), appliesTo = mapOf("reading" to setOf(Trait.NPM)))
        val two = pack(
            "two.v1",
            atLeast("reading", "files", 1.0),
            atLeast("also-reading", "files", 1.0),
            appliesTo = mapOf("reading" to setOf(Trait.KOTLIN), "also-reading" to setOf(Trait.KOTLIN)),
        )
        val run = assess(workspace, listOf(reading, also), listOf(one, two), listOf(repo, web))
        assertEquals(2, workspace.opens.get())
        assertEquals(
            listOf("svc one.v1 NOT_APPLICABLE", "svc two.v1 PASS", "web one.v1 PASS", "web two.v1 NOT_APPLICABLE"),
            run.results.map { "${it.repo} ${it.pack} ${it.verdict}" },
        )
        assertEquals(2, reading.runs.get()) // once per repo where it applies in some pack: svc (two.v1) and web (one.v1)
        assertEquals(1, also.runs.get())
    }

    @Test
    fun `a check listed under two packs with different predicates runs once per repo`() {
        val workspace = FakeWorkspace(mapOf("svc" to FakeWorkspace.kotlinTree(), "web" to FakeWorkspace.reactTree()))
        val shared = coverage()
        val onKotlin = pack("kotlin.v1", atLeast("coverage", "line_pct", 90.0), appliesTo = mapOf("coverage" to setOf(Trait.KOTLIN)))
        val onNpm = pack("npm.v1", atLeast("coverage", "line_pct", 90.0), appliesTo = mapOf("coverage" to setOf(Trait.NPM)))
        val everywhere = pack("any.v1", atLeast("coverage", "line_pct", 90.0))
        val run = assess(workspace, listOf(shared), listOf(onKotlin, onNpm, everywhere), listOf(repo, web))
        assertEquals(2, shared.runs.get())
        assertEquals(
            listOf(
                "svc kotlin.v1 PASS", "svc npm.v1 NOT_APPLICABLE", "svc any.v1 PASS",
                "web kotlin.v1 NOT_APPLICABLE", "web npm.v1 PASS", "web any.v1 PASS",
            ),
            run.results.map { "${it.repo} ${it.pack} ${it.verdict}" },
        )
    }

    @Test
    fun `a check that applies in no pack of the repo runs not at all`() {
        val workspace = FakeWorkspace(mapOf("svc" to FakeWorkspace.kotlinTree()))
        val shared = coverage()
        val onReact = pack("react.v1", atLeast("coverage", "line_pct", 90.0), appliesTo = mapOf("coverage" to setOf(Trait.REACT)))
        val onPython = pack("python.v1", atLeast("coverage", "line_pct", 90.0), appliesTo = mapOf("coverage" to setOf(Trait.PYTHON)))
        assess(workspace, listOf(shared), listOf(onReact, onPython))
        assertEquals(0, shared.runs.get())
    }

    @Test
    fun `an unreadable repo fails the checks that need its files, and the universal ones still run`() {
        val workspace = FakeWorkspace(failure = RepoUnreadable("svc: git ls-tree failed:\n  fatal: not a git repository"))
        val (cov, end) = coverage() to e2e()
        val mixed = pack(
            "mixed.v1",
            atLeast("coverage", "line_pct", 90.0),
            atLeast("e2e", "pass_pct", 100.0),
            appliesTo = mapOf("e2e" to setOf(Trait.REACT)),
        )
        val gatedElsewhere =
            pack("elsewhere.v1", atLeast("coverage", "line_pct", 90.0), appliesTo = mapOf("coverage" to setOf(Trait.KOTLIN)))
        val run = assess(workspace, listOf(cov, end), listOf(mixed, gatedElsewhere))
        val (first, second) = run.results
        assertEquals(1, cov.runs.get())
        assertEquals(0, end.runs.get())
        assertEquals(1, workspace.opens.get())
        assertEquals(Verdict.ERROR, first.verdict)
        assertEquals(50, first.score)
        val failed = first.checks.single { it.check == CheckId("e2e") }
        assertEquals("the repo cannot be read: svc: git ls-tree failed: fatal: not a git repository", failed.outcome.error)
        assertTrue(first.checks.single { it.check == CheckId("coverage") }.outcome.error == null)
        assertEquals(Verdict.ERROR, second.verdict)
        assertEquals(0, second.score)
    }

    @Test
    fun `any failure of the workspace is the repo being unreadable, an error without a message included`() {
        val workspace = FakeWorkspace(failure = IllegalStateException())
        val onKotlin = pack("g.v1", atLeast("coverage", "line_pct", 90.0), appliesTo = mapOf("coverage" to setOf(Trait.KOTLIN)))
        val run = assess(workspace, listOf(coverage()), listOf(onKotlin))
        assertEquals(Verdict.ERROR, run.results.single().verdict)
        assertEquals("the repo cannot be read: IllegalStateException", run.results.single().checks.single().outcome.error)
    }

    @Test
    fun `a throwable shows as one line, or as its class name when it has no message`() {
        assertEquals("a b c", RuntimeException("  a\n b\r\n\tc ").oneLine())
        assertEquals("IllegalStateException", IllegalStateException(" \n ").oneLine())
        assertEquals("IllegalStateException", IllegalStateException().oneLine())
    }

    @Test
    fun `the lazy source opens the workspace on first use, once, and shares a failure without retrying`() {
        val good = FakeWorkspace(mapOf("svc" to FakeWorkspace.kotlinTree()))
        val source = LazyRepoSource(good, repo)
        assertEquals(0, good.opens.get())
        assertSame(source.tree, source.tree)
        assertSame(source.facts, source.facts)
        assertEquals(1, good.opens.get())

        val bad = FakeWorkspace(failure = RepoUnreadable("gone"))
        val broken = LazyRepoSource(bad, repo)
        val first = assertFailsWith<RepoUnreadable> { broken.tree }
        assertSame(first, assertFailsWith<RepoUnreadable> { broken.facts })
        assertSame(first, assertFailsWith<RepoUnreadable> { broken.tree })
        assertEquals(1, bad.opens.get())
    }

    @Test
    fun `the source of a context defaults to none, which refuses to be used`() {
        val context = CheckContext(repo)
        assertSame(RepoSource.None, context.source)
        assertEquals("this run has no repo source", assertFailsWith<IllegalStateException> { context.source.tree }.message)
        assertEquals("this run has no repo source", assertFailsWith<IllegalStateException> { context.source.facts }.message)
    }
}
