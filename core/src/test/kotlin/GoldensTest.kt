package ch.nokillswit.anubis

import ch.nokillswit.anubis.engine.Assessor
import ch.nokillswit.anubis.engine.CheckRuntime
import ch.nokillswit.anubis.engine.Evaluator
import ch.nokillswit.anubis.engine.Planner
import ch.nokillswit.anubis.manifest.PackManifests
import ch.nokillswit.anubis.model.CheckResult
import ch.nokillswit.anubis.model.Pack
import ch.nokillswit.anubis.model.PackStatus
import ch.nokillswit.anubis.model.RepoRef
import ch.nokillswit.anubis.model.RunId
import ch.nokillswit.anubis.model.ThresholdOutcome
import ch.nokillswit.anubis.model.plain
import ch.nokillswit.anubis.workspace.DirectoryTree
import ch.nokillswit.anubis.workspace.Workspace
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * The golden measurements (M2-10, `fixtures/README.md`): every check over the fixture repos, compared byte for byte with
 * `fixtures/expected/` under the canned answers of [GoldenAnswers]; and what the released packs decide about those repos, pinned by hand.
 */
class GoldensTest {
    /**
     * What each released (not incubating) pack decides about a fixture repo, pinned BY HAND and never written by the updater (D2): a
     * line changes only when its fixture repo or the canned answers change in the same commit, or when the user accepts, in the pull
     * request, that a check's bug fix moved it. Otherwise the change is a material one (DESIGN.md §5.3) and the pack gets its next
     * version (`anubis new pack`).
     */
    private val releasedVerdicts = mapOf(
        "buildtime.v0 docs-drift" to listOf(
            "ERROR", "ci-durations.budget_declared >= 1: UNMEASURED", "ci-durations.jobs_over_alarm <= 0: UNMEASURED",
        ),
        "buildtime.v0 docs-only" to listOf(
            "ERROR", "ci-durations.budget_declared >= 1: UNMEASURED", "ci-durations.jobs_over_alarm <= 0: UNMEASURED",
        ),
        "buildtime.v0 docs-outputs" to listOf(
            "ERROR", "ci-durations.budget_declared >= 1: UNMEASURED", "ci-durations.jobs_over_alarm <= 0: UNMEASURED",
        ),
        "buildtime.v0 docs-stale" to listOf(
            "ERROR", "ci-durations.budget_declared >= 1: UNMEASURED", "ci-durations.jobs_over_alarm <= 0: UNMEASURED",
        ),
        "buildtime.v0 kotlin-cli" to listOf(
            "ERROR", "ci-durations.budget_declared >= 1: UNMEASURED", "ci-durations.jobs_over_alarm <= 0: UNMEASURED",
        ),
        "buildtime.v0 kotlin-service" to listOf(
            "PASS", "ci-durations.budget_declared >= 1: HOLDS at 1", "ci-durations.jobs_over_alarm <= 0: HOLDS at 0",
        ),
        "buildtime.v0 neglected" to listOf(
            "FAIL", "ci-durations.budget_declared >= 1: BREAKS at 0", "ci-durations.jobs_over_alarm <= 0: HOLDS at 0",
        ),
        "buildtime.v0 slow-ci" to listOf(
            "FAIL", "ci-durations.budget_declared >= 1: HOLDS at 1", "ci-durations.jobs_over_alarm <= 0: BREAKS at 1",
        ),
        "buildtime.v0 suppressed" to listOf(
            "ERROR", "ci-durations.budget_declared >= 1: UNMEASURED", "ci-durations.jobs_over_alarm <= 0: UNMEASURED",
        ),
        "buildtime.v1 docs-drift" to listOf(
            "ERROR", "ci-job-times.budget_declared >= 1: UNMEASURED", "ci-job-times.jobs_p90_over_alarm <= 0: UNMEASURED",
            "ci-job-times.timeout_use_pct <= 50: UNMEASURED", "ci-job-times.jobs_timeout_unknown <= 0: UNMEASURED",
        ),
        "buildtime.v1 docs-only" to listOf(
            "ERROR", "ci-job-times.budget_declared >= 1: UNMEASURED", "ci-job-times.jobs_p90_over_alarm <= 0: UNMEASURED",
            "ci-job-times.timeout_use_pct <= 50: UNMEASURED", "ci-job-times.jobs_timeout_unknown <= 0: UNMEASURED",
        ),
        "buildtime.v1 docs-outputs" to listOf(
            "ERROR", "ci-job-times.budget_declared >= 1: UNMEASURED", "ci-job-times.jobs_p90_over_alarm <= 0: UNMEASURED",
            "ci-job-times.timeout_use_pct <= 50: UNMEASURED", "ci-job-times.jobs_timeout_unknown <= 0: UNMEASURED",
        ),
        "buildtime.v1 docs-stale" to listOf(
            "ERROR", "ci-job-times.budget_declared >= 1: UNMEASURED", "ci-job-times.jobs_p90_over_alarm <= 0: UNMEASURED",
            "ci-job-times.timeout_use_pct <= 50: UNMEASURED", "ci-job-times.jobs_timeout_unknown <= 0: UNMEASURED",
        ),
        "buildtime.v1 kotlin-cli" to listOf(
            "ERROR", "ci-job-times.budget_declared >= 1: UNMEASURED", "ci-job-times.jobs_p90_over_alarm <= 0: UNMEASURED",
            "ci-job-times.timeout_use_pct <= 50: UNMEASURED", "ci-job-times.jobs_timeout_unknown <= 0: UNMEASURED",
        ),
        "buildtime.v1 kotlin-service" to listOf(
            "PASS", "ci-job-times.budget_declared >= 1: HOLDS at 1", "ci-job-times.jobs_p90_over_alarm <= 0: HOLDS at 0",
            "ci-job-times.timeout_use_pct <= 50: HOLDS at 1.3888888888888888", "ci-job-times.jobs_timeout_unknown <= 0: HOLDS at 0",
        ),
        "buildtime.v1 neglected" to listOf(
            "FAIL", "ci-job-times.budget_declared >= 1: BREAKS at 0", "ci-job-times.jobs_p90_over_alarm <= 0: HOLDS at 0",
            "ci-job-times.timeout_use_pct <= 50: HOLDS at 0.5555555555555556", "ci-job-times.jobs_timeout_unknown <= 0: HOLDS at 0",
        ),
        "buildtime.v1 slow-ci" to listOf(
            "FAIL", "ci-job-times.budget_declared >= 1: HOLDS at 1", "ci-job-times.jobs_p90_over_alarm <= 0: BREAKS at 1",
            "ci-job-times.timeout_use_pct <= 50: BREAKS at 60", "ci-job-times.jobs_timeout_unknown <= 0: BREAKS at 1",
        ),
        "buildtime.v1 suppressed" to listOf(
            "ERROR", "ci-job-times.budget_declared >= 1: UNMEASURED", "ci-job-times.jobs_p90_over_alarm <= 0: UNMEASURED",
            "ci-job-times.timeout_use_pct <= 50: UNMEASURED", "ci-job-times.jobs_timeout_unknown <= 0: UNMEASURED",
        ),
        "docs.v1 docs-drift" to listOf(
            "FAIL", "doc-references.broken_refs <= 0: BREAKS at 4", "always-loaded-docs.always_loaded_bytes <= 36000: HOLDS at 484",
            "always-loaded-docs.missing_imports <= 0: BREAKS at 1",
        ),
        "docs.v1 docs-only" to listOf(
            "PASS", "doc-references.broken_refs <= 0: HOLDS at 0", "always-loaded-docs.always_loaded_bytes <= 36000: HOLDS at 0",
            "always-loaded-docs.missing_imports <= 0: HOLDS at 0",
        ),
        "docs.v1 docs-outputs" to listOf(
            "FAIL", "doc-references.broken_refs <= 0: BREAKS at 8", "always-loaded-docs.always_loaded_bytes <= 36000: HOLDS at 0",
            "always-loaded-docs.missing_imports <= 0: HOLDS at 0",
        ),
        "docs.v1 docs-stale" to listOf(
            "PASS", "doc-references.broken_refs <= 0: HOLDS at 0", "always-loaded-docs.always_loaded_bytes <= 36000: HOLDS at 0",
            "always-loaded-docs.missing_imports <= 0: HOLDS at 0",
        ),
        "docs.v1 kotlin-cli" to listOf(
            "PASS", "doc-references.broken_refs <= 0: HOLDS at 0", "always-loaded-docs.always_loaded_bytes <= 36000: HOLDS at 118",
            "always-loaded-docs.missing_imports <= 0: HOLDS at 0",
        ),
        "docs.v1 kotlin-service" to listOf(
            "PASS", "doc-references.broken_refs <= 0: HOLDS at 0", "always-loaded-docs.always_loaded_bytes <= 36000: HOLDS at 107",
            "always-loaded-docs.missing_imports <= 0: HOLDS at 0",
        ),
        "docs.v1 neglected" to listOf(
            "PASS", "doc-references.broken_refs <= 0: HOLDS at 0", "always-loaded-docs.always_loaded_bytes <= 36000: HOLDS at 0",
            "always-loaded-docs.missing_imports <= 0: HOLDS at 0",
        ),
        "docs.v1 slow-ci" to listOf(
            "PASS", "doc-references.broken_refs <= 0: HOLDS at 0", "always-loaded-docs.always_loaded_bytes <= 36000: HOLDS at 0",
            "always-loaded-docs.missing_imports <= 0: HOLDS at 0",
        ),
        "docs.v1 suppressed" to listOf(
            "PASS", "doc-references.broken_refs <= 0: HOLDS at 0", "always-loaded-docs.always_loaded_bytes <= 36000: HOLDS at 0",
            "always-loaded-docs.missing_imports <= 0: HOLDS at 0",
        ),
        "docs.v2 docs-drift" to listOf(
            "FAIL", "doc-references.broken_refs <= 0: BREAKS at 4", "always-loaded-docs.always_loaded_bytes <= 36000: HOLDS at 484",
            "always-loaded-docs.missing_imports <= 0: BREAKS at 1", "doc-targets.broken_anchors <= 0: HOLDS at 0",
            "doc-targets.unresolved_names ratchet: HOLDS at 0", "agents-md.agents_md_bytes <= 32768: HOLDS at 0",
        ),
        "docs.v2 docs-only" to listOf(
            "PASS", "doc-references.broken_refs <= 0: HOLDS at 0", "always-loaded-docs.always_loaded_bytes <= 36000: HOLDS at 0",
            "always-loaded-docs.missing_imports <= 0: HOLDS at 0", "doc-targets.broken_anchors <= 0: HOLDS at 0",
            "doc-targets.unresolved_names ratchet: HOLDS at 0", "agents-md.agents_md_bytes <= 32768: HOLDS at 0",
        ),
        "docs.v2 docs-outputs" to listOf(
            "FAIL", "doc-references.broken_refs <= 0: BREAKS at 8", "always-loaded-docs.always_loaded_bytes <= 36000: HOLDS at 0",
            "always-loaded-docs.missing_imports <= 0: HOLDS at 0", "doc-targets.broken_anchors <= 0: HOLDS at 0",
            "doc-targets.unresolved_names ratchet: HOLDS at 1", "agents-md.agents_md_bytes <= 32768: HOLDS at 0",
        ),
        "docs.v2 docs-stale" to listOf(
            "FAIL", "doc-references.broken_refs <= 0: HOLDS at 0", "always-loaded-docs.always_loaded_bytes <= 36000: HOLDS at 0",
            "always-loaded-docs.missing_imports <= 0: HOLDS at 0", "doc-targets.broken_anchors <= 0: BREAKS at 2",
            "doc-targets.unresolved_names ratchet: HOLDS at 1", "agents-md.agents_md_bytes <= 32768: BREAKS at 36135",
        ),
        "docs.v2 kotlin-cli" to listOf(
            "PASS", "doc-references.broken_refs <= 0: HOLDS at 0", "always-loaded-docs.always_loaded_bytes <= 36000: HOLDS at 118",
            "always-loaded-docs.missing_imports <= 0: HOLDS at 0", "doc-targets.broken_anchors <= 0: HOLDS at 0",
            "doc-targets.unresolved_names ratchet: HOLDS at 0", "agents-md.agents_md_bytes <= 32768: HOLDS at 0",
        ),
        "docs.v2 kotlin-service" to listOf(
            "PASS", "doc-references.broken_refs <= 0: HOLDS at 0", "always-loaded-docs.always_loaded_bytes <= 36000: HOLDS at 107",
            "always-loaded-docs.missing_imports <= 0: HOLDS at 0", "doc-targets.broken_anchors <= 0: HOLDS at 0",
            "doc-targets.unresolved_names ratchet: HOLDS at 0", "agents-md.agents_md_bytes <= 32768: HOLDS at 0",
        ),
        "docs.v2 neglected" to listOf(
            "PASS", "doc-references.broken_refs <= 0: HOLDS at 0", "always-loaded-docs.always_loaded_bytes <= 36000: HOLDS at 0",
            "always-loaded-docs.missing_imports <= 0: HOLDS at 0", "doc-targets.broken_anchors <= 0: HOLDS at 0",
            "doc-targets.unresolved_names ratchet: HOLDS at 0", "agents-md.agents_md_bytes <= 32768: HOLDS at 0",
        ),
        "docs.v2 slow-ci" to listOf(
            "PASS", "doc-references.broken_refs <= 0: HOLDS at 0", "always-loaded-docs.always_loaded_bytes <= 36000: HOLDS at 0",
            "always-loaded-docs.missing_imports <= 0: HOLDS at 0", "doc-targets.broken_anchors <= 0: HOLDS at 0",
            "doc-targets.unresolved_names ratchet: HOLDS at 0", "agents-md.agents_md_bytes <= 32768: HOLDS at 0",
        ),
        "docs.v2 suppressed" to listOf(
            "PASS", "doc-references.broken_refs <= 0: HOLDS at 0", "always-loaded-docs.always_loaded_bytes <= 36000: HOLDS at 0",
            "always-loaded-docs.missing_imports <= 0: HOLDS at 0", "doc-targets.broken_anchors <= 0: HOLDS at 0",
            "doc-targets.unresolved_names ratchet: HOLDS at 0", "agents-md.agents_md_bytes <= 32768: HOLDS at 0",
        ),
        "docs.v3 docs-drift" to listOf(
            "FAIL", "doc-paths.broken_refs <= 0: BREAKS at 4", "always-loaded-docs.always_loaded_bytes <= 36000: HOLDS at 484",
            "always-loaded-docs.missing_imports <= 0: BREAKS at 1", "doc-names.broken_anchors <= 0: HOLDS at 0",
            "doc-names.unresolved_names ratchet: HOLDS at 0", "agents-md.agents_md_bytes <= 32768: HOLDS at 0",
        ),
        "docs.v3 docs-only" to listOf(
            "PASS", "doc-paths.broken_refs <= 0: HOLDS at 0", "always-loaded-docs.always_loaded_bytes <= 36000: HOLDS at 0",
            "always-loaded-docs.missing_imports <= 0: HOLDS at 0", "doc-names.broken_anchors <= 0: HOLDS at 0",
            "doc-names.unresolved_names ratchet: HOLDS at 0", "agents-md.agents_md_bytes <= 32768: HOLDS at 0",
        ),
        "docs.v3 docs-outputs" to listOf(
            "FAIL", "doc-paths.broken_refs <= 0: BREAKS at 4", "always-loaded-docs.always_loaded_bytes <= 36000: HOLDS at 0",
            "always-loaded-docs.missing_imports <= 0: HOLDS at 0", "doc-names.broken_anchors <= 0: HOLDS at 0",
            "doc-names.unresolved_names ratchet: HOLDS at 2", "agents-md.agents_md_bytes <= 32768: HOLDS at 0",
        ),
        "docs.v3 docs-stale" to listOf(
            "FAIL", "doc-paths.broken_refs <= 0: HOLDS at 0", "always-loaded-docs.always_loaded_bytes <= 36000: HOLDS at 0",
            "always-loaded-docs.missing_imports <= 0: HOLDS at 0", "doc-names.broken_anchors <= 0: BREAKS at 2",
            "doc-names.unresolved_names ratchet: HOLDS at 1", "agents-md.agents_md_bytes <= 32768: BREAKS at 36135",
        ),
        "docs.v3 kotlin-cli" to listOf(
            "PASS", "doc-paths.broken_refs <= 0: HOLDS at 0", "always-loaded-docs.always_loaded_bytes <= 36000: HOLDS at 118",
            "always-loaded-docs.missing_imports <= 0: HOLDS at 0", "doc-names.broken_anchors <= 0: HOLDS at 0",
            "doc-names.unresolved_names ratchet: HOLDS at 0", "agents-md.agents_md_bytes <= 32768: HOLDS at 0",
        ),
        "docs.v3 kotlin-service" to listOf(
            "PASS", "doc-paths.broken_refs <= 0: HOLDS at 0", "always-loaded-docs.always_loaded_bytes <= 36000: HOLDS at 107",
            "always-loaded-docs.missing_imports <= 0: HOLDS at 0", "doc-names.broken_anchors <= 0: HOLDS at 0",
            "doc-names.unresolved_names ratchet: HOLDS at 0", "agents-md.agents_md_bytes <= 32768: HOLDS at 0",
        ),
        "docs.v3 neglected" to listOf(
            "PASS", "doc-paths.broken_refs <= 0: HOLDS at 0", "always-loaded-docs.always_loaded_bytes <= 36000: HOLDS at 0",
            "always-loaded-docs.missing_imports <= 0: HOLDS at 0", "doc-names.broken_anchors <= 0: HOLDS at 0",
            "doc-names.unresolved_names ratchet: HOLDS at 0", "agents-md.agents_md_bytes <= 32768: HOLDS at 0",
        ),
        "docs.v3 slow-ci" to listOf(
            "PASS", "doc-paths.broken_refs <= 0: HOLDS at 0", "always-loaded-docs.always_loaded_bytes <= 36000: HOLDS at 0",
            "always-loaded-docs.missing_imports <= 0: HOLDS at 0", "doc-names.broken_anchors <= 0: HOLDS at 0",
            "doc-names.unresolved_names ratchet: HOLDS at 0", "agents-md.agents_md_bytes <= 32768: HOLDS at 0",
        ),
        "docs.v3 suppressed" to listOf(
            "PASS", "doc-paths.broken_refs <= 0: HOLDS at 0", "always-loaded-docs.always_loaded_bytes <= 36000: HOLDS at 0",
            "always-loaded-docs.missing_imports <= 0: HOLDS at 0", "doc-names.broken_anchors <= 0: HOLDS at 0",
            "doc-names.unresolved_names ratchet: HOLDS at 0", "agents-md.agents_md_bytes <= 32768: HOLDS at 0",
        ),
        "conventions.v1 docs-drift" to listOf(
            "PASS", "suppressions.unjustified <= 0: HOLDS at 0", "suppressions.count ratchet: HOLDS at 0",
        ),
        "conventions.v1 docs-only" to listOf(
            "PASS", "suppressions.unjustified <= 0: HOLDS at 0", "suppressions.count ratchet: HOLDS at 0",
        ),
        "conventions.v1 docs-outputs" to listOf(
            "PASS", "suppressions.unjustified <= 0: HOLDS at 0", "suppressions.count ratchet: HOLDS at 0",
        ),
        "conventions.v1 docs-stale" to listOf(
            "PASS", "suppressions.unjustified <= 0: HOLDS at 0", "suppressions.count ratchet: HOLDS at 0",
        ),
        "conventions.v1 kotlin-cli" to listOf(
            "PASS", "suppressions.unjustified <= 0: HOLDS at 0", "suppressions.count ratchet: HOLDS at 0",
        ),
        "conventions.v1 kotlin-service" to listOf(
            "PASS", "suppressions.unjustified <= 0: HOLDS at 0", "suppressions.count ratchet: HOLDS at 0",
        ),
        "conventions.v1 neglected" to listOf(
            "PASS", "suppressions.unjustified <= 0: HOLDS at 0", "suppressions.count ratchet: HOLDS at 0",
        ),
        "conventions.v1 slow-ci" to listOf(
            "PASS", "suppressions.unjustified <= 0: HOLDS at 0", "suppressions.count ratchet: HOLDS at 0",
        ),
        "conventions.v1 suppressed" to listOf(
            "FAIL", "suppressions.unjustified <= 0: BREAKS at 6", "suppressions.count ratchet: HOLDS at 12",
        ),
        "deps.v1 docs-drift" to listOf(
            "PASS", "gradle-update-gap.libyears <= 3: NOT_APPLICABLE", "gradle-update-gap.majors_behind <= 2: NOT_APPLICABLE",
            "npm-update-gap.libyears <= 6: NOT_APPLICABLE", "npm-update-gap.majors_behind <= 5: NOT_APPLICABLE",
            "dependabot-bumps.oldest_bump_days <= 30: HOLDS at 0",
        ),
        "deps.v1 docs-only" to listOf(
            "PASS", "gradle-update-gap.libyears <= 3: NOT_APPLICABLE", "gradle-update-gap.majors_behind <= 2: NOT_APPLICABLE",
            "npm-update-gap.libyears <= 6: NOT_APPLICABLE", "npm-update-gap.majors_behind <= 5: NOT_APPLICABLE",
            "dependabot-bumps.oldest_bump_days <= 30: HOLDS at 0",
        ),
        "deps.v1 docs-outputs" to listOf(
            "PASS", "gradle-update-gap.libyears <= 3: NOT_APPLICABLE", "gradle-update-gap.majors_behind <= 2: NOT_APPLICABLE",
            "npm-update-gap.libyears <= 6: NOT_APPLICABLE", "npm-update-gap.majors_behind <= 5: NOT_APPLICABLE",
            "dependabot-bumps.oldest_bump_days <= 30: HOLDS at 0",
        ),
        "deps.v1 docs-stale" to listOf(
            "PASS", "gradle-update-gap.libyears <= 3: NOT_APPLICABLE", "gradle-update-gap.majors_behind <= 2: NOT_APPLICABLE",
            "npm-update-gap.libyears <= 6: NOT_APPLICABLE", "npm-update-gap.majors_behind <= 5: NOT_APPLICABLE",
            "dependabot-bumps.oldest_bump_days <= 30: HOLDS at 0",
        ),
        "deps.v1 kotlin-cli" to listOf(
            "PASS", "gradle-update-gap.libyears <= 3: HOLDS at 0", "gradle-update-gap.majors_behind <= 2: HOLDS at 0",
            "npm-update-gap.libyears <= 6: NOT_APPLICABLE", "npm-update-gap.majors_behind <= 5: NOT_APPLICABLE",
            "dependabot-bumps.oldest_bump_days <= 30: HOLDS at 0",
        ),
        "deps.v1 kotlin-service" to listOf(
            "PASS", "gradle-update-gap.libyears <= 3: HOLDS at 3", "gradle-update-gap.majors_behind <= 2: HOLDS at 0",
            "npm-update-gap.libyears <= 6: HOLDS at 2", "npm-update-gap.majors_behind <= 5: HOLDS at 1",
            "dependabot-bumps.oldest_bump_days <= 30: HOLDS at 12",
        ),
        "deps.v1 neglected" to listOf(
            "FAIL", "gradle-update-gap.libyears <= 3: BREAKS at 8", "gradle-update-gap.majors_behind <= 2: BREAKS at 3",
            "npm-update-gap.libyears <= 6: BREAKS at 9", "npm-update-gap.majors_behind <= 5: HOLDS at 2",
            "dependabot-bumps.oldest_bump_days <= 30: BREAKS at 45",
        ),
        "deps.v1 slow-ci" to listOf(
            "PASS", "gradle-update-gap.libyears <= 3: NOT_APPLICABLE", "gradle-update-gap.majors_behind <= 2: NOT_APPLICABLE",
            "npm-update-gap.libyears <= 6: NOT_APPLICABLE", "npm-update-gap.majors_behind <= 5: NOT_APPLICABLE",
            "dependabot-bumps.oldest_bump_days <= 30: HOLDS at 0",
        ),
        "deps.v1 suppressed" to listOf(
            "ERROR", "gradle-update-gap.libyears <= 3: UNMEASURED", "gradle-update-gap.majors_behind <= 2: UNMEASURED",
            "npm-update-gap.libyears <= 6: NOT_APPLICABLE", "npm-update-gap.majors_behind <= 5: NOT_APPLICABLE",
            "dependabot-bumps.oldest_bump_days <= 30: HOLDS at 0",
        ),
        "tests.v1 docs-drift" to listOf(
            "ERROR", "coverage.jvm_line_pct >= 90: NOT_APPLICABLE", "coverage.jvm_branch_pct >= 75: NOT_APPLICABLE",
            "coverage.web_line_pct >= 90: NOT_APPLICABLE", "coverage.web_branch_pct >= 75: NOT_APPLICABLE",
            "coverage.artifact_age_days <= 14: NOT_APPLICABLE", "flake-rate.flake_pct <= 5: UNMEASURED",
        ),
        "tests.v1 docs-only" to listOf(
            "ERROR", "coverage.jvm_line_pct >= 90: NOT_APPLICABLE", "coverage.jvm_branch_pct >= 75: NOT_APPLICABLE",
            "coverage.web_line_pct >= 90: NOT_APPLICABLE", "coverage.web_branch_pct >= 75: NOT_APPLICABLE",
            "coverage.artifact_age_days <= 14: NOT_APPLICABLE", "flake-rate.flake_pct <= 5: UNMEASURED",
        ),
        "tests.v1 docs-outputs" to listOf(
            "ERROR", "coverage.jvm_line_pct >= 90: NOT_APPLICABLE", "coverage.jvm_branch_pct >= 75: NOT_APPLICABLE",
            "coverage.web_line_pct >= 90: NOT_APPLICABLE", "coverage.web_branch_pct >= 75: NOT_APPLICABLE",
            "coverage.artifact_age_days <= 14: NOT_APPLICABLE", "flake-rate.flake_pct <= 5: UNMEASURED",
        ),
        "tests.v1 docs-stale" to listOf(
            "ERROR", "coverage.jvm_line_pct >= 90: NOT_APPLICABLE", "coverage.jvm_branch_pct >= 75: NOT_APPLICABLE",
            "coverage.web_line_pct >= 90: NOT_APPLICABLE", "coverage.web_branch_pct >= 75: NOT_APPLICABLE",
            "coverage.artifact_age_days <= 14: NOT_APPLICABLE", "flake-rate.flake_pct <= 5: UNMEASURED",
        ),
        "tests.v1 kotlin-cli" to listOf(
            "ERROR", "coverage.jvm_line_pct >= 90: NOT_APPLICABLE", "coverage.jvm_branch_pct >= 75: NOT_APPLICABLE",
            "coverage.web_line_pct >= 90: NOT_APPLICABLE", "coverage.web_branch_pct >= 75: NOT_APPLICABLE",
            "coverage.artifact_age_days <= 14: NOT_APPLICABLE", "flake-rate.flake_pct <= 5: UNMEASURED",
        ),
        "tests.v1 kotlin-service" to listOf(
            "PASS", "coverage.jvm_line_pct >= 90: HOLDS at 94", "coverage.jvm_branch_pct >= 75: HOLDS at 80",
            "coverage.web_line_pct >= 90: HOLDS at 92", "coverage.web_branch_pct >= 75: HOLDS at 80",
            "coverage.artifact_age_days <= 14: HOLDS at 2", "flake-rate.flake_pct <= 5: HOLDS at 2.5",
        ),
        "tests.v1 neglected" to listOf(
            "ERROR", "coverage.jvm_line_pct >= 90: NOT_APPLICABLE", "coverage.jvm_branch_pct >= 75: NOT_APPLICABLE",
            "coverage.web_line_pct >= 90: NOT_APPLICABLE", "coverage.web_branch_pct >= 75: NOT_APPLICABLE",
            "coverage.artifact_age_days <= 14: NOT_APPLICABLE", "flake-rate.flake_pct <= 5: UNMEASURED",
        ),
        "tests.v1 slow-ci" to listOf(
            "FAIL", "coverage.jvm_line_pct >= 90: UNMEASURED", "coverage.jvm_branch_pct >= 75: UNMEASURED",
            "coverage.web_line_pct >= 90: BREAKS at 25", "coverage.web_branch_pct >= 75: UNMEASURED",
            "coverage.artifact_age_days <= 14: HOLDS at 2", "flake-rate.flake_pct <= 5: BREAKS at 12",
        ),
        "tests.v1 suppressed" to listOf(
            "ERROR", "coverage.jvm_line_pct >= 90: NOT_APPLICABLE", "coverage.jvm_branch_pct >= 75: NOT_APPLICABLE",
            "coverage.web_line_pct >= 90: NOT_APPLICABLE", "coverage.web_branch_pct >= 75: NOT_APPLICABLE",
            "coverage.artifact_age_days <= 14: NOT_APPLICABLE", "flake-rate.flake_pct <= 5: UNMEASURED",
        ),
        "tests.v2 docs-drift" to listOf(
            "ERROR", "coverage.jvm_line_pct >= 90: NOT_APPLICABLE", "coverage.jvm_branch_pct >= 75: NOT_APPLICABLE",
            "coverage.web_line_pct >= 90: NOT_APPLICABLE", "coverage.web_branch_pct >= 75: NOT_APPLICABLE",
            "coverage.artifact_age_days <= 14: NOT_APPLICABLE", "flake-rate-v2.flake_pct <= 5: UNMEASURED",
        ),
        "tests.v2 docs-only" to listOf(
            "ERROR", "coverage.jvm_line_pct >= 90: NOT_APPLICABLE", "coverage.jvm_branch_pct >= 75: NOT_APPLICABLE",
            "coverage.web_line_pct >= 90: NOT_APPLICABLE", "coverage.web_branch_pct >= 75: NOT_APPLICABLE",
            "coverage.artifact_age_days <= 14: NOT_APPLICABLE", "flake-rate-v2.flake_pct <= 5: UNMEASURED",
        ),
        "tests.v2 docs-outputs" to listOf(
            "ERROR", "coverage.jvm_line_pct >= 90: NOT_APPLICABLE", "coverage.jvm_branch_pct >= 75: NOT_APPLICABLE",
            "coverage.web_line_pct >= 90: NOT_APPLICABLE", "coverage.web_branch_pct >= 75: NOT_APPLICABLE",
            "coverage.artifact_age_days <= 14: NOT_APPLICABLE", "flake-rate-v2.flake_pct <= 5: UNMEASURED",
        ),
        "tests.v2 docs-stale" to listOf(
            "ERROR", "coverage.jvm_line_pct >= 90: NOT_APPLICABLE", "coverage.jvm_branch_pct >= 75: NOT_APPLICABLE",
            "coverage.web_line_pct >= 90: NOT_APPLICABLE", "coverage.web_branch_pct >= 75: NOT_APPLICABLE",
            "coverage.artifact_age_days <= 14: NOT_APPLICABLE", "flake-rate-v2.flake_pct <= 5: UNMEASURED",
        ),
        "tests.v2 kotlin-cli" to listOf(
            "ERROR", "coverage.jvm_line_pct >= 90: NOT_APPLICABLE", "coverage.jvm_branch_pct >= 75: NOT_APPLICABLE",
            "coverage.web_line_pct >= 90: NOT_APPLICABLE", "coverage.web_branch_pct >= 75: NOT_APPLICABLE",
            "coverage.artifact_age_days <= 14: NOT_APPLICABLE", "flake-rate-v2.flake_pct <= 5: UNMEASURED",
        ),
        "tests.v2 kotlin-service" to listOf(
            "PASS", "coverage.jvm_line_pct >= 90: HOLDS at 94", "coverage.jvm_branch_pct >= 75: HOLDS at 80",
            "coverage.web_line_pct >= 90: HOLDS at 92", "coverage.web_branch_pct >= 75: HOLDS at 80",
            "coverage.artifact_age_days <= 14: HOLDS at 2", "flake-rate-v2.flake_pct <= 5: HOLDS at 2.5",
        ),
        "tests.v2 neglected" to listOf(
            "ERROR", "coverage.jvm_line_pct >= 90: NOT_APPLICABLE", "coverage.jvm_branch_pct >= 75: NOT_APPLICABLE",
            "coverage.web_line_pct >= 90: NOT_APPLICABLE", "coverage.web_branch_pct >= 75: NOT_APPLICABLE",
            "coverage.artifact_age_days <= 14: NOT_APPLICABLE", "flake-rate-v2.flake_pct <= 5: UNMEASURED",
        ),
        "tests.v2 slow-ci" to listOf(
            "FAIL", "coverage.jvm_line_pct >= 90: UNMEASURED", "coverage.jvm_branch_pct >= 75: UNMEASURED",
            "coverage.web_line_pct >= 90: BREAKS at 25", "coverage.web_branch_pct >= 75: UNMEASURED",
            "coverage.artifact_age_days <= 14: HOLDS at 2", "flake-rate-v2.flake_pct <= 5: BREAKS at 8",
        ),
        "tests.v2 suppressed" to listOf(
            "ERROR", "coverage.jvm_line_pct >= 90: NOT_APPLICABLE", "coverage.jvm_branch_pct >= 75: NOT_APPLICABLE",
            "coverage.web_line_pct >= 90: NOT_APPLICABLE", "coverage.web_branch_pct >= 75: NOT_APPLICABLE",
            "coverage.artifact_age_days <= 14: NOT_APPLICABLE", "flake-rate-v2.flake_pct <= 5: UNMEASURED",
        ),
    )

