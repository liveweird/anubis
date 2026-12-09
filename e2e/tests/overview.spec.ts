import { expect, login, test } from "./helpers.ts";

// What the overview reads (core/src/test/kotlin/SeedStore.kt): the newest KEPT result of every pair, whichever run kept it. Run 4 is a
// partial due run that keeps only widgets/docs.v1, so the other three pairs' latest results are run 3's.
//   odd name/tests.v1   Pass, score 100, up from 75 (run 3)       odd name/conv.v1   Fail, score 50, no change from 50 (run 3)
//   widgets/docs.v1     Fail, score 25, down from 50 (run 4)      widgets/api.v1     Not applicable, no score, no arrow (run 3)
// A run's finish time is its start plus 9.25 seconds: the datetime of a cell is exact, its relative age is never asserted.
const RUN_3_AT = "2026-12-03T10:00:09.250Z";
const RUN_4_AT = "2026-12-04T10:00:09.250Z";

test("the overview shows the latest result of every repo and pack, whichever run kept it", async ({ page }) => {
  await login(page, "/");
  await expect(page.getByRole("heading", { name: "Overview", level: 1 })).toBeVisible();
  await expect(page).toHaveURL(/\/$/);

  const matrix = page.getByRole("table", { name: "Latest results by repo and pack" });
  // The columns are the packs, sorted; the rows are the repos, sorted by name.
  const headers = matrix.getByRole("columnheader");
  await expect(headers).toHaveText(["Repo", "api.v1", "conv.v1", "docs.v1", "tests.v1"]);
  const rows = matrix.getByRole("row");
  await expect(rows).toHaveCount(3);
  const oddName = rows.nth(1);
  const widgets = rows.nth(2);
  await expect(oddName.getByRole("rowheader")).toContainText("odd name");
  await expect(oddName.getByRole("rowheader")).toContainText("https://github.com/acme/odd name");
  await expect(widgets.getByRole("rowheader")).toContainText("widgets");
  await expect(widgets.getByRole("rowheader")).toContainText("https://github.com/acme/widgets");

  // Cells, in the order of the columns: api.v1, conv.v1, docs.v1, tests.v1.
  const oddCells = oddName.getByRole("cell");
  const widgetCells = widgets.getByRole("cell");
  await expect(oddCells).toHaveCount(4);
  await expect(widgetCells).toHaveCount(4);

  // Rising: Pass, 100, up from 75, kept by run 3.
  await expect(oddCells.nth(3)).toContainText("Pass");
  await expect(oddCells.nth(3)).toContainText("Score 100");
  await expect(oddCells.nth(3).getByRole("img", { name: "+25 since last" })).toBeVisible();
  await expect(oddCells.nth(3).locator("time")).toHaveAttribute("datetime", RUN_3_AT);
  // Level: Fail (the ratchet is over), 50, the same as before.
  await expect(oddCells.nth(1)).toContainText("Fail");
  await expect(oddCells.nth(1)).toContainText("Score 50");
  await expect(oddCells.nth(1).getByRole("img", { name: "no change since last" })).toBeVisible();
  await expect(oddCells.nth(1).locator("time")).toHaveAttribute("datetime", RUN_3_AT);
  // Falling: Fail, 25, down from 50, kept by the newest run, which kept this one result only.
  await expect(widgetCells.nth(2)).toContainText("Fail");
  await expect(widgetCells.nth(2)).toContainText("Score 25");
  await expect(widgetCells.nth(2).getByRole("img", { name: "−25 since last" })).toBeVisible();
  await expect(widgetCells.nth(2).locator("time")).toHaveAttribute("datetime", RUN_4_AT);
  // No score: a verdict, no arrow, still kept by run 3.
  await expect(widgetCells.nth(0)).toContainText("Not applicable");
  await expect(widgetCells.nth(0)).toContainText("No score");
  await expect(widgetCells.nth(0).getByRole("img")).toHaveCount(0);
  await expect(widgetCells.nth(0).locator("time")).toHaveAttribute("datetime", RUN_3_AT);

  // A pair nobody kept is an empty cell that says so to a screen reader, and has no link.
  for (const empty of [oddCells.nth(0), oddCells.nth(2), widgetCells.nth(1), widgetCells.nth(3)]) {
    await expect(empty).toHaveText("—No kept result");
    await expect(empty.getByRole("link")).toHaveCount(0);
    await expect(empty.locator("time")).toHaveCount(0);
  }
});

