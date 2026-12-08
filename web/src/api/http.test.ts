import { afterEach, beforeEach, describe, expect, test, vi } from "vitest";
import { consumeSignedOut } from "../authStore";
import { jsonResponse } from "../test/http";
import { ApiError, authedFetch, hasStatus, isTimeoutError, jsonRequest, problemDetail, refreshPairDetached, safeJson, shouldRetryQuery, timeoutSignal } from "./http";
import type { components } from "./schema";
import { getRefreshToken, getToken, persistSession } from "./session";

const session = (token: string, refreshToken: string): components["schemas"]["LoginResponse"] => ({
  token,
  expiresAt: 1,
  refreshToken,
  refreshExpiresAt: 2,
});

const bearer = (init?: RequestInit) => new Headers(init?.headers).get("Authorization");
const isRefresh = (url: unknown) => String(url).endsWith("/api/v1/refresh");
const deferred = <T,>() => {
  let resolve!: (value: T) => void;
  const promise = new Promise<T>((done) => { resolve = done; });
  return { promise, resolve };
};

/** The session-continuity core: one silent refresh, one retry, and only a DEFINITIVE rejection ends the session. */
describe("authedFetch", () => {
  const fetchMock = vi.fn<(url: string, init?: RequestInit) => Promise<Response>>();

  beforeEach(() => {
    vi.stubGlobal("fetch", fetchMock);
    fetchMock.mockReset();
    persistSession(session("t1", "r1"));
    consumeSignedOut();
  });

  afterEach(() => {
    vi.unstubAllGlobals();
    localStorage.clear();
    // The signed-out flag is module-level state (`authStore.ts`): reset after as well as before, so no later test inherits it.
    consumeSignedOut();
  });

  test("a 401 triggers ONE refresh shared by concurrent callers, and each request retries with the new token", async () => {
    const refreshResponse = deferred<Response>();
    fetchMock.mockImplementation((url, init) => {
      if (isRefresh(url)) return refreshResponse.promise;
      return Promise.resolve(bearer(init) === "Bearer t2" ? jsonResponse(200, { ok: true }) : jsonResponse(401, {}));
    });
    const runsRequest = authedFetch("/api/v1/runs");
    const resultRequest = authedFetch("/api/v1/results/1");
    await vi.waitFor(() => expect(fetchMock.mock.calls.filter(([url]) => !isRefresh(url))).toHaveLength(2));
    await vi.waitFor(() => expect(fetchMock.mock.calls.filter(([url]) => isRefresh(url))).toHaveLength(1));
    refreshResponse.resolve(jsonResponse(200, session("t2", "r2")));
    const [runs, result] = await Promise.all([runsRequest, resultRequest]);
    expect(runs.status).toBe(200);
    expect(result.status).toBe(200);
    expect(fetchMock.mock.calls.filter(([url]) => isRefresh(url))).toHaveLength(1);
    expect(getToken()).toBe("t2");
    expect(getRefreshToken()).toBe("r2");
  });

  test("a staggered same-session 401 retries with credentials another request already refreshed", async () => {
    const refreshResponse = deferred<Response>();
    const lateUnauthorized = deferred<Response>();
    fetchMock.mockImplementation((url, init) => {
      if (isRefresh(url)) return refreshResponse.promise;
      if (bearer(init) === "Bearer t2") return Promise.resolve(jsonResponse(200, {}));
      if (String(url).endsWith("/api/v1/results/1")) return lateUnauthorized.promise;
      return Promise.resolve(jsonResponse(401, {}));
    });

    const runsRequest = authedFetch("/api/v1/runs");
    await vi.waitFor(() => expect(fetchMock.mock.calls.filter(([url]) => isRefresh(url))).toHaveLength(1));
    const resultRequest = authedFetch("/api/v1/results/1");
    await vi.waitFor(() => expect(fetchMock.mock.calls.some(([url]) => String(url).endsWith("/api/v1/results/1"))).toBe(true));

    refreshResponse.resolve(jsonResponse(200, session("t2", "r2")));
    expect((await runsRequest).status).toBe(200);
    lateUnauthorized.resolve(jsonResponse(401, {}));
    expect((await resultRequest).status).toBe(200);
    expect(fetchMock.mock.calls.filter(([url]) => isRefresh(url))).toHaveLength(1);
  });

  test("a late 401 from session A cannot start a refresh after session B replaces it", async () => {
    const originalResponse = deferred<Response>();
    fetchMock.mockImplementation((url) =>
      isRefresh(url) ? Promise.resolve(jsonResponse(500, {})) : originalResponse.promise,
    );
    const request = authedFetch("/api/v1/runs");
    await vi.waitFor(() => expect(fetchMock).toHaveBeenCalledTimes(1));

    // Simulate another tab logging in: its storage writes do not advance this tab's in-memory
    // generation, so the persisted logical-session identity is the guard under test.
    localStorage.setItem("anubis.auth.token", "tb");
    localStorage.setItem("anubis.auth.refreshToken", "rb");
    localStorage.setItem("anubis.auth.sessionIdentity", "external-b");
    originalResponse.resolve(jsonResponse(401, {}));

    expect((await request).status).toBe(401);
    expect(fetchMock.mock.calls.filter(([url]) => isRefresh(url))).toHaveLength(0);
    expect(getToken()).toBe("tb");
    expect(getRefreshToken()).toBe("rb");
  });

  test("session A's delayed successful refresh cannot publish or retry after session B logs in", async () => {
    const refreshResponse = deferred<Response>();
    fetchMock.mockImplementation((url) =>
      isRefresh(url) ? refreshResponse.promise : Promise.resolve(jsonResponse(401, {})),
    );
    const request = authedFetch("/api/v1/runs");
    await vi.waitFor(() => expect(fetchMock.mock.calls.filter(([url]) => isRefresh(url))).toHaveLength(1));

    persistSession(session("tb", "rb"));
    refreshResponse.resolve(jsonResponse(200, session("ta2", "ra2")));

    expect((await request).status).toBe(401);
    expect(fetchMock.mock.calls.filter(([url]) => !isRefresh(url))).toHaveLength(1);
    expect(getToken()).toBe("tb");
    expect(getRefreshToken()).toBe("rb");
  });

  test("session A's delayed refresh rejection cannot clear session B", async () => {
    const refreshResponse = deferred<Response>();
    fetchMock.mockImplementation((url) =>
      isRefresh(url) ? refreshResponse.promise : Promise.resolve(jsonResponse(401, {})),
    );
    const request = authedFetch("/api/v1/runs");
    await vi.waitFor(() => expect(fetchMock.mock.calls.filter(([url]) => isRefresh(url))).toHaveLength(1));

    persistSession(session("tb", "rb"));
    refreshResponse.resolve(jsonResponse(401, {}));

    expect((await request).status).toBe(401);
    expect(getToken()).toBe("tb");
    expect(getRefreshToken()).toBe("rb");
    expect(consumeSignedOut()).toBe(false);
  });

  test("session B starts its own refresh while session A's refresh remains pending", async () => {
    const refreshA = deferred<Response>();
    const refreshB = deferred<Response>();
    fetchMock.mockImplementation((url, init) => {
      if (isRefresh(url)) {
        const { refreshToken } = JSON.parse(String(init?.body)) as { refreshToken: string };
        return refreshToken === "r1" ? refreshA.promise : refreshB.promise;
      }
      return Promise.resolve(bearer(init) === "Bearer tb2" ? jsonResponse(200, {}) : jsonResponse(401, {}));
    });

    const requestA = authedFetch("/api/v1/runs");
    await vi.waitFor(() => expect(fetchMock.mock.calls.filter(([url]) => isRefresh(url))).toHaveLength(1));
    persistSession(session("tb", "rb"));
    const requestB = authedFetch("/api/v1/results/1");
    await vi.waitFor(() => expect(fetchMock.mock.calls.filter(([url]) => isRefresh(url))).toHaveLength(2));

    refreshA.resolve(jsonResponse(200, session("ta2", "ra2")));
    expect((await requestA).status).toBe(401);
    const secondRequestB = authedFetch("/api/v1/results/2");
    await vi.waitFor(() => expect(fetchMock.mock.calls.filter(([url]) => isRefresh(url))).toHaveLength(2));

    refreshB.resolve(jsonResponse(200, session("tb2", "rb2")));
    expect((await requestB).status).toBe(200);
    expect((await secondRequestB).status).toBe(200);
    expect(getToken()).toBe("tb2");
    expect(getRefreshToken()).toBe("rb2");
    expect(fetchMock.mock.calls.filter(([url]) => isRefresh(url))).toHaveLength(2);
  });

  test("a rejected refresh signs the user out and hands the original 401 back", async () => {
    fetchMock.mockImplementation(() => Promise.resolve(jsonResponse(401, {})));
    const res = await authedFetch("/api/v1/runs");
    expect(res.status).toBe(401);
    expect(getToken()).toBeNull();
    expect(getRefreshToken()).toBeNull();
    expect(consumeSignedOut()).toBe(true);
  });

  test("a refresh without a stored refresh token is a rejection too", async () => {
    localStorage.removeItem("anubis.auth.refreshToken");
    fetchMock.mockImplementation(() => Promise.resolve(jsonResponse(401, {})));
    expect((await authedFetch("/api/v1/runs")).status).toBe(401);
    expect(fetchMock.mock.calls.filter(([url]) => isRefresh(url))).toHaveLength(0);
    expect(getToken()).toBeNull();
    expect(consumeSignedOut()).toBe(true);
  });

  test("an unreachable refresh keeps the session: the 401 is the caller's error, nobody is signed out", async () => {
    fetchMock.mockImplementation((url) =>
      isRefresh(url) ? Promise.reject(new TypeError("network down")) : Promise.resolve(jsonResponse(401, {})),
    );
    const res = await authedFetch("/api/v1/runs");
    expect(res.status).toBe(401);
    expect(getToken()).toBe("t1");
    expect(getRefreshToken()).toBe("r1");
    expect(consumeSignedOut()).toBe(false);
  });

  test("a 5xx, a 429 or a malformed refresh answer is transient too", async () => {
    fetchMock.mockImplementation((url) => Promise.resolve(isRefresh(url) ? jsonResponse(503, {}) : jsonResponse(401, {})));
    expect((await authedFetch("/api/v1/runs")).status).toBe(401);
    fetchMock.mockImplementation((url) => Promise.resolve(isRefresh(url) ? jsonResponse(429, {}) : jsonResponse(401, {})));
    expect((await authedFetch("/api/v1/runs")).status).toBe(401);
    fetchMock.mockImplementation((url) =>
      Promise.resolve(isRefresh(url) ? jsonResponse(200, { unexpected: true }) : jsonResponse(401, {})),
    );
    expect((await authedFetch("/api/v1/runs")).status).toBe(401);
    fetchMock.mockImplementation((url) =>
      Promise.resolve(isRefresh(url) ? new Response("not json", { status: 200 }) : jsonResponse(401, {})),
    );
    expect((await authedFetch("/api/v1/runs")).status).toBe(401);
    expect(getToken()).toBe("t1");
    expect(consumeSignedOut()).toBe(false);
  });

  test("after a successful refresh the request is retried once, never twice", async () => {
    fetchMock.mockImplementation((url) => Promise.resolve(isRefresh(url) ? jsonResponse(200, session("t2", "r2")) : jsonResponse(401, {})));
    const res = await authedFetch("/api/v1/runs");
    expect(res.status).toBe(401);
    expect(fetchMock.mock.calls.filter(([url]) => String(url).endsWith("/api/v1/runs"))).toHaveLength(2);
    expect(fetchMock.mock.calls.filter(([url]) => isRefresh(url))).toHaveLength(1);
    expect(getToken()).toBe("t2");
  });

  test("a request without a stored token goes out unauthenticated and a 401 needs no refresh call", async () => {
    localStorage.clear();
    fetchMock.mockImplementation((_url, init) => Promise.resolve(bearer(init) === null ? jsonResponse(401, {}) : jsonResponse(500, {})));
    const res = await authedFetch("/api/v1/runs");
    expect(res.status).toBe(401);
    expect(fetchMock.mock.calls.filter(([url]) => isRefresh(url))).toHaveLength(0);
  });

  test("a body without a content type goes out as JSON, and a caller's own content type stays", async () => {
    fetchMock.mockImplementation(() => Promise.resolve(jsonResponse(200, {})));
    await authedFetch("/api/v1/x", { method: "POST", body: "{}" });
    await authedFetch("/api/v1/x", { method: "POST", body: "a", headers: { "Content-Type": "text/plain" } });
    expect(new Headers(fetchMock.mock.calls[0][1]?.headers).get("Content-Type")).toBe("application/json");
    expect(new Headers(fetchMock.mock.calls[1][1]?.headers).get("Content-Type")).toBe("text/plain");
  });

  test("a caller's own Authorization header never overrides the stored session's absence", async () => {
    localStorage.clear();
    fetchMock.mockImplementation(() => Promise.resolve(jsonResponse(200, {})));
    await authedFetch("/api/v1/x", { headers: { Authorization: "Bearer forged" } });
    expect(bearer(fetchMock.mock.calls[0][1])).toBeNull();
  });
});

