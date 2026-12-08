import { APP_PASSWORD } from "../stack.ts";
import { accountButton, expect, FULL_RUN, login, NEWEST_RUN, signInButton, submitSignIn, test } from "./helpers.ts";

// What the seed keeps (core/src/test/kotlin/SeedStore.kt): four runs a day apart; the first three keep the same four results, the
// fourth (a partial due run) keeps only widgets/docs.v1. The report tests read run 3, the newest run that holds all four.
//   widgets/docs.v1     score 100, 75, 50, 25   a falling score; coverage_pct 92, 85, 70, 65 (higher is better)
//   widgets/api.v1      no score            the pack applies to nothing
//   odd name/tests.v1   score 50, 75, 100   a rising score; line_pct 70, 82, 88
//   odd name/conv.v1    score 50, 50, 50    a ratchet on the suppression count 9, 8, 10 (lower is better); 3, 1, 2 findings

test("the runs list shows the seeded runs, newest first", async ({ page }) => {
  await login(page);
  const rows = page.getByRole("table", { name: "Kept runs" }).getByRole("row");
  // The header row, then one row per run.
  await expect(rows).toHaveCount(5);
  await expect(rows.nth(1)).toContainText("2026-12-04 10:00 UTC");
  await expect(rows.nth(2)).toContainText("2026-12-03 10:00 UTC");
  await expect(rows.nth(3)).toContainText("2026-12-02 10:00 UTC");
  await expect(rows.nth(4)).toContainText("2026-12-01 10:00 UTC");
  await expect(rows.nth(1)).toContainText("Due");
  await expect(rows.nth(3)).toContainText("Sweep");
  // The newest run is a partial due run: its one result fails.
  await expect(rows.nth(1)).toContainText("1 Fail");
  await expect(rows.nth(1)).not.toContainText("Pass");
  // The run before it holds all four: one passing result, two failing, one that does not apply.
  await expect(rows.nth(2)).toContainText("1 Pass");
  await expect(rows.nth(2)).toContainText("2 Fail");
  await expect(rows.nth(2)).toContainText("1 Not applicable");
  await expect(page.getByText("4 runs")).toBeVisible();

  await rows.nth(1).getByRole("link").click();
  await expect(page).toHaveURL(new RegExp(`/runs/${NEWEST_RUN}$`));
  await expect(page.getByRole("heading", { name: `Run ${NEWEST_RUN}`, level: 1 })).toBeVisible();
});

test("a run's report has a card per result with its verdict, score and delta", async ({ page }) => {
  await login(page, `/runs/${FULL_RUN}`);
  const cards = page.getByRole("group", { name: "Results of this run" }).getByRole("article");
  await expect(cards).toHaveCount(4);

  const docs = page.getByRole("article", { name: "widgets/docs.v1" });
  await expect(docs).toContainText("Fail");
  await expect(docs).toContainText("Score 50");
  await expect(docs).toContainText("−25 since last");
  await expect(docs).toContainText("Commit 1f0c2a9");

  const tests = page.getByRole("article", { name: "odd name/tests.v1" });
  await expect(tests).toContainText("Pass");
  await expect(tests).toContainText("Score 100");
  await expect(tests).toContainText("+25 since last");

  const conventions = page.getByRole("article", { name: "odd name/conv.v1" });
  await expect(conventions).toContainText("Score 50");
  await expect(conventions).toContainText("no change since last");

  // A pack that applies to nothing has a verdict and no score, so no change to tell either.
  const api = page.getByRole("article", { name: "widgets/api.v1" });
  await expect(api).toContainText("Not applicable");
  await expect(api).toContainText("No score");
  await expect(api).not.toContainText("since last");
});

