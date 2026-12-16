import { accountButton, expect, login, test } from "./helpers.ts";

const START_TUTORIAL = "Start this page’s tutorial";

test("the header guide follows each sidebar section and the library can launch a different section", async ({ page }) => {
  await login(page, "/");
  const help = page.getByRole("button", { name: START_TUTORIAL });
  expect((await help.boundingBox())!.x).toBeLessThan((await accountButton(page).boundingBox())!.x);

  const dialog = page.getByRole("dialog", { name: "Latest judgements at a glance" });
  await help.focus();
  await page.keyboard.press("Enter");
  await expect(dialog.getByRole("figure")).toBeVisible();
  await expect(page.getByTestId("tutorial-spotlight")).toBeVisible();
  await expect(dialog.getByRole("button", { name: "Next" })).toBeFocused();
  await dialog.getByRole("button", { name: "Next" }).click();
  const evidence = page.getByRole("dialog", { name: "From score to evidence" });
  await expect(evidence).toBeVisible();
  await evidence.getByRole("button", { name: "Back" }).click();
  await expect(dialog).toBeVisible();
  await expect(dialog.getByRole("button", { name: "Next" })).toBeFocused();

  await page.keyboard.press("Escape");
  await expect(dialog).toBeHidden();
  await expect(help).toBeFocused();

  for (const [section, title] of [
    ["Runs", "Every kept assessment run"],
    ["Packs", "The quality rule catalogue"],
    [/^v\d/, "What changed in Anubis"],
  ] as const) {
    await page.getByRole("navigation", { name: "Main" }).getByRole("link", { name: section }).click();
    await help.click();
    await expect(page.getByRole("dialog", { name: title })).toBeVisible();
    await page.keyboard.press("Escape");
    await expect(help).toBeFocused();
  }

  await help.click();
  await page.getByRole("button", { name: "All tutorials" }).click();
  await page.getByRole("dialog", { name: "Tutorials" }).getByRole("button", { name: "Runs" }).click();
  await expect(page).toHaveURL(/\/runs$/);
  await expect(page.getByRole("dialog", { name: "Every kept assessment run" })).toBeVisible();
  await page.goBack();
  await expect(page).toHaveURL(/\/changelog$/);
  await expect(page.getByRole("dialog")).toBeHidden();
  await expect(help).toBeFocused();
});

test("the Polish quick tour stays usable on a narrow dark screen with the sidebar closed", async ({ page }) => {
  await page.setViewportSize({ width: 320, height: 640 });
  await page.emulateMedia({ colorScheme: "dark" });
  await page.addInitScript(() => localStorage.setItem("anubis.lang", "pl"));
  await login(page, "/");
  await expect(page.locator("html")).toHaveAttribute("data-mantine-color-scheme", "dark");

  const help = page.getByRole("button", { name: "Uruchom samouczek tej strony" });
  await help.click();
  const overview = page.getByRole("dialog", { name: "Najnowsze osądy w jednym miejscu" });
  await expect(overview.getByRole("figure")).toBeInViewport();
  await overview.getByRole("button", { name: "Wszystkie samouczki" }).click();
  await page.getByRole("button", { name: "Szybki przewodnik po aplikacji" }).click();
  const welcome = page.getByRole("dialog", { name: "Witamy w Anubisie" });
  await welcome.getByRole("button", { name: "Dalej" }).click();
  const nav = page.getByRole("dialog", { name: "Poruszanie się po raporcie" });
  await expect(nav.getByText("Krok 2 z 3")).toBeInViewport();
  await nav.getByRole("button", { name: "Dalej" }).click();
  await page.getByRole("button", { name: "Gotowe" }).click();
  await expect(page.getByRole("dialog")).toBeHidden();
  await expect(help).toBeFocused();
});
