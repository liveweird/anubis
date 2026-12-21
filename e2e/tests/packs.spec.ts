import { APP_PASSWORD } from "../stack.ts";
import { accountButton, expect, login, submitSignIn, test } from "./helpers.ts";

// What the catalogue pages read: the packs the app's release ships (packs/ of the repo: buildtime.v0, v1 and v2, complexity.v1, conventions.v1, deps.v1 and v2,
// docs.v1, v2 and v3, tests.v1 and v2) and the rules the seeded known pairs name (core/src/test/kotlin/SeedStore.kt): docs.v1 under ADR-0007 and ADR-0031, deps.v1
// under ADR-0012; every other pack has none.

test("the packs list groups the shipped pack versions by name, the newest first, with the rules that adopted them", async ({ page }) => {
  await login(page, "/packs");
  await expect(page.getByRole("heading", { name: "Packs", level: 1 })).toBeVisible();
  await expect(page.getByRole("navigation", { name: "Main" }).getByRole("link", { name: "Packs", exact: true })).toHaveAttribute("aria-current", "page");
  await expect(page.getByText("derived, never declared")).toBeVisible();

  await expect(page.getByRole("heading", { level: 2 })).toHaveText(["buildtime", "complexity", "conventions", "deps", "docs", "tests"]);

  const buildtime = page.getByRole("table", { name: "Versions of buildtime" }).getByRole("row");
  await expect(buildtime).toHaveCount(4);
  await expect(buildtime.nth(1).getByRole("rowheader")).toContainText("buildtime.v2");
  await expect(buildtime.nth(1).getByRole("rowheader")).toContainText("newest");
  await expect(buildtime.nth(1).getByRole("cell").nth(0)).toHaveText("Incubating");
  await expect(buildtime.nth(2).getByRole("rowheader")).toHaveText("buildtime.v1");
  await expect(buildtime.nth(2).getByRole("cell").nth(0)).toHaveText("Available");
  await expect(buildtime.nth(3).getByRole("rowheader")).toHaveText("buildtime.v0");

  const docs = page.getByRole("table", { name: "Versions of docs" }).getByRole("row");
  await expect(docs).toHaveCount(4);
  await expect(docs.nth(1).getByRole("rowheader")).toContainText("docs.v3");
  await expect(docs.nth(1).getByRole("rowheader")).toContainText("newest");
  await expect(docs.nth(1).getByRole("cell").nth(0)).toHaveText("Available");
  await expect(docs.nth(2).getByRole("rowheader")).toHaveText("docs.v2");
  await expect(docs.nth(2).getByRole("cell").nth(0)).toHaveText("Available");
  await expect(docs.nth(3).getByRole("rowheader")).toHaveText("docs.v1");
  await expect(docs.nth(3).getByRole("cell").nth(1)).toHaveText("docs");
  await expect(docs.nth(3).getByRole("cell").nth(2)).toHaveText("ADR-0007, ADR-0031");
  const deps = page.getByRole("table", { name: "Versions of deps" }).getByRole("row");
  await expect(deps).toHaveCount(3);
  await expect(deps.nth(1).getByRole("rowheader")).toContainText("deps.v2");
  await expect(deps.nth(1).getByRole("rowheader")).toContainText("newest");
  await expect(deps.nth(1).getByRole("cell").nth(0)).toHaveText("Incubating");
  await expect(deps.nth(2).getByRole("rowheader")).toHaveText("deps.v1");
  await expect(deps.nth(2).getByRole("cell").nth(2)).toHaveText("ADR-0012");
  // A pack no rule listed says so in words, not in a dash alone.
  const conventions = page.getByRole("table", { name: "Versions of conventions" }).getByRole("row").nth(1);
  await expect(conventions.getByRole("cell").nth(2)).toHaveText("—Not adopted as far as Toadie's due work shows");
});

