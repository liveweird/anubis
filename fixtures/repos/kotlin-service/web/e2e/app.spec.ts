import { expect, test } from "@playwright/test"

test.describe("the app", () => {
  test("shows its title", async ({ page }) => {
    await page.goto("/")
    await expect(page).toHaveTitle("kotlin-service")
  })
})
