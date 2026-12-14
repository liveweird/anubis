// Read-API bodies the page tests answer with (the shapes of server/src/main/resources/openapi/documentation.yaml).

import type { Overview, OverviewCell, PairTrend, ScorePoint } from "../api/overview";
import type { PackDetail, PackList, PackSummary } from "../api/packs";
import type { RunnerAttempt, RunnerHealth, RunnerKind } from "../api/runner";
import type { Acceptance, History, ResultDetail, ResultSummary, Run, RunPage, RunSummary } from "../api/runs";

export function runSummary(overrides: Partial<RunSummary> = {}): RunSummary {
  return {
    id: "anubis-20261207T100000Z-ab12cd",
    kind: "SWEEP",
    anubisVersion: "0.16.0",
    startedAt: "2026-12-07T10:00:00Z",
    finishedAt: "2026-12-07T10:04:30Z",
    results: 3,
    verdicts: { PASS: 2, FAIL: 1 },
    ...overrides,
  };
}

export function runPage(items: RunSummary[], overrides: Partial<RunPage> = {}): RunPage {
  return { items, page: 1, pageSize: 20, total: items.length, ...overrides };
}

export function resultSummary(overrides: Partial<ResultSummary> = {}): ResultSummary {
  return {
    id: 11,
    repo: "https://github.com/example/hammurabi",
    name: "hammurabi",
    pack: "buildtime.v0",
    verdict: "PASS",
    score: 82,
    previousScore: 85,
    commit: "0123456789abcdef0123456789abcdef01234567",
    detailed: true,
    thresholds: 1,
    breaking: 0,
    ...overrides,
  };
}

export function run(results: ResultSummary[], overrides: Partial<Run> = {}): Run {
  const { id, kind, anubisVersion, startedAt, finishedAt } = runSummary();
  return { id, kind, anubisVersion, startedAt, finishedAt, results, ...overrides };
}

export function resultDetail(result: ResultSummary, overrides: Partial<ResultDetail> = {}): ResultDetail {
  return {
    result,
    thresholds: [
      { ordinal: 0, check: "ci-times", measurement: "p90", kind: "AT_MOST", limit: 600, value: 540, margin: 60, outcome: "HOLDS", reason: null, acceptance: null },
      { ordinal: 1, check: "ci-times", measurement: "spread", kind: "RATCHET", limit: null, value: null, margin: null, outcome: "UNMEASURED", reason: "no baseline yet", acceptance: null },
    ],
    checks: [
      {
        id: "ci-times",
        durationMs: 1250,
        error: null,
        notApplicable: null,
        provenance: { source: "anubis", version: "0.16.0" },
        findingCount: 12,
        findings: [
          { path: "ci.yml", line: 14, severity: "HIGH", message: "job build is slow" },
          { path: "README.md", line: null, severity: "LOW", message: "no CI badge" },
        ],
      },
    ],
    measurements: [
      { check: "ci-times", name: "p90", value: 540, unit: "s", direction: "LOWER_IS_BETTER", baseline: 560, provenance: null },
    ],
    ...overrides,
  };
}

/** A trend whose points carry `values` of the one measurement `ci-times`/`p90`, oldest first. */
export function history(values: number[]): History {
  return {
    items: values.map((value, index) => ({
      resultId: index + 1,
      runId: `run-${index + 1}`,
      at: `2026-12-0${index + 1}T10:00:00Z`,
      verdict: "PASS",
      score: 80,
      commit: null,
      measurements: [{ check: "ci-times", name: "p90", value, unit: "s", direction: "LOWER_IS_BETTER", baseline: null, provenance: null }],
    })),
  };
}

/** One re-acceptance of a ratchet's baseline. */
export function acceptance(overrides: Partial<Acceptance> = {}): Acceptance {
  return {
    id: 1,
    check: "ci-times",
    measurement: "spread",
    oldValue: 5,
    newValue: 8,
    reason: "a new, explained suppression",
    acceptedAt: "2026-12-05T09:30:00.500Z",
    ...overrides,
  };
}

/** One pair's latest kept result with the run that kept it (the overview's cell). */
export function overviewCell(overrides: Partial<OverviewCell> = {}, result: Partial<ResultSummary> = {}): OverviewCell {
  return { runId: "anubis-20261207T100000Z-ab12cd", at: "2026-12-07T10:04:30Z", result: resultSummary(result), ...overrides };
}

