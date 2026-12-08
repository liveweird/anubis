import { afterEach, beforeEach, describe, expect, test, vi } from "vitest";
import { jsonResponse } from "../test/http";

// The server keeps ONE live token pair per session: every refresh retires the previous refresh token and deletes the previous
// access token; a replay of a retired refresh token is answered with a fresh pair only twice and only within the grace, and
// anything else ends the whole session. Two tabs share localStorage but each has its own copy of the modules (their own
// in-flight refresh and session generation), which is what loading the modules twice stands for.

type Pair = { token: string; expiresAt: number; refreshToken: string; refreshExpiresAt: number };

/**
 * The server of the contract above, expiring the first access token so that every request starts with a 401. With `sameExpiry` every
 * rotation expires its refresh token at the same instant (two refreshes within the clock's resolution).
 */
function fakeServer({ sameExpiry = false }: { sameExpiry?: boolean } = {}) {
  let n = 1;
  let live: Pair = { token: "t1", expiresAt: 1, refreshToken: "r1", refreshExpiresAt: 1001 };
  let accessExpired = true;
  let ended = false;
  const replays = new Map<string, number>();
  const calls = { refresh: 0, ended: () => ended };

  const rotate = (): Pair => {
    n += 1;
    live = { token: `t${n}`, expiresAt: n, refreshToken: `r${n}`, refreshExpiresAt: sameExpiry ? 1001 : 1000 + n };
    accessExpired = false;
    return live;
  };

  const fetch = (url: string, init?: RequestInit): Promise<Response> => {
    if (url === "/api/v1/refresh") {
      calls.refresh += 1;
      const { refreshToken } = JSON.parse(String(init?.body)) as { refreshToken: string };
      if (!ended && refreshToken === live.refreshToken) {
        replays.set(refreshToken, 0);
        return Promise.resolve(jsonResponse(200, rotate()));
      }
      const used = replays.get(refreshToken);
      if (!ended && used !== undefined && used < 2) {
        replays.set(refreshToken, used + 1);
        replays.set(live.refreshToken, 0);
        return Promise.resolve(jsonResponse(200, rotate()));
      }
      ended = true;
      return Promise.resolve(jsonResponse(401, {}));
    }
    const bearer = new Headers(init?.headers).get("Authorization");
    const ok = !ended && !accessExpired && bearer === `Bearer ${live.token}`;
    return Promise.resolve(jsonResponse(ok ? 200 : 401, {}));
  };
  return { fetch, calls, live: () => live };
}

/** A tab: its own copy of the modules over the shared storage. */
async function openTab() {
  vi.resetModules();
  const [http, session, store] = await Promise.all([import("./http"), import("./session"), import("../authStore")]);
  return { authedFetch: http.authedFetch, session, signedOut: store.consumeSignedOut };
}

/** A lock manager shared by the tabs, serving requests of one name one at a time, in order (what Web Locks do across tabs). */
function sharedLocks() {
  let tail: Promise<unknown> = Promise.resolve();
  return {
    request: <T,>(_name: string, callback: () => Promise<T>): Promise<T> => {
      const run = tail.then(callback, callback);
      tail = run.catch(() => undefined);
      return run;
    },
  };
}

describe("two tabs of one session", () => {
  beforeEach(() => {
    vi.stubGlobal("navigator", {});
  });

  afterEach(() => {
    vi.unstubAllGlobals();
    localStorage.clear();
  });

  async function twoTabsSignedIn(server: ReturnType<typeof fakeServer>) {
    vi.stubGlobal("fetch", vi.fn(server.fetch));
    const tabA = await openTab();
    tabA.session.persistSession(server.live());
    const tabB = await openTab();
    return { tabA, tabB };
  }

  test("without Web Locks, both hitting a 401 at once, neither is signed out and storage holds the server's live pair", async () => {
    const server = fakeServer();
    const { tabA, tabB } = await twoTabsSignedIn(server);

    await Promise.all([tabA.authedFetch("/api/v1/runs"), tabB.authedFetch("/api/v1/runs")]);

    // Two refreshes with the same token: the second is the server's grace replay, and its (newest) pair is the one that lives.
    expect(server.calls.refresh).toBe(2);
    expect(server.calls.ended()).toBe(false);
    expect(tabA.signedOut()).toBe(false);
    expect(tabB.signedOut()).toBe(false);
    expect(localStorage.getItem("anubis.auth.token")).toBe(server.live().token);
    expect(localStorage.getItem("anubis.auth.refreshToken")).toBe(server.live().refreshToken);

    // And the session goes on: a later request with what is stored is answered.
    expect((await tabA.authedFetch("/api/v1/runs")).status).toBe(200);
    expect((await tabB.authedFetch("/api/v1/runs")).status).toBe(200);
  });

  test("a rotation that expires at the very instant the stored one does is still the newer pair", async () => {
    const server = fakeServer({ sameExpiry: true });
    const { tabA, tabB } = await twoTabsSignedIn(server);

    await Promise.all([tabA.authedFetch("/api/v1/runs"), tabB.authedFetch("/api/v1/runs")]);

    // Equal expiries tell nothing apart, so the later answer (the server's live pair) wins over what the other tab stored.
    expect(server.calls.refresh).toBe(2);
    expect(localStorage.getItem("anubis.auth.token")).toBe(server.live().token);
    expect(localStorage.getItem("anubis.auth.refreshToken")).toBe(server.live().refreshToken);
    expect((await tabA.authedFetch("/api/v1/runs")).status).toBe(200);
    expect(tabB.signedOut()).toBe(false);
  });

  test("with Web Locks the second tab adopts the pair the first stored: one refresh, both requests answered", async () => {
    const server = fakeServer();
    vi.stubGlobal("navigator", { locks: sharedLocks() });
    const { tabA, tabB } = await twoTabsSignedIn(server);

    const [a, b] = await Promise.all([tabA.authedFetch("/api/v1/runs"), tabB.authedFetch("/api/v1/runs")]);

    expect(server.calls.refresh).toBe(1);
    expect([a.status, b.status]).toEqual([200, 200]);
    expect(tabA.signedOut()).toBe(false);
    expect(tabB.signedOut()).toBe(false);
    expect(localStorage.getItem("anubis.auth.token")).toBe(server.live().token);
  });
});
