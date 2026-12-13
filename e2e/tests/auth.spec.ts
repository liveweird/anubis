import { APP_PASSWORD } from "../stack.ts";
import { accountButton, expect, login, loginViaForm, signInButton, signOutButton, submitSignIn, test } from "./helpers.ts";

test("the account signs in with its password and lands on the overview", async ({ page }) => {
  await loginViaForm(page);
  await expect(page).toHaveURL(/\/$/);
  await expect(page.getByRole("heading", { name: "Overview", exact: true, level: 1 })).toBeVisible();
});

test("a wrong password is rejected and the form stays", async ({ page }) => {
  await page.goto("/login");
  await submitSignIn(page, "definitely-not-the-password");
  await expect(page.getByText("Invalid email or password")).toBeVisible();
  await expect(page).toHaveURL(/\/login$/);
  await expect(signInButton(page)).toBeVisible();
});

test("signing out ends the session for good", async ({ page }) => {
  // Its own session: signing out revokes it on the server, and the other specs share one.
  await login(page, "/runs", { fresh: true });
  const token = await page.evaluate(() => localStorage.getItem("anubis.auth.token"));
  expect(token, "the session's access token").not.toBeNull();

  await accountButton(page).click();
  await signOutButton(page).click();
  await expect(signInButton(page)).toBeVisible();
  await expect(page.getByText("You've been signed out.")).toBeVisible();

  // The protected addresses are closed again, and the server revoked the token: it is not enough to have forgotten it.
  await page.goto("/runs");
  await expect(signInButton(page)).toBeVisible();
  await expect(page).toHaveURL(/\/login$/);
  const replay = await page.request.get("/api/v1/runs", { headers: { Authorization: `Bearer ${token}` } });
  expect(replay.status()).toBe(401);
});

test("a missing session sends a protected address to the sign-in and back after signing in", async ({ page }) => {
  await page.goto("/runs?page=1");
  await expect(signInButton(page)).toBeVisible();
  await expect(page).toHaveURL(/\/login$/);

  await submitSignIn(page, APP_PASSWORD);
  await expect(page).toHaveURL(/\/runs\?page=1$/);
  await expect(accountButton(page)).toBeVisible();
});

test("an expired session ends at the sign-in with its notice", async ({ page }) => {
  await login(page);
  // The tokens the server no longer knows: the next call is a 401, the silent refresh is refused too, and the session is over.
  await page.evaluate(() => {
    localStorage.setItem("anubis.auth.token", "expired-access-token");
    localStorage.setItem("anubis.auth.refreshToken", "expired-refresh-token");
  });
  await page.reload();
  await expect(signInButton(page)).toBeVisible();
  await expect(page.getByText("You've been signed out.")).toBeVisible();
  await expect(page).toHaveURL(/\/login$/);
});
