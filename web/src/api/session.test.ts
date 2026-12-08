import { afterEach, describe, expect, test, vi } from "vitest";
import {
  clearSession,
  getSessionSnapshot,
  getToken,
  isSameSession,
  isSessionCurrent,
  persistRefreshedSession,
  persistSession,
  subscribeSessionIdentityChange,
  TOKEN_KEY,
} from "./session";

const pair = (token: string, refreshToken: string, refreshExpiresAt = 2) => ({ token, expiresAt: 1, refreshToken, refreshExpiresAt });

afterEach(() => localStorage.clear());

describe("the session", () => {
  test("a sign-in is a new logical session: each has an identity of its own", () => {
    persistSession(pair("a", "ra"));
    const first = getSessionSnapshot();
    persistSession(pair("b", "rb"));
    const second = getSessionSnapshot();

    expect(first.identity).not.toBeNull();
    expect(second.identity).not.toBe(first.identity);
    expect(isSessionCurrent(first)).toBe(false);
    expect(isSessionCurrent(second)).toBe(true);
  });

  test("a rotation keeps the identity and publishes the new pair", () => {
    persistSession(pair("a", "ra"));
    const before = getSessionSnapshot();

    const after = persistRefreshedSession(pair("a2", "ra2"), before);

    expect(after).toMatchObject({ token: "a2", refreshToken: "ra2", identity: before.identity });
    expect(isSameSession(before, after!)).toBe(false);
  });

  test("a rotation of a session that is no longer the stored one publishes nothing", () => {
    persistSession(pair("a", "ra"));
    const before = getSessionSnapshot();
    persistSession(pair("b", "rb"));

    expect(persistRefreshedSession(pair("a2", "ra2"), before)).toBeNull();
    expect(getToken()).toBe("b");
  });

  test("an answer that arrives after another tab stored an older pair of the same session is kept when it is the newer rotation", () => {
    persistSession(pair("a", "ra", 10));
    const sent = getSessionSnapshot();
    // Another tab refreshed with the same token a moment earlier: its (older) pair is what storage holds now.
    localStorage.setItem("anubis.auth.token", "other");
    localStorage.setItem("anubis.auth.refreshToken", "other-r");
    localStorage.setItem("anubis.auth.refreshExpiresAt", "11");

    const published = persistRefreshedSession(pair("newest", "newest-r", 12), sent);

    expect(published).toMatchObject({ token: "newest", refreshToken: "newest-r", identity: sent.identity });
    expect(getToken()).toBe("newest");
  });

  test("an answer that expires before the stored pair is dropped, and so is one for a session that was ended", () => {
    persistSession(pair("a", "ra", 10));
    const sent = getSessionSnapshot();
    localStorage.setItem("anubis.auth.token", "other");
    localStorage.setItem("anubis.auth.refreshToken", "other-r");
    localStorage.setItem("anubis.auth.refreshExpiresAt", "11");

    expect(persistRefreshedSession(pair("older", "older-r", 10), sent)).toBeNull();
    expect(getToken()).toBe("other");

    clearSession();
    expect(persistRefreshedSession(pair("late", "late-r", 99), sent)).toBeNull();
    expect(getToken()).toBeNull();
  });

  test("an answer that expires at the very instant the stored pair does is the newer one, of the same session", () => {
    persistSession(pair("a", "ra", 10));
    const sent = getSessionSnapshot();
    localStorage.setItem("anubis.auth.token", "other");
    localStorage.setItem("anubis.auth.refreshToken", "other-r");
    localStorage.setItem("anubis.auth.refreshExpiresAt", "11");

    expect(persistRefreshedSession(pair("equal", "equal-r", 11), sent)).toMatchObject({ token: "equal" });
  });

  test("a stored pair with no recorded expiry is replaced by an answer of the same session", () => {
    persistSession(pair("a", "ra", 10));
    const sent = getSessionSnapshot();
    localStorage.setItem("anubis.auth.token", "foreign");
    localStorage.removeItem("anubis.auth.refreshExpiresAt");

    expect(persistRefreshedSession(pair("b", "rb", 12), sent)).toMatchObject({ token: "b" });
  });

  test("clearing removes the pair and the identity, and tells the listeners", () => {
    persistSession(pair("a", "ra"));
    const listener = vi.fn();
    const unsubscribe = subscribeSessionIdentityChange(listener);

    clearSession();

    expect(listener).toHaveBeenCalledTimes(1);
    expect(getSessionSnapshot()).toMatchObject({ token: null, refreshToken: null, identity: null });
    unsubscribe();
    persistSession(pair("b", "rb"));
    expect(listener).toHaveBeenCalledTimes(1);
  });

  test("a token written without an identity gets one on first read, and keeps it", () => {
    localStorage.setItem(TOKEN_KEY, "foreign");

    const identity = getSessionSnapshot().identity;

    expect(identity).not.toBeNull();
    expect(getSessionSnapshot().identity).toBe(identity);
  });
});