describe("the refresh lock", () => {
  const fetchMock = vi.fn<(url: string, init?: RequestInit) => Promise<Response>>();

  beforeEach(() => {
    vi.stubGlobal("fetch", fetchMock);
    fetchMock.mockReset();
    persistSession(session("t1", "r1"));
    consumeSignedOut();
    fetchMock.mockImplementation((url, init) =>
      Promise.resolve(
        isRefresh(url) ? jsonResponse(200, session("t2", "r2")) : jsonResponse(bearer(init) === "Bearer t2" ? 200 : 401, {}),
      ),
    );
  });

  afterEach(() => {
    vi.unstubAllGlobals();
    localStorage.clear();
    consumeSignedOut();
  });

  test("with Web Locks the refresh runs inside the lock", async () => {
    const request = vi.fn(<T,>(_name: string, callback: () => Promise<T>) => callback());
    vi.stubGlobal("navigator", { locks: { request } });
    expect((await authedFetch("/api/v1/runs")).status).toBe(200);
    expect(request).toHaveBeenCalledWith("anubis.auth.refresh", expect.any(Function));
  });

  test("a lock that cannot be acquired runs the refresh unserialised", async () => {
    vi.stubGlobal("navigator", { locks: { request: () => Promise.reject(new DOMException("denied", "SecurityError")) } });
    expect((await authedFetch("/api/v1/runs")).status).toBe(200);
    expect(getToken()).toBe("t2");
  });

  test("a lock that fails after the refresh ran is not retried, so the refresh is never made twice", async () => {
    const request = vi.fn(async <T,>(_name: string, callback: () => Promise<T>) => {
      await callback();
      throw new Error("lock lost");
    });
    vi.stubGlobal("navigator", { locks: { request } });
    await expect(authedFetch("/api/v1/runs")).rejects.toThrow("lock lost");
    expect(fetchMock.mock.calls.filter(([url]) => isRefresh(url))).toHaveLength(1);
  });

  test("a tab that waited for the lock adopts the pair another tab stored instead of replaying", async () => {
    const request = vi.fn(<T,>(_name: string, callback: () => Promise<T>) => {
      // The previous holder rotated the pair of the same session while this tab waited.
      localStorage.setItem("anubis.auth.token", "t9");
      localStorage.setItem("anubis.auth.refreshToken", "r9");
      return callback();
    });
    vi.stubGlobal("navigator", { locks: { request } });
    fetchMock.mockImplementation((url, init) =>
      Promise.resolve(isRefresh(url) ? jsonResponse(500, {}) : jsonResponse(bearer(init) === "Bearer t9" ? 200 : 401, {})),
    );
    expect((await authedFetch("/api/v1/runs")).status).toBe(200);
    expect(fetchMock.mock.calls.filter(([url]) => isRefresh(url))).toHaveLength(0);
  });

  test("a rejection while another tab already rotated the pair adopts that pair, and the session lives", async () => {
    fetchMock.mockImplementation((url, init) => {
      if (isRefresh(url)) {
        // The refresh is rejected (replayed outside the grace), but a sibling tab has stored the winner's pair meanwhile.
        localStorage.setItem("anubis.auth.token", "t9");
        localStorage.setItem("anubis.auth.refreshToken", "r9");
        return Promise.resolve(jsonResponse(401, {}));
      }
      return Promise.resolve(jsonResponse(bearer(init) === "Bearer t9" ? 200 : 401, {}));
    });
    expect((await authedFetch("/api/v1/runs")).status).toBe(200);
    expect(getToken()).toBe("t9");
    expect(consumeSignedOut()).toBe(false);
  });
});

