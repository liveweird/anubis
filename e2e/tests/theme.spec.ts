import { accountButton, expect, login, test } from "./helpers.ts";

// The theme is device-level: Mantine keeps it in `localStorage` (`mantine-color-scheme-value`), which `login()` clears, so this spec owns no
// server-side state. The canvas colours are Mantine's own body colours: white in the light scheme, #242424 (dark-7) in the dark one.
const LIGHT_BODY = "rgb(255, 255, 255)";
const DARK_BODY = "rgb(36, 36, 36)";

test("the theme switches between light and dark from the account menu, and the choice survives a reload", async ({ page }) => {
  await page.emulateMedia({ colorScheme: "light" });
  await login(page, "/");
  const html = page.locator("html");
  await expect(html).toHaveAttribute("data-mantine-color-scheme", "light");
  await expect(page.locator("body")).toHaveCSS("background-color", LIGHT_BODY);

  await accountButton(page).click();
  const theme = page.getByRole("radiogroup", { name: "Theme" });
  await expect(theme.getByRole("radio", { name: "System" })).toBeChecked();
  await theme.getByText("Dark", { exact: true }).click();
  await expect(html).toHaveAttribute("data-mantine-color-scheme", "dark");
  await expect(page.locator("body")).toHaveCSS("background-color", DARK_BODY);
  expect(await page.evaluate(() => localStorage.getItem("mantine-color-scheme-value"))).toBe("dark");

  // The browser prefers light, yet the device keeps the pick: it is dark again after a reload, with the control on it.
  await page.reload();
  await expect(html).toHaveAttribute("data-mantine-color-scheme", "dark");
  await expect(page.locator("body")).toHaveCSS("background-color", DARK_BODY);
  await expect(page.getByRole("heading", { name: "Overview", level: 1 })).toBeVisible();
  await accountButton(page).click();
  await expect(page.getByRole("radiogroup", { name: "Theme" }).getByRole("radio", { name: "Dark" })).toBeChecked();

  await page.getByRole("radiogroup", { name: "Theme" }).getByText("Light", { exact: true }).click();
  await expect(html).toHaveAttribute("data-mantine-color-scheme", "light");
  await expect(page.locator("body")).toHaveCSS("background-color", LIGHT_BODY);
});

test("the system theme follows the browser's colour scheme, live and after a reload", async ({ page }) => {
  await page.emulateMedia({ colorScheme: "dark" });
  await login(page, "/");
  const html = page.locator("html");
  // Nothing is picked yet: the provider starts on "system", so the browser's own preference decides.
  await expect(html).toHaveAttribute("data-mantine-color-scheme", "dark");

  await accountButton(page).click();
  const theme = page.getByRole("radiogroup", { name: "Theme" });
  await theme.getByText("Light", { exact: true }).click();
  await expect(html).toHaveAttribute("data-mantine-color-scheme", "light");
  await theme.getByText("System", { exact: true }).click();
  await expect(html).toHaveAttribute("data-mantine-color-scheme", "dark");
  expect(await page.evaluate(() => localStorage.getItem("mantine-color-scheme-value"))).toBe("auto");

  // The browser's preference changes while the page is open: the page follows it, with no reload.
  await page.emulateMedia({ colorScheme: "light" });
  await expect(html).toHaveAttribute("data-mantine-color-scheme", "light");
  await expect(page.locator("body")).toHaveCSS("background-color", LIGHT_BODY);

  // And a reload keeps following it: the stamp the page's first script sets agrees with the provider.
  await page.emulateMedia({ colorScheme: "dark" });
  await page.reload();
  await expect(html).toHaveAttribute("data-mantine-color-scheme", "dark");
  await expect(page.locator("body")).toHaveCSS("background-color", DARK_BODY);
  await accountButton(page).click();
  await expect(page.getByRole("radiogroup", { name: "Theme" }).getByRole("radio", { name: "System" })).toBeChecked();
});
