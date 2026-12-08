import { afterEach, beforeEach, describe, expect, test, vi } from "vitest";
import { jsonResponse } from "../test/http";
import { login, logout } from "./auth";
import { ApiError } from "./http";
import { getRefreshToken, getSessionSnapshot, getToken, persistSession } from "./session";

const PAIR = { token: "access-1", expiresAt: 1, refreshToken: "refresh-1", refreshExpiresAt: 2 };
const fetchMock = vi.fn<(url: string, init?: RequestInit) => Promise<Response>>();
const bodyOf = (init?: RequestInit) => JSON.parse(String(init?.body)) as unknown;
const bearer = (init?: RequestInit) => new Headers(init?.headers).get("Authorization");

beforeEach(() => {
  fetchMock.mockReset();
  vi.stubGlobal("fetch", fetchMock);
});

afterEach(() => {
  vi.unstubAllGlobals();
  localStorage.clear();
});

describe("login", () => {
  test("posts the credentials and keeps the pair as a new session", async () => {
    fetchMock.mockResolvedValue(jsonResponse(200, PAIR));

    expect(await login({ email: "me@anubis.test", password: "pw" })).toEqual(PAIR);

    expect(fetchMock.mock.calls[0][0]).toBe("/api/v1/login");
    expect(bodyOf(fetchMock.mock.calls[0][1])).toEqual({ email: "me@anubis.test", password: "pw" });
    expect(getToken()).toBe("access-1");
    expect(getRefreshToken()).toBe("refresh-1");
    expect(getSessionSnapshot().identity).not.toBeNull();
  });

  test.each([401, 429])("a %i is an ApiError and keeps no session", async (status) => {
    fetchMock.mockResolvedValue(jsonResponse(status, { title: "x", status }));

    await expect(login({ email: "a", password: "b" })).rejects.toMatchObject({ status, body: { status } });
    expect(await login({ email: "a", password: "b" }).catch((e: unknown) => e)).toBeInstanceOf(ApiError);
    expect(getToken()).toBeNull();
  });

  test("an answer that arrives after another sign-in took over the session is not kept", async () => {
    let answer!: (response: Response) => void;
    fetchMock.mockReturnValue(new Promise<Response>((resolve) => { answer = resolve; }));
    const pending = login({ email: "a", password: "b" });

    persistSession({ ...PAIR, token: "newer", refreshToken: "newer-refresh" });
    answer(jsonResponse(200, PAIR));
    await pending;

    expect(getToken()).toBe("newer");
  });
});

describe("logout", () => {
  beforeEach(() => persistSession(PAIR));

  test("clears the session first, then revokes the pair at the server", async () => {
    let storedWhenSent: string | null = "unset";
    fetchMock.mockImplementation(() => {
      storedWhenSent = getToken();
      return Promise.resolve(new Response(null, { status: 204 }));
    });

    await logout();

    expect(storedWhenSent).toBeNull();
    expect(fetchMock).toHaveBeenCalledTimes(1);
    expect(fetchMock.mock.calls[0][0]).toBe("/api/v1/logout");
    expect(bearer(fetchMock.mock.calls[0][1])).toBe("Bearer access-1");
    expect(bodyOf(fetchMock.mock.calls[0][1])).toEqual({ refreshToken: "refresh-1" });
  });

  test("with no session there is nothing to revoke", async () => {
    localStorage.clear();

    await logout();

    expect(fetchMock).not.toHaveBeenCalled();
  });

  test("an expired access token renews the pair detached and revokes the new one", async () => {
    fetchMock.mockImplementation((url, init) => {
      if (url === "/api/v1/refresh") return Promise.resolve(jsonResponse(200, { ...PAIR, token: "access-2", refreshToken: "refresh-2" }));
      return Promise.resolve(new Response(null, { status: bearer(init) === "Bearer access-2" ? 204 : 401 }));
    });

    await logout();

    expect(fetchMock.mock.calls.map(([url]) => url)).toEqual(["/api/v1/logout", "/api/v1/refresh", "/api/v1/logout"]);
    expect(bodyOf(fetchMock.mock.calls[1][1])).toEqual({ refreshToken: "refresh-1" });
    expect(bodyOf(fetchMock.mock.calls[2][1])).toEqual({ refreshToken: "refresh-2" });
    expect(getToken()).toBeNull();
  });

  test("an expired access token whose refresh is rejected ends without a second revoke", async () => {
    fetchMock.mockImplementation((url) =>
      Promise.resolve(url === "/api/v1/refresh" ? jsonResponse(401, {}) : new Response(null, { status: 401 })),
    );

    await logout();

    expect(fetchMock.mock.calls.map(([url]) => url)).toEqual(["/api/v1/logout", "/api/v1/refresh"]);
  });

  test("a 401 with no refresh token cannot be renewed", async () => {
    localStorage.removeItem("anubis.auth.refreshToken");
    fetchMock.mockResolvedValue(new Response(null, { status: 401 }));

    await logout();

    expect(fetchMock).toHaveBeenCalledTimes(1);
  });

  test("an unreachable server still signs out locally", async () => {
    fetchMock.mockRejectedValue(new TypeError("offline"));

    await expect(logout()).resolves.toBeUndefined();

    expect(getToken()).toBeNull();
  });
});
