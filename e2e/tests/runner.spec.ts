import { runnerExec, runnerStatus, startRunner, STUB_URL } from "../stack.ts";
import { expect, login, test } from "./helpers.ts";

// The real runner container (ops/schedule/compose.yaml, started by `scripts/schedule.sh up` in stack.ts) against a stub Toadie
// (stub-toadie/server.mjs), on the suite's own store, which it adds to: this file runs in its own Playwright project AFTER every other
// spec (playwright.config.ts), so the seeded numbers they assert were read before the runner added a run, a known pair and an attempt.
//
// What the stub says is due (stub-toadie/server.mjs): conventions.v1 for two records, ADR-9001 (entity 901) and ADR-9002 (entity 902),
// of one repo on a host no resolver answers, so the run reads nothing: every threshold is unmeasured and the result is an ERROR, which is
// still a whole run (a git over https, as the runner's hermetic git speaks, cannot be given a repo from a file or a stub, and a test
// reaches no GitHub). docs.v1 and deps.v1 are answered 403 (the key is not bound to them): the runner skips them, as it does the real
// Toadie's; the other five packs have nothing due, and the incubating ones (complexity.v1, deps.v2, buildtime.v2) are not polled. The daily sweep is switched off
// (stack.ts): it would fetch the eight repos of targets.yaml from GitHub.
const RUN_ID = /^anubis-\d{8}T\d{6}Z-[0-9a-f]{6}$/;
const PACKS_POLLED = ["buildtime.v0", "buildtime.v1", "conventions.v1", "deps.v1", "docs.v1", "docs.v2", "docs.v3", "tests.v1", "tests.v2"];

interface Row {
  rule: string;
  checkId: string;
  entity: { id?: number; repository?: string };
  verdict: string;
  checkedAt: number;
  message?: string;
}

interface Received {
  polls: { checkId: string; status: number; items?: number }[];
  reports: { runId: string; results: Row[]; outcomes: string[] }[];
  rejected: unknown[];
}

/** What the stub Toadie has seen so far. */
async function received(): Promise<Received> {
  const answer = await fetch(`${STUB_URL}/received`);
  return (await answer.json()) as Received;
}

/** The one report the runner's first run sends, once it has (the run is kept in the store BEFORE its rows are reported). */
async function firstReport(): Promise<Received["reports"][number]> {
  await expect.poll(async () => (await received()).reports.length, { timeout: 120_000, intervals: [1_000] }).toBeGreaterThan(0);
  const { reports } = await received();
  return reports[0];
}

// One run of the runner for the whole file, in this order: each test reads what the one before it waited for. No retry: a retry would run
// `beforeAll` again, add a second due run to the store and fail the counts below, hiding the first failure.
test.describe.configure({ mode: "serial", retries: 0 });

test.beforeAll(async () => {
  // The runner's image is built here (the Dockerfile's runner stage: minutes cold), and its first run starts at once.
  test.setTimeout(20 * 60_000);
  startRunner();
  // The stub enforces the key: a call with none is turned away (401), and that is the only call it will have turned away.
  const keyless = await fetch(`${STUB_URL}/integration/conformance/v1/due?checkId=conventions.v1`);
  expect(keyless.status).toBe(401);
});