test("opening a card shows its thresholds with their margins and a three-point sparkline", async ({ page }) => {
  await login(page, `/runs/${FULL_RUN}`);
  const card = page.getByRole("article", { name: "widgets/docs.v1" });
  await card.getByRole("button", { name: "widgets/docs.v1" }).click();
  await expect(card.getByRole("button", { name: "widgets/docs.v1" })).toHaveAttribute("aria-expanded", "true");

  const thresholds = card.getByRole("table", { name: "Thresholds of widgets/docs.v1" });
  const coverage = thresholds.getByRole("row", { name: /docs · coverage_pct/ });
  await expect(coverage).toContainText("at least");
  await expect(coverage.getByRole("cell").nth(1)).toHaveText("80");
  await expect(coverage.getByRole("cell").nth(2)).toHaveText("70");
  await expect(coverage.getByRole("cell").nth(3)).toHaveText("−10");
  await expect(coverage).toContainText("Breaks");
  const links = thresholds.getByRole("row", { name: /docs · link_pct/ });
  await expect(links.getByRole("cell").nth(3)).toHaveText("3");
  await expect(links).toContainText("Holds");
  const broken = thresholds.getByRole("row", { name: /docs · broken_links/ });
  await expect(broken).toContainText("at most");
  await expect(broken.getByRole("cell").nth(3)).toHaveText("−3");

  const measurements = card.getByRole("table", { name: "Measurements of widgets/docs.v1" });
  const measured = measurements.getByRole("row", { name: /docs · coverage_pct/ });
  await expect(measured).toContainText("70 pct");
  await expect(measured).toContainText("−15 (worse)");
  // The sparkline reads the three kept values of this repo and pack, oldest first, and says them in words.
  const sparkline = measured.getByRole("img", { name: "Trend of 3 values: first 92, last 70, lowest 70, highest 92" });
  await expect(sparkline).toBeVisible();
  await expect(sparkline.locator("svg path").first()).toBeAttached();
});

test("a ratchet card shows its baseline, its change and its findings", async ({ page }) => {
  await login(page, `/runs/${FULL_RUN}`);
  const card = page.getByRole("article", { name: "odd name/conv.v1" });
  await card.getByRole("button", { name: "odd name/conv.v1" }).click();

  // The accepted baseline moved 9 -> 8 in the second run; the third run's count 10 is over it.
  const ratchet = card.getByRole("table", { name: "Thresholds of odd name/conv.v1" }).getByRole("row", { name: /suppressions · count/ });
  await expect(ratchet).toContainText("ratchet");
  await expect(ratchet.getByRole("cell").nth(1)).toHaveText("8");
  await expect(ratchet.getByRole("cell").nth(2)).toHaveText("10");
  await expect(ratchet.getByRole("cell").nth(3)).toHaveText("−2");
  await expect(ratchet).toContainText("Breaks");
  const count = card.getByRole("table", { name: "Measurements of odd name/conv.v1" }).getByRole("row", { name: /suppressions · count/ });
  await expect(count).toContainText("10 count");
  await expect(count).toContainText("+2 (worse)");
  await expect(count.getByRole("img", { name: "Trend of 3 values: first 9, last 10, lowest 8, highest 10" })).toBeVisible();

  await expect(card.getByText("2 of 2 kept")).toBeVisible();
  await expect(card.getByRole("list", { name: "Findings of suppressions" })).toContainText("src/D.kt:8");
  await expect(card.getByRole("list", { name: "Findings of suppressions" })).toContainText("a suppression added since the baseline");
});

test("a deep link opened signed out lands on its card, opened and in view, after signing in", async ({ page }) => {
  // A short window, so the card is below the fold until the page scrolls to it. The name has a space: the address carries it encoded.
  await page.setViewportSize({ width: 1280, height: 360 });
  await page.goto(`/runs/${FULL_RUN}#odd name/tests.v1`);
  await expect(signInButton(page)).toBeVisible();
  await expect(page).toHaveURL(/\/login$/);

  await submitSignIn(page, APP_PASSWORD);
  await expect(accountButton(page)).toBeVisible();
  await expect(page).toHaveURL(new RegExp(`/runs/${FULL_RUN}#odd(%20| )name/tests\\.v1$`));

  const card = page.getByRole("article", { name: "odd name/tests.v1" });
  const toggle = card.getByRole("button", { name: "odd name/tests.v1" });
  await expect(toggle).toHaveAttribute("aria-expanded", "true");
  await expect(card.getByRole("region", { name: "Detail of odd name/tests.v1" })).toBeVisible();
  await expect(card).toBeInViewport();
  await expect(toggle).toBeFocused();
  expect(await page.evaluate(() => window.scrollY), "the page scrolled to the card").toBeGreaterThan(0);
  // Only the addressed card is open.
  await expect(page.getByRole("article", { name: "widgets/docs.v1" }).getByRole("button")).toHaveAttribute("aria-expanded", "false");
});
