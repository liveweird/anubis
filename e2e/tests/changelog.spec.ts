import { accountButton, expect, login, test } from "./helpers.ts";

// The changelog is a build-time artifact and the what's-new state is DEVICE-level (localStorage: `login()` clears it and a fresh browser
// context starts empty), so this spec owns no server-side state at all. No exact version is asserted (a release must not break e2e): the
// newest entry only has to be the version the sidebar shows, and look like a version and a date.
test("the what's-new dot leads to the changelog, whose newest entry is the current version, and clears once it is read", async ({ page }) => {
  await login(page, "/runs");

  // A fresh device has never read the changelog: the dot is on the account menu's button and its name says so.
  await expect(page.getByTitle("What's new")).toBeVisible();
  await expect(accountButton(page)).toHaveAccessibleName("Account (What's new)");

  // The version at the foot of the navigation is a link to the changelog.
  const stamp = page.getByRole("navigation", { name: "Main" }).getByRole("link", { name: /^v\d+\.\d+\.\d+$/ });
  const version = (await stamp.textContent()) ?? "";
  await stamp.click();
  await expect(page).toHaveURL(/\/changelog$/);
  await expect(page.getByRole("heading", { name: "Changelog", level: 1 })).toBeVisible();
  await expect(stamp).toHaveAttribute("aria-current", "page");

  // The newest entry is the current version, with a release date; reading the page cleared the dot.
  const newest = page.getByRole("listitem").filter({ has: page.getByRole("heading", { level: 2 }) }).first();
  await expect(newest.getByRole("heading", { level: 2 })).toHaveText(version);
  await expect(newest.locator("time")).toHaveText(/^\d{4}-\d{2}-\d{2}$/);
  await expect(page.getByTitle("What's new")).toHaveCount(0);
  await expect(accountButton(page)).toHaveAccessibleName("Account");

  // It stays cleared on later pages and after a reload: the device remembers.
  await page.goto("/");
  await expect(page.getByRole("heading", { name: "Overview", level: 1 })).toBeVisible();
  await expect(page.getByTitle("What's new")).toHaveCount(0);
});

test("the account menu's Changelog item opens the changelog, and the release notes follow the interface language", async ({ page }) => {
  await login(page, "/runs");

  await accountButton(page).click();
  await page.getByRole("menuitem", { name: "Changelog (What's new)" }).click();
  await expect(page).toHaveURL(/\/changelog$/);
  await expect(page.getByRole("heading", { name: "Changelog", level: 1 })).toBeVisible();
  const newest = page.getByRole("listitem").filter({ has: page.getByRole("heading", { level: 2 }) }).first();
  const english = (await newest.locator("div").first().textContent()) ?? "";
  expect(english).toContain("Anubis");

  // The same entry, in Polish: the bodies are authored in both languages, so the text changes with the language.
  await accountButton(page).click();
  await page.getByText("Polski", { exact: true }).click();
  await expect(page.getByRole("heading", { name: "Historia zmian", level: 1 })).toBeVisible();
  await expect(newest.locator("div").first()).not.toHaveText(english);
  await expect(newest.locator("div").first()).toContainText("Anubis");
});