export function overview(items: OverviewCell[], overrides: Partial<Overview> = {}): Overview {
  return { items, truncated: false, ...overrides };
}

export function scorePoint(overrides: Partial<ScorePoint> = {}): ScorePoint {
  return {
    resultId: 11,
    runId: "anubis-20261207T100000Z-ab12cd",
    at: "2026-12-07T10:04:30Z",
    verdict: "PASS",
    score: 82,
    commit: "0123456789abcdef0123456789abcdef01234567",
    ...overrides,
  };
}

/** One page of a pair's trend, newest first. */
export function pairTrend(items: ScorePoint[], overrides: Partial<PairTrend> = {}): PairTrend {
  return {
    repo: "https://github.com/example/hammurabi",
    name: "hammurabi",
    pack: "buildtime.v0",
    items,
    acceptances: [],
    page: 1,
    pageSize: 100,
    total: items.length,
    ...overrides,
  };
}

export function problem(status: number, title: string) {
  return { type: "about:blank", title, status, detail: title, instance: "/api/v1/x" };
}

/** One pack version of the catalogue's list. */
export function packSummary(overrides: Partial<PackSummary> = {}): PackSummary {
  return { id: "docs.v1", name: "docs", version: "v1", dimension: "docs", status: "AVAILABLE", newest: true, adoptedBy: [], ...overrides };
}

export function packList(items: PackSummary[]): PackList {
  return { items };
}

/** One pack version's page: a check that applies to Gradle repos with a bound of each kind, and a changelog of two lines. */
export function packDetail(overrides: Partial<PackDetail> = {}): PackDetail {
  return {
    id: "docs.v1",
    name: "docs",
    version: "v1",
    dimension: "docs",
    status: "AVAILABLE",
    newest: true,
    description: "docs.v1 (DESIGN.md M2-6a): the Markdown a repo keeps\ntells the truth.\n\nA doc names another repo's file with its repo.",
    checks: [
      {
        id: "doc-references",
        measures: ["broken_refs", "refs"],
        appliesTo: [],
        thresholds: [{ measurement: "broken_refs", kind: "AT_MOST", limit: 0 }],
        guidance: "### What Anubis reads\n\nEvery Markdown file of the repo, and `docs/guide.md` first.\n\n- fix the **broken** links",
      },
      {
        id: "gradle-update-gap",
        measures: ["libyears"],
        appliesTo: ["gradle", "kotlin"],
        thresholds: [
          { measurement: "coverage_pct", kind: "AT_LEAST", limit: 36000 },
          { measurement: "libyears", kind: "RATCHET", limit: null },
        ],
        guidance: null,
      },
    ],
    changelog: ["v1: initial (material)", "v1: available (non-material)"],
    adoptedBy: [],
    versions: [],
    ...overrides,
  };
}

/** One attempt of the runner, a due run that kept nothing unless a test says. */
export function runnerAttempt(overrides: Partial<RunnerAttempt> = {}): RunnerAttempt {
  return {
    startedAt: "2026-12-08T11:48:00Z",
    finishedAt: "2026-12-08T11:48:03Z",
    exitCode: 0,
    results: 0,
    runId: null,
    note: "nothing due",
    trouble: false,
    sweepHours: null,
    intervalSeconds: null,
    ...overrides,
  };
}

/** What the attempts of one kind say: none at all unless a test gives them. */
export function runnerKind(overrides: Partial<RunnerKind> = {}): RunnerKind {
  return { newest: null, consecutiveErrors: 0, newestKept: null, ...overrides };
}

/** A healthy runner at 2026-12-08 12:00 UTC: a due run 12 minutes ago, a sweep attempt too, and the sweep kept 3 hours ago with 40 results. */
export function runnerHealth(overrides: Partial<RunnerHealth> = {}): RunnerHealth {
  return {
    status: "OK",
    reasons: [],
    now: "2026-12-08T12:00:00Z",
    due: runnerKind({ newest: runnerAttempt() }),
    sweep: runnerKind({
      newest: runnerAttempt({ note: "sweep skipped: the last kept sweep is 3 h old" }),
      newestKept: runnerAttempt({ startedAt: "2026-12-08T09:00:00Z", finishedAt: "2026-12-08T09:04:00Z", results: 40, runId: "sweep-1", note: null }),
    }),
    sweepHours: 24,
    intervalSeconds: 3600,
    ...overrides,
  };
}