    private fun ref(repo: String) = RepoRef.of("https://github.com/liveweird/$repo")

    private fun decided(pack: Pack, repo: String): List<String> {
        val workspace = Workspace { DirectoryTree(TestGit.fixture(repo)) }
        val plan = Planner(Goldens.catalog(repo)).plan(listOf(ref(repo)), listOf(pack.id))
        val assessor = Assessor(CheckRuntime(Duration.ofSeconds(5)), "9.9.9", GoldenAnswers.clock, workspace) { RunId("golden") }
        val result = assessor.run(plan).results.single()
        return listOf(result.verdict.name) +
            result.thresholds.map { "${it.threshold}: ${it.outcome}" + (it.value?.let { value -> " at ${value.plain()}" } ?: "") }
    }

    @Test
    fun `every golden is what its check measures on its fixture repo`() {
        val drifted = Goldens.pairs().filter { Files.readString(Goldens.root.resolve(it.path)) != Goldens.render(it, Goldens.measure(it)) }
        if (drifted.isEmpty()) return
        val first = drifted.first()
        assertEquals(
            Files.readString(Goldens.root.resolve(first.path)),
            Goldens.render(first, Goldens.measure(first)),
            "these goldens are not what their check measures now: ${drifted.joinToString { it.path }}. After a change that is meant, " +
                "run ./gradlew :core:updateGoldens and review the diff; a released pack that now decides differently is a material " +
                "change (DESIGN.md §5.3). The first, expected then actual:",
        )
    }