test("the runner container polls Toadie with the key it mounts and reports its due rows", async () => {
  test.setTimeout(180_000); // the wait for the first report below is 120 s
  const report = await firstReport();
  const seen = await received();

  // The key (a throwaway file the stub reads too) was accepted on every call: the only call turned away is beforeAll's keyless one.
  expect(seen.rejected).toEqual([{ method: "GET", path: "/integration/conformance/v1/due" }]);
  // Every pack that is not incubating was polled once; the three the key is not bound to were answered 403, conventions.v1 had two records due.
  expect(seen.polls.map((poll) => poll.checkId).sort()).toEqual(PACKS_POLLED);
  expect(seen.polls.filter((poll) => poll.status === 403).map((poll) => poll.checkId).sort()).toEqual(["deps.v1", "docs.v1", "docs.v2"]);
  expect(seen.polls.find((poll) => poll.checkId === "conventions.v1")?.items).toBe(2);

  // One report of one run: a row per record due, by the entity's id, as 6.9 says, and Toadie stored both.
  expect(seen.reports).toHaveLength(1);
  expect(report.runId).toMatch(RUN_ID);
  expect(report.results.map((row) => [row.rule, row.checkId, row.entity])).toEqual([
    ["ADR-9001", "conventions.v1", { id: 901 }],
    ["ADR-9002", "conventions.v1", { id: 902 }],
  ]);
  for (const row of report.results) {
    expect(row.verdict).toBe("ERROR");
    expect(Math.abs(Date.now() - row.checkedAt)).toBeLessThan(10 * 60_000);
    expect(row.message).toContain("not measured");
  }
  expect(report.outcomes).toEqual(["ACCEPTED", "ACCEPTED"]);

  // The two files reach the container with the mode the script demanded of them, which the CLI demands again: owner-only.
  expect(runnerExec(["stat", "-c", "%a", "/run/secrets/toadie-report.key", "/run/secrets/github.token"]).trim().split("\n")).toEqual(["600", "600"]);
});

test("the loop starts its run at once and, with the sweep off, runs nothing else", async () => {
  await firstReport();
  await expect.poll(() => runnerStatus(), { timeout: 60_000, intervals: [2_000] }).toContain("=== exit 3");
  const status = runnerStatus();
  expect(status).toContain("anubis-due started: the first run in 0s, then every 3600s");
  expect(status).toContain("schedule: the last run exited 3 at "); // an ERROR result and no FAIL: the loop's one and only run so far
  expect(status).not.toContain("--all"); // no sweep header
  expect(status).not.toMatch(/stopped|refusing to run|older than the floor/);
});

test("the report app shows the run the runner kept, the pairs it learned and a runner that is well", async ({ page }) => {
  const { runId } = await firstReport();

  // The runs list: the new run on top (a due run, one result, an error), the four seeded ones under it.
  await login(page, "/runs");
  const rows = page.getByRole("table", { name: "Kept runs" }).getByRole("row");
  await expect(rows).toHaveCount(6);
  await expect(rows.nth(1)).toContainText("Due");
  await expect(rows.nth(1)).toContainText("1 Error");
  await expect(page.getByText("5 runs")).toBeVisible();
  await rows.nth(1).getByRole("link").click();
  await expect(page).toHaveURL(new RegExp(`/runs/${runId}$`));
  await expect(page.getByRole("heading", { name: `Run ${runId}`, level: 1 })).toBeVisible();
  const card = page.getByRole("article", { name: "e2e-fixture/conventions.v1" });
  await expect(card).toContainText("Error");

  // The overview: the runner line is well (one error is no pattern: three in a row make it fail) and the matrix has the new repo.
  await page.getByRole("navigation", { name: "Main" }).getByRole("link", { name: "Overview", exact: true }).click();
  const line = page.getByRole("status").filter({ hasText: "Runner:" });
  await expect(line).toHaveText(/^Runner: due run (this minute|\d+ minutes? ago) · sweep off$/);
  await expect(page.getByRole("alert")).toHaveCount(0);
  const matrix = page.getByRole("table", { name: "Latest results by repo and pack" });
  await expect(matrix.getByRole("row")).toHaveCount(4);
  await expect(matrix.getByRole("row", { name: /e2e-fixture/ })).toContainText("Error");

  // The catalogue: the runner remembered the records Toadie listed, so the pack says who adopted it.
  await page.getByRole("navigation", { name: "Main" }).getByRole("link", { name: "Packs", exact: true }).click();
  const conventions = page.getByRole("table", { name: "Versions of conventions" }).getByRole("row").nth(1);
  await expect(conventions.getByRole("cell").nth(2)).toHaveText("ADR-9001, ADR-9002");
});