describe("refreshPairDetached", () => {
  afterEach(() => vi.unstubAllGlobals());

  test("returns the new pair without touching the stored session", async () => {
    persistSession(session("t1", "r1"));
    vi.stubGlobal("fetch", vi.fn(() => Promise.resolve(jsonResponse(200, session("t2", "r2")))));
    expect(await refreshPairDetached("r1")).toEqual({ token: "t2", refreshToken: "r2" });
    expect(getToken()).toBe("t1");
  });

  test("is null on a rejection", async () => {
    vi.stubGlobal("fetch", vi.fn(() => Promise.resolve(jsonResponse(401, {}))));
    expect(await refreshPairDetached("r1")).toBeNull();
  });
});

describe("transport helpers", () => {
  test("ApiError carries the status and the body", () => {
    const err = new ApiError(429, { title: "Too Many Requests" });
    expect(err.status).toBe(429);
    expect(err.body).toEqual({ title: "Too Many Requests" });
    expect(err.message).toBe("API 429");
  });

  test("shouldRetryQuery never retries a 4xx and gives a transient failure two retries", () => {
    expect(shouldRetryQuery(0, new ApiError(404, null))).toBe(false);
    expect(shouldRetryQuery(0, new ApiError(503, null))).toBe(true);
    expect(shouldRetryQuery(1, new TypeError("network"))).toBe(true);
    expect(shouldRetryQuery(2, new TypeError("network"))).toBe(false);
  });

  test("safeJson reads a JSON body and answers null for anything else", async () => {
    expect(await safeJson(jsonResponse(200, { a: 1 }))).toEqual({ a: 1 });
    expect(await safeJson(new Response("not json"))).toBeNull();
  });

  test("isTimeoutError recognises the deadline's rejection only", () => {
    expect(isTimeoutError(new DOMException("t", "TimeoutError"))).toBe(true);
    expect(isTimeoutError(new DOMException("t", "AbortError"))).toBe(false);
    expect(isTimeoutError(new Error("t"))).toBe(false);
  });

  test("timeoutSignal is a signal where the runtime has AbortSignal.timeout, and undefined where it has not", () => {
    expect(timeoutSignal()).toBeInstanceOf(AbortSignal);
    const original = AbortSignal.timeout;
    Object.defineProperty(AbortSignal, "timeout", { value: undefined, configurable: true });
    try {
      expect(timeoutSignal()).toBeUndefined();
    } finally {
      Object.defineProperty(AbortSignal, "timeout", { value: original, configurable: true });
    }
  });
});