    @Test
    fun `every check has a golden, every fixture repo is used, and nothing else is kept with the goldens`() {
        val pairs = Goldens.pairs()
        assertEquals(Goldens.checkIds(), pairs.map { it.check }.distinct(), "every check has a golden, and no golden is of another check")
        assertEquals(Goldens.repos(), pairs.map { it.repo }.distinct().sorted(), "every golden is of a fixture repo; every repo has one")
        assertEquals(emptyList(), Goldens.strays(), "only <check>/<repo>.json files belong in fixtures/expected")
    }

    @Test
    fun `every check a pack holds to a bar has a fixture repo that keeps its bars and one that breaks one`() {
        val pairs = Goldens.pairs()
        for ((pack, check) in PackManifests.builtIn().flatMap { pack -> pack.checks.map { pack to it } }) {
            val bars = pack.thresholds.filter { it.measurement.check == check }
            if (bars.isEmpty()) continue
            val view = Pack(pack.id, pack.dimension, pack.status, listOf(check), bars)
            val outcomes = pairs.filter { it.check == check.value }.associate { pair ->
                val result = CheckResult(check, Goldens.measure(pair), 0)
                pair.repo to Evaluator.evaluate(ref(pair.repo), view, listOf(result)).thresholds.map { it.outcome }
            }
            val keeps = outcomes.values.any { held -> held.all { it == ThresholdOutcome.HOLDS } }
            assertTrue(keeps, "${pack.id} $check: no fixture repo keeps its bars: $outcomes")
            assertTrue(outcomes.values.any { ThresholdOutcome.BREAKS in it }, "${pack.id} $check: no fixture repo breaks one: $outcomes")
        }
    }