test("a pack's page has its description, its checks with their bounds, its changelog and the rules that adopted it", async ({ page }) => {
  await login(page, "/packs");
  await page.getByRole("link", { name: "docs.v1", exact: true }).click();
  await expect(page).toHaveURL(/\/packs\/docs\.v1$/);
  await expect(page.getByRole("heading", { name: "docs.v1", level: 1 })).toBeVisible();
  // The page's own status comes first; "Other versions" lists docs.v2 and docs.v3 with their status too (Available).
  await expect(page.getByText("Available", { exact: true })).toHaveCount(3);
  await expect(page.getByText("Available", { exact: true }).first()).toBeVisible();
  await expect(page.getByText("Dimension: docs")).toBeVisible();
  await expect(page.getByText("the Markdown a repo keeps tells the truth about its files")).toBeVisible();

  const adopted = page.getByRole("region", { name: "Adopted by" });
  await expect(adopted).toContainText("ADR-0007, ADR-0031");

  const references = page.getByRole("region", { name: "doc-references" });
  await expect(references).toContainText("broken_refs");
  await expect(references).toContainText("Every repo.");
  await expect(references).toContainText("broken_refs ≤ 0");
  // The check's "How to comply" text (core's guidance/, shipped with the release) sits under its bounds, rendered as Markdown.
  const comply = references.getByRole("region", { name: "How to comply" });
  await expect(comply.getByRole("heading", { name: "What Anubis reads", level: 5 })).toBeVisible();
  await expect(comply).toContainText("Every Markdown file");
  const alwaysLoaded = page.getByRole("region", { name: "always-loaded-docs" });
  await expect(alwaysLoaded).toContainText("always_loaded_bytes ≤ 36,000");
  await expect(alwaysLoaded).toContainText("missing_imports ≤ 0");

  const changelog = page.getByRole("region", { name: "Changelog" }).getByRole("listitem");
  await expect(changelog).toHaveCount(2);
  await expect(changelog.nth(1)).toContainText("(non-material)");
  // docs.v3 is available, so the page names it, the newest, as the version to move to.
  await expect(page.getByText("This version is not the newest of docs.")).toBeVisible();
  await expect(page.getByRole("link", { name: "Open docs.v3" })).toBeVisible();
  await expect(page.getByRole("region", { name: "Other versions" }).getByRole("link", { name: "docs.v2" })).toBeVisible();

  // The newer version keeps docs.v1's bars and adds the anchors, the file names and AGENTS.md.
  await page.goto("/packs/docs.v2");
  await expect(page.getByRole("region", { name: "doc-references" })).toContainText("broken_refs ≤ 0");
  await expect(page.getByRole("region", { name: "doc-targets" })).toContainText("broken_anchors ≤ 0");
  await expect(page.getByRole("region", { name: "doc-targets" })).toContainText("unresolved_names ratchet: never worse than the baseline");
  await expect(page.getByRole("region", { name: "agents-md" })).toContainText("agents_md_bytes ≤ 32,768");
  await expect(page.getByText("This version is not the newest of docs.")).toBeVisible();

  // docs.v3 keeps docs.v2's bars, measured by doc-paths and doc-names. It is the newest, so its page names no other to move to.
  await page.goto("/packs/docs.v3");
  await expect(page.getByRole("region", { name: "doc-paths" })).toContainText("broken_refs ≤ 0");
  await expect(page.getByRole("region", { name: "doc-names" })).toContainText("unresolved_names ratchet: never worse than the baseline");
  await expect(page.getByText("This version is not the newest of docs.")).toHaveCount(0);

  // A bound that depends on the repo, and one that applies to some repos only.
  await page.goto("/packs/conventions.v1");
  await expect(page.getByRole("region", { name: "suppressions" })).toContainText("count ratchet: never worse than the baseline");
  await expect(page.getByRole("region", { name: "suppressions" })).toContainText("unjustified ≤ 0");
  await page.goto("/packs/deps.v1");
  await expect(page.getByRole("region", { name: "gradle-update-gap" })).toContainText("Repos that have all of: gradle.");
  await expect(page.getByRole("region", { name: "Adopted by" })).toContainText("ADR-0012");
  // deps.v2 incubates, so deps.v1's page names no newer version to move to (a successor must be available).
  await expect(page.getByText("This version is not the newest of deps.")).toHaveCount(0);
  await page.goto("/packs/buildtime.v1");
  await expect(page.getByRole("region", { name: "Adopted by" })).toContainText("No ADR has adopted this pack, as far as Toadie's due work shows.");
});

test("an older version names the newer one, and an id this release does not ship says so", async ({ page }) => {
  await login(page, "/packs/buildtime.v0");
  await expect(page.getByRole("heading", { name: "buildtime.v0", level: 1 })).toBeVisible();
  await expect(page.getByText("This version is not the newest of buildtime.")).toBeVisible();
  await page.getByRole("link", { name: "Open buildtime.v1" }).click();
  await expect(page).toHaveURL(/\/packs\/buildtime\.v1$/);
  await expect(page.getByRole("heading", { name: "buildtime.v1", level: 1 })).toBeVisible();
  const otherVersions = page.getByRole("region", { name: "Other versions" });
  await expect(otherVersions.getByRole("link", { name: "buildtime.v0" })).toBeVisible();
  await expect(otherVersions.getByRole("link", { name: "buildtime.v2" })).toBeVisible();

  await page.goto("/packs/nope.v9");
  await expect(page.getByRole("heading", { name: "No such pack version", level: 1 })).toBeVisible();
  await page.getByRole("link", { name: "To the packs" }).click();
  await expect(page).toHaveURL(/\/packs$/);
});

test("a signed-out visitor to a pack's page, the link an ADR carries, lands on that page after signing in", async ({ page }) => {
  await page.goto("/packs/docs.v1");
  await expect(page).toHaveURL(/\/login$/);

  await submitSignIn(page, APP_PASSWORD);
  await expect(page).toHaveURL(/\/packs\/docs\.v1$/);
  await expect(accountButton(page)).toBeVisible();
  await expect(page.getByRole("heading", { name: "docs.v1", level: 1 })).toBeVisible();
});

test("the overview's pack column headers link to the packs' pages", async ({ page }) => {
  await login(page, "/");
  const matrix = page.getByRole("table", { name: "Latest results by repo and pack" });
  await expect(matrix.getByRole("columnheader").getByRole("link")).toHaveText(["api.v1", "conv.v1", "docs.v1", "tests.v1"]);

  await matrix.getByRole("columnheader").getByRole("link", { name: "docs.v1" }).click();
  await expect(page).toHaveURL(/\/packs\/docs\.v1$/);
  await expect(page.getByRole("heading", { name: "docs.v1", level: 1 })).toBeVisible();
  await expect(page.getByRole("region", { name: "Adopted by" })).toContainText("ADR-0007, ADR-0031");
});