test("the overview says the runner is well, in one line above the matrix", async ({ page }) => {
  await login(page, "/");
  const matrix = page.getByRole("table", { name: "Latest results by repo and pack" });
  await expect(matrix).toBeVisible();

  // The seed (SeedStore.kt) records the attempts against the clock of the run: a due run 35 minutes ago, a sweep attempt 30 minutes ago
  // and the sweep that kept e2e-run-2 (four results) 3 hours ago. The ages are never asserted exactly (the stack may wait a while before a spec runs): only that they are a span.
  const line = page.getByRole("status").filter({ hasText: "Runner:" });
  await expect(line).toHaveText(/^Runner: due run (\d+ (minutes?|hours?) ago|this minute) · sweep \d+ hours? ago \(4 results\)$/);
  await expect(page.getByRole("alert")).toHaveCount(0);

  const lineBox = await line.boundingBox();
  const matrixBox = await matrix.boundingBox();
  expect(lineBox?.y).toBeLessThan(matrixBox?.y ?? 0);
});

test("an overview cell opens its result's card in the run that kept it", async ({ page }) => {
  await login(page, "/");
  // The newest run's own result.
  await page.getByRole("link", { name: "Score 25, widgets, docs.v1: open the result" }).click();
  await expect(page).toHaveURL(/\/runs\/e2e-run-4#widgets\/docs\.v1$/);
  await expect(page.getByRole("heading", { name: "Run e2e-run-4", level: 1 })).toBeVisible();
  const docs = page.getByRole("article", { name: "widgets/docs.v1" });
  await expect(docs.getByRole("button", { name: "widgets/docs.v1" })).toHaveAttribute("aria-expanded", "true");
  await expect(docs).toContainText("Score 25");
  await expect(docs).toContainText("−25 since last");

  // A result an older run kept: the run that holds it, not the newest. The name has a space, so the fragment carries it encoded.
  await page.getByRole("navigation", { name: "Main" }).getByRole("link", { name: "Overview", exact: true }).click();
  await page.getByRole("link", { name: "Score 100, odd name, tests.v1: open the result" }).click();
  await expect(page).toHaveURL(/\/runs\/e2e-run-3#odd(%20| )name\/tests\.v1$/);
  await expect(page.getByRole("heading", { name: "Run e2e-run-3", level: 1 })).toBeVisible();
  const tests = page.getByRole("article", { name: "odd name/tests.v1" });
  await expect(tests.getByRole("button", { name: "odd name/tests.v1" })).toHaveAttribute("aria-expanded", "true");
  await expect(tests).toContainText("Score 100");
  await expect(tests).toContainText("+25 since last");
  // Only the addressed card is open.
  await expect(page.getByRole("article", { name: "widgets/docs.v1" }).getByRole("button")).toHaveAttribute("aria-expanded", "false");
});

test("a pair's trend page charts its scores and lists its results newest first", async ({ page }) => {
  await login(page, "/");
  await page.getByRole("link", { name: "widgets, docs.v1: trend" }).click();
  await expect(page).toHaveURL(/\/trend\?repo=https%3A%2F%2Fgithub\.com%2Facme%2Fwidgets&pack=docs\.v1$/);
  await expect(page.getByRole("heading", { name: "widgets · docs.v1", level: 1 })).toBeVisible();
  await expect(page.getByText("https://github.com/acme/widgets", { exact: true })).toBeVisible();

  // The chart says its values in words and draws a line.
  const chart = page.getByRole("img", { name: "widgets · docs.v1: Trend of 4 values: first 100, last 25, lowest 25, highest 100" });
  await expect(chart).toBeVisible();
  await expect(chart.locator("svg").first()).toBeAttached();

  // Every kept result, newest first: the falling score read from the top.
  const rows = page.getByRole("table", { name: "Kept results of widgets, docs.v1" }).getByRole("row");
  await expect(rows).toHaveCount(5);
  await expect(rows.nth(0).getByRole("columnheader")).toHaveText(["Finished", "Verdict", "Score", "Commit"]);
  const expected = [
    ["2026-12-04 10:00 UTC", "Fail", "25"],
    ["2026-12-03 10:00 UTC", "Fail", "50"],
    ["2026-12-02 10:00 UTC", "Fail", "75"],
    ["2026-12-01 10:00 UTC", "Pass", "100"],
  ];
  for (const [index, [finished, verdict, score]] of expected.entries()) {
    const row = rows.nth(index + 1);
    await expect(row.getByRole("rowheader")).toHaveText(finished);
    await expect(row.getByRole("cell").nth(0)).toHaveText(verdict);
    await expect(row.getByRole("cell").nth(1)).toHaveText(score);
    await expect(row.getByRole("cell").nth(2)).toHaveText("1f0c2a9");
  }
  await expect(page.getByText("4 results", { exact: true })).toBeVisible();

  // A row's date opens the card in its run.
  await rows.nth(2).getByRole("link", { name: "2026-12-03 10:00 UTC" }).click();
  await expect(page).toHaveURL(/\/runs\/e2e-run-3#widgets\/docs\.v1$/);
  await expect(page.getByRole("article", { name: "widgets/docs.v1" })).toContainText("Score 50");

  // An address with a space travels in the query and comes back whole.
  await page.getByRole("navigation", { name: "Main" }).getByRole("link", { name: "Overview", exact: true }).click();
  await page.getByRole("link", { name: "odd name, tests.v1: trend" }).click();
  await expect(page.getByRole("heading", { name: "odd name · tests.v1", level: 1 })).toBeVisible();
  await expect(page.getByText("https://github.com/acme/odd name", { exact: true })).toBeVisible();
  await expect(page.getByRole("img", { name: "odd name · tests.v1: Trend of 3 values: first 50, last 100, lowest 50, highest 100" })).toBeVisible();
  const oddRows = page.getByRole("table", { name: "Kept results of odd name, tests.v1" }).getByRole("row");
  await expect(oddRows).toHaveCount(4);
  await expect(oddRows.nth(1)).toContainText("2026-12-03 10:00 UTC");
  await expect(oddRows.nth(1)).toContainText("Pass");
  await expect(oddRows.nth(3)).toContainText("2026-12-01 10:00 UTC");
  await expect(page.getByText("3 results", { exact: true })).toBeVisible();
});

test("a ratchet pair's trend page lists the baselines a person re-accepted, and a pair with none lists no section", async ({ page }) => {
  await login(page, "/");
  await page.getByRole("link", { name: "odd name, conv.v1: trend" }).click();
  await expect(page.getByRole("heading", { name: "odd name · conv.v1", level: 1 })).toBeVisible();

  await expect(page.getByRole("heading", { name: "Accepted baselines", level: 2 })).toBeVisible();
  const accepted = page.getByRole("table", { name: "Accepted baselines of odd name, conv.v1" });
  await expect(accepted.getByRole("row").nth(0).getByRole("columnheader")).toHaveText(["Accepted", "Measurement", "Baseline", "Reason"]);
  await expect(accepted.getByRole("row")).toHaveCount(2);
  const row = accepted.getByRole("row").nth(1);
  await expect(row.getByRole("rowheader")).toHaveText("2026-12-05 09:30 UTC");
  await expect(row.getByRole("cell").nth(0)).toHaveText("suppressions · count");
  await expect(row.getByRole("cell").nth(1)).toHaveText("8 → 10");
  await expect(row.getByRole("cell").nth(2)).toHaveText("two new suppressions in src/D.kt and src/E.kt, each with its comment");

  // A pair nobody re-accepted has no such section.
  await page.getByRole("navigation", { name: "Main" }).getByRole("link", { name: "Overview", exact: true }).click();
  await page.getByRole("link", { name: "widgets, docs.v1: trend" }).click();
  await expect(page.getByRole("heading", { name: "widgets · docs.v1", level: 1 })).toBeVisible();
  await expect(page.getByRole("heading", { name: "Accepted baselines" })).toHaveCount(0);
});

test("the navigation moves between the overview and the runs", async ({ page }) => {
  await login(page, "/");
  const nav = page.getByRole("navigation", { name: "Main" });
  const overview = nav.getByRole("link", { name: "Overview", exact: true });
  const runs = nav.getByRole("link", { name: "Runs", exact: true });
  await expect(overview).toHaveAttribute("aria-current", "page");
  await expect(runs).not.toHaveAttribute("aria-current", "page");

  await runs.click();
  await expect(page).toHaveURL(/\/runs$/);
  await expect(page.getByRole("heading", { name: "Runs", level: 1 })).toBeVisible();
  await expect(runs).toHaveAttribute("aria-current", "page");
  await expect(overview).not.toHaveAttribute("aria-current", "page");

  await overview.click();
  await expect(page).toHaveURL(/\/$/);
  await expect(page.getByRole("heading", { name: "Overview", level: 1 })).toBeVisible();
  await expect(overview).toHaveAttribute("aria-current", "page");

  // A pair's trend page belongs to the overview.
  await page.getByRole("link", { name: "widgets, docs.v1: trend" }).click();
  await expect(page.getByRole("heading", { name: "widgets · docs.v1", level: 1 })).toBeVisible();
  await expect(overview).toHaveAttribute("aria-current", "page");
  await expect(runs).not.toHaveAttribute("aria-current", "page");
});