    @Test
    fun `what the released packs decide about the fixture repos is pinned`() {
        val actual = PackManifests.builtIn().filter { it.status != PackStatus.INCUBATING }.flatMap { pack ->
            Goldens.repos().map { repo -> "${pack.id} $repo" to decided(pack, repo) }
        }.toMap()
        assertEquals(releasedVerdicts, actual, "a released pack decides differently: a material change, never a fixup of this table (D2)")
    }

    @Test
    fun `the updater writes what the test compares, adds a pair it is given and refuses a name it does not know`() {
        val root = Files.createTempDirectory("anubis-goldens")
        try {
            updates(root)
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    private fun updates(root: Path) {
        val name = "doc-references/docs-only"
        val written = root.resolve("$name.json")
        val committed = Goldens.root.resolve("$name.json")

        val added = Goldens.update(root, listOf(name))
        assertEquals(listOf("added $name.json", "1 golden(s) in $root: 0 unchanged, 0 updated, 1 added"), added)
        assertEquals(Files.readString(committed), Files.readString(written))
        assertEquals(listOf(GoldenPair("doc-references", "docs-only")), Goldens.pairs(root))
        assertEquals(emptyList(), Goldens.strays(root))

        Files.writeString(written, "edited by hand\n")
        val rewritten = Goldens.update(root, emptyList())
        assertEquals(listOf("updated $name.json", "1 golden(s) in $root: 0 unchanged, 1 updated, 0 added"), rewritten)
        assertEquals(Files.readString(committed), Files.readString(written))
        val again = Goldens.update(root, listOf(name))
        assertEquals(listOf("unchanged $name.json", "1 golden(s) in $root: 1 unchanged, 0 updated, 0 added"), again)

        for (unknown in listOf("nothing/docs-only", "doc-references/nothing", "doc-references", "doc-references/docs-only/more")) {
            val refused = assertFailsWith<IllegalArgumentException> { Goldens.update(root, listOf(unknown)) }
            assertTrue(refused.message.orEmpty().startsWith("'$unknown' is not <check>/<repo>; checks: "), refused.message)
            assertTrue("doc-references" in refused.message.orEmpty() && "docs-only" in refused.message.orEmpty(), refused.message)
        }
        assertEquals(listOf(GoldenPair("doc-references", "docs-only")), Goldens.pairs(root))
    }
}