describe("jsonRequest and hasStatus", () => {
  const fetchMock = vi.fn<(url: string, init?: RequestInit) => Promise<Response>>();

  beforeEach(() => {
    vi.stubGlobal("fetch", fetchMock);
    fetchMock.mockReset();
    persistSession(session("t1", "r1"));
  });

  afterEach(() => {
    vi.unstubAllGlobals();
    localStorage.clear();
  });

  test("a 2xx answer is its JSON body, asked for with the bearer token", async () => {
    fetchMock.mockResolvedValue(jsonResponse(200, { items: [] }));

    await expect(jsonRequest("/api/v1/runs")).resolves.toEqual({ items: [] });

    expect(bearer(fetchMock.mock.calls[0][1])).toBe("Bearer t1");
  });

  test("any other answer is an ApiError with the status and the problem body", async () => {
    fetchMock.mockResolvedValue(jsonResponse(503, { title: "Service Unavailable" }));

    const error = await jsonRequest("/api/v1/runs").catch((e: unknown) => e);

    expect(error).toBeInstanceOf(ApiError);
    expect((error as ApiError).body).toEqual({ title: "Service Unavailable" });
    expect(hasStatus(error, 503)).toBe(true);
    expect(hasStatus(error, 404)).toBe(false);
    expect(hasStatus(new Error("API 503"), 503)).toBe(false);
  });
});

describe("problemDetail", () => {
  test("is the detail sentence of a problem body, and null for anything that is not one", () => {
    expect(problemDetail(new ApiError(503, { status: 503, detail: "The store cannot answer" }))).toBe("The store cannot answer");
    expect(problemDetail(new ApiError(503, { detail: 5 }))).toBeNull();
    expect(problemDetail(new ApiError(503, {}))).toBeNull();
    expect(problemDetail(new ApiError(503, null))).toBeNull();
    expect(problemDetail(new ApiError(503, "text"))).toBeNull();
    expect(problemDetail(new Error("API 503"))).toBeNull();
  });
});
