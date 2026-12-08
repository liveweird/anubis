import { afterEach, describe, expect, test, vi } from "vitest";
import { TOKEN_KEY } from "./api/session";
import { consumeSignedOut, flagSignedOut, notifyAuthChange, OVERVIEW_PATH, pendingSignedOut, signInDestination, subscribeAuth } from "./authStore";

afterEach(() => {
  consumeSignedOut();
});

describe("signInDestination", () => {
  test("is the overview when no deep link was saved", () => {
    expect(signInDestination(null)).toBe(OVERVIEW_PATH);
    expect(signInDestination({})).toBe(OVERVIEW_PATH);
    expect(signInDestination({ from: {} })).toBe(OVERVIEW_PATH);
  });

  test("is the saved path with its query AND its fragment", () => {
    expect(signInDestination({ from: { pathname: "/runs/abc", search: "?page=2", hash: "#anubis/docs.v1" } })).toBe(
      "/runs/abc?page=2#anubis/docs.v1",
    );
  });

  test("a pair's trend page keeps its query", () => {
    expect(signInDestination({ from: { pathname: "/trend", search: "?repo=x&pack=y" } })).toBe("/trend?repo=x&pack=y");
  });

  test("a bare path stays bare", () => {
    expect(signInDestination({ from: { pathname: "/runs/abc" } })).toBe("/runs/abc");
  });

  test("the root is the overview, keeping what followed it", () => {
    expect(signInDestination({ from: { pathname: "/", search: "?q=1", hash: "#x" } })).toBe("/?q=1#x");
  });
});

describe("the signed-out flag", () => {
  test("is one-shot: read without consuming, consumed once", () => {
    expect(pendingSignedOut()).toBe(false);
    flagSignedOut();
    expect(pendingSignedOut()).toBe(true);
    expect(pendingSignedOut()).toBe(true);
    expect(consumeSignedOut()).toBe(true);
    expect(pendingSignedOut()).toBe(false);
    expect(consumeSignedOut()).toBe(false);
  });
});

describe("subscribeAuth", () => {
  test("hears this tab's change and another tab's token write or cleared storage, not other keys, until unsubscribed", () => {
    const listener = vi.fn();
    const unsubscribe = subscribeAuth(listener);

    notifyAuthChange();
    window.dispatchEvent(new StorageEvent("storage", { key: TOKEN_KEY }));
    window.dispatchEvent(new StorageEvent("storage", { key: null }));
    expect(listener).toHaveBeenCalledTimes(3);

    window.dispatchEvent(new StorageEvent("storage", { key: "anubis.lang" }));
    expect(listener).toHaveBeenCalledTimes(3);

    unsubscribe();
    notifyAuthChange();
    window.dispatchEvent(new StorageEvent("storage", { key: TOKEN_KEY }));
    expect(listener).toHaveBeenCalledTimes(3);
  });
});
