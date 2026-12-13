import { expect, type Page, test as base } from "@playwright/test";
import { APP_EMAIL, APP_PASSWORD } from "../stack.ts";

export { expect };

/** The four seeded runs (core/src/test/kotlin/SeedStore.kt), oldest first; the newest is the last, a partial due run. */
const RUN_IDS = ["e2e-run-1", "e2e-run-2", "e2e-run-3", "e2e-run-4"] as const;
/** The newest run keeps ONE result (`widgets/docs.v1`); the newest run that keeps all four is the one before it. */
export const NEWEST_RUN = RUN_IDS[3];
export const FULL_RUN = RUN_IDS[2];

/**
 * Console messages a test may leave behind: the ALLOWLIST of the console-error guard below. Anything else the page logs at `error`
 * level, and every uncaught exception, fails the test that caused it.
 */
const ALLOWED_CONSOLE_ERRORS: { pattern: RegExp; reason: string }[] = [
  {
    // The browser itself logs every 4xx subresource answer as an error. The specs that refuse a sign-in on purpose (a wrong password)
    // or let a session lapse (a 401 whose silent refresh is refused too) cause them; the status is asserted where it matters.
    pattern: /^Failed to load resource: the server responded with a status of 4\d\d\b/,
    reason: "an HTTP 4xx answer that the app handles",
  },
];

/**
 * The suite's `test`: the plain Playwright one plus an automatic console-error guard. Every page of the test's browser context is
 * watched; a `console.error` outside ALLOWED_CONSOLE_ERRORS or an uncaught page exception (a React crash, a failed chunk, a CSP
 * violation) fails the test at its end, listing each message.
 */
export const test = base.extend<{ consoleGuard: void }>({
  consoleGuard: [
    async ({ context }, use) => {
      const problems: string[] = [];
      context.on("console", (message) => {
        if (message.type() !== "error") return;
        const text = message.text();
        if (ALLOWED_CONSOLE_ERRORS.some(({ pattern }) => pattern.test(text))) return;
        problems.push(`console.error: ${text.slice(0, 300)}`);
      });
      context.on("weberror", (webError) => {
        problems.push(`uncaught: ${webError.error().message.slice(0, 300)}`);
      });
      await use();
      expect(problems, "the page logged errors nobody allowed (ALLOWED_CONSOLE_ERRORS in tests/helpers.ts)").toEqual([]);
    },
    { auto: true },
  ],
});

/**
 * The sign-in form's button, and the shell's account popover button (the "Account" of the header, "Konto" in Polish, with "(What's new)" in its
 * name while a changelog is unread): the two ends of a session. Sign out is a button INSIDE its popover (`signOutButton`).
 */
export const signInButton = (page: Page) => page.getByRole("button", { name: "Sign in", exact: true });
export const accountButton = (page: Page) => page.getByRole("button", { name: /^(Account|Konto)\b/ });
export const signOutButton = (page: Page) => page.getByRole("button", { name: /^(Sign out|Wyloguj)$/ });

/** Fills the sign-in form (labels in the page's language) and submits it. */
export async function submitSignIn(page: Page, password: string, labels = { email: "Email", password: "Password", submit: "Sign in" }): Promise<void> {
  // Target by textbox role: getByLabel("Password") would also match the visibility-toggle button.
  await page.getByRole("textbox", { name: labels.email }).fill(APP_EMAIL);
  await page.getByRole("textbox", { name: labels.password }).fill(password);
  await page.getByRole("button", { name: labels.submit, exact: true }).click();
}

/** Opens `path` signed out and signs in through the real form with the account's password. */
export async function loginViaForm(page: Page, path = "/login"): Promise<void> {
  await page.goto(path);
  await expect(signInButton(page)).toBeVisible();
  await submitSignIn(page, APP_PASSWORD);
  await expect(accountButton(page)).toBeVisible({ timeout: 15_000 });
}

/** Waits [ms], with no condition to watch: a rate limiter's own `Retry-After` is the only thing to wait for. */
function pause(ms: number): Promise<void> {
  return new Promise((done) => setTimeout(done, ms));
}

interface LoginBody {
  token: string;
  refreshToken: string;
  refreshExpiresAt: number;
}

/**
 * The real `POST /api/v1/login` through the page's request context. The server answers 429 with `Retry-After` once ten sign-ins
 * of a minute are spent (one bucket for every client of the app), which a suite of this size can reach; that answer is waited out.
 */
async function mintSession(page: Page): Promise<LoginBody> {
  for (let attempt = 0; attempt < 5; attempt++) {
    const answer = await page.request.post("/api/v1/login", { data: { email: APP_EMAIL, password: APP_PASSWORD } });
    if (answer.ok()) return (await answer.json()) as LoginBody;
    if (answer.status() !== 429) throw new Error(`the sign-in answered ${answer.status()}`);
    const seconds = Number(answer.headers()["retry-after"] ?? "5");
    await pause((Number.isFinite(seconds) ? Math.min(seconds, 65) : 5) * 1000);
  }
  throw new Error("the sign-in stayed rate-limited");
}

/** How long a minted session is reused: well inside the access token's 15 minutes, so a reused one never needs a silent refresh. */
const REUSE_MS = 5 * 60 * 1000;
let reusable: { session: LoginBody; mintedAt: number } | undefined;

/** The session a spec signs in with: the worker's reusable one, or (`fresh`) one of its own. */
async function sessionFor(page: Page, fresh: boolean): Promise<LoginBody> {
  if (fresh) return mintSession(page);
  if (reusable === undefined || Date.now() - reusable.mintedAt > REUSE_MS) reusable = { session: await mintSession(page), mintedAt: Date.now() };
  return reusable.session;
}

/**
 * Signs in WITHOUT the form: a real login through the API, the session written to `localStorage` the way the SPA stores it, then
 * ONE load of `path`. The specs whose subject is the form (auth.spec.ts, the deep link) call `loginViaForm` instead.
 *
 * The session is minted once per worker and reused for REUSE_MS: the server lets ten sign-ins through a minute (one bucket for every
 * client of the app) and the suite signs in more often than that. A spec that ENDS its session (sign-out revokes it server-side) asks
 * for `fresh`, so the next spec never inherits a revoked one.
 */
export async function login(page: Page, path = "/runs", options: { fresh?: boolean } = {}): Promise<void> {
  const session = await sessionFor(page, options.fresh === true);
  // `localStorage` needs a document on the app's origin; a static asset is the cheapest one (the SPA is not booted for it).
  await page.goto("/favicon.svg");
  await page.evaluate((entries) => {
    localStorage.clear();
    for (const [key, value] of entries) localStorage.setItem(key, value);
  }, [
    ["anubis.auth.token", session.token],
    ["anubis.auth.refreshToken", session.refreshToken],
    ["anubis.auth.refreshExpiresAt", String(session.refreshExpiresAt)],
  ]);
  await page.goto(path);
  await expect(accountButton(page)).toBeVisible({ timeout: 15_000 });
}
