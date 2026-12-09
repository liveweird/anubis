import { defineConfig, devices } from "@playwright/test";
import { BASE_URL } from "./stack.ts";

// Blackbox E2E: drives a real browser against the report app over https, on a store it seeded (global-setup.ts starts that stack from
// the repo's own scripts, on ports and project names of its own, and removes it again). The store's four seeded runs are fixed
// (core/src/test/kotlin/SeedStore.kt), so the specs read exact values and need no cleanup.
export default defineConfig({
  testDir: "./tests",
  // One worker, one file at a time: the app has ONE account, whose sign-ins are rate-limited per client address (10 a minute) and
  // locked out after repeated failures, so the specs share it one after the other.
  fullyParallel: false,
  workers: 1,
  forbidOnly: !!process.env.CI,
  retries: process.env.CI ? 2 : 0,
  // A retry keeps one network blip from reddening the nightly, but a test that PASSED ONLY ON RETRY is a flake somebody must see:
  // the run exits non-zero (and the nightly's alert issue opens) instead of staying green.
  failOnFlakyTests: true,
  reporter: [["list"], ["html", { open: "never" }]],
  timeout: 90_000,
  expect: { timeout: 10_000 },
  globalSetup: "./global-setup.ts",
  use: {
    baseURL: BASE_URL,
    // The certificate is a self-signed one `scripts/app.sh` made in the stack's own volume (stack.ts).
    ignoreHTTPSErrors: true,
    // retain-on-failure, not on-first-retry: retries are 0 locally, so on-first-retry never fires.
    trace: "retain-on-failure",
    screenshot: "only-on-failure",
    video: "off",
  },
  projects: [
    // Every spec but the runner's reads the seeded store as it was seeded.
    { name: "chromium", use: { ...devices["Desktop Chrome"] }, testIgnore: "**/runner.spec.ts" },
    // The runner spec starts the real runner container, which ADDS a run, a known pair and an attempt to that store, so it runs only
    // once the project above has finished (and not at all when one of its tests failed). `--no-deps` runs it alone.
    { name: "runner", use: { ...devices["Desktop Chrome"] }, testMatch: "**/runner.spec.ts", dependencies: ["chromium"] },
  ],
});
