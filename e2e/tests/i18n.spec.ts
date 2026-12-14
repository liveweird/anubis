import { APP_PASSWORD } from "../stack.ts";
import { accountButton, expect, FULL_RUN, login, signInButton, signOutButton, submitSignIn, test } from "./helpers.ts";

test("the sign-in page switches to Polish and the choice follows the sign-in", async ({ page }) => {
  await page.goto("/login");
  await expect(signInButton(page)).toBeVisible();
  await page.getByText("Polski", { exact: true }).click();
  await expect(page.getByRole("button", { name: "Zaloguj się", exact: true })).toBeVisible();
  await expect(page.locator("html")).toHaveAttribute("lang", "pl");

  await submitSignIn(page, APP_PASSWORD, { email: "E-mail", password: "Hasło", submit: "Zaloguj się" });
  await expect(accountButton(page)).toHaveText(/^Konto/);
  await expect(page.getByRole("heading", { name: "Zestawienie", level: 1 })).toBeVisible();
  await expect(page.getByRole("link", { name: "Zestawienie", exact: true })).toBeVisible();
  await expect(page.getByRole("link", { name: "Uruchomienia", exact: true })).toBeVisible();
});

test("a run report switches to Polish and back, and the choice survives a reload", async ({ page }) => {
  await login(page, `/runs/${FULL_RUN}`);
  await expect(page.getByRole("article", { name: "widgets/docs.v1" })).toContainText("−25 since last");

  // The language is in the account menu, which stays open while a language is picked (a popover, not a menu).
  await accountButton(page).click();
  await page.getByText("Polski", { exact: true }).click();
  await expect(page.getByRole("heading", { name: `Uruchomienie ${FULL_RUN}`, level: 1 })).toBeVisible();
  const docs = page.getByRole("article", { name: "widgets/docs.v1" });
  await expect(docs).toContainText("Niezaliczone");
  await expect(docs).toContainText("Wynik 50");
  await expect(docs).toContainText("−25 od ostatniego");
  await expect(page.getByRole("article", { name: "widgets/api.v1" })).toContainText("Bez wyniku");

  // The device keeps the choice.
  await page.reload();
  await expect(page.getByRole("heading", { name: `Uruchomienie ${FULL_RUN}`, level: 1 })).toBeVisible();
  await expect(page.locator("html")).toHaveAttribute("lang", "pl");

  await accountButton(page).click();
  await page.getByText("English", { exact: true }).click();
  await expect(page.getByRole("heading", { name: `Run ${FULL_RUN}`, level: 1 })).toBeVisible();
  await expect(page.getByRole("article", { name: "widgets/docs.v1" })).toContainText("−25 since last");
  await expect(signOutButton(page)).toBeVisible();
});
