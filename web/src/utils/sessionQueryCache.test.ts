import { QueryClient } from "@tanstack/react-query";
import { afterEach, describe, expect, test, vi } from "vitest";
import { clearSession, persistRefreshedSession, persistSession, getSessionSnapshot } from "../api/session";
import { bindSessionQueryCache, subscribeLogicalSession } from "./sessionQueryCache";

const pair = (token: string) => ({ token, expiresAt: 1, refreshToken: `r-${token}`, refreshExpiresAt: 2 });

afterEach(() => localStorage.clear());

describe("subscribeLogicalSession", () => {
  test("hears this tab's session changes and another tab's session keys, and nothing else", () => {
    const listener = vi.fn();
    const unsubscribe = subscribeLogicalSession(listener);

    persistSession(pair("a"));
    expect(listener).toHaveBeenCalledTimes(1);
    window.dispatchEvent(new StorageEvent("storage", { key: "anubis.auth.sessionIdentity" }));
    window.dispatchEvent(new StorageEvent("storage", { key: null }));
    expect(listener).toHaveBeenCalledTimes(3);
    window.dispatchEvent(new StorageEvent("storage", { key: "anubis.lang" }));
    expect(listener).toHaveBeenCalledTimes(3);

    unsubscribe();
    persistSession(pair("b"));
    window.dispatchEvent(new StorageEvent("storage", { key: null }));
    expect(listener).toHaveBeenCalledTimes(3);
  });
});

describe("bindSessionQueryCache", () => {
  test("a replaced or ended session empties the cache, a token rotation does not", async () => {
    persistSession(pair("a"));
    const client = new QueryClient();
    const unbind = bindSessionQueryCache(client);
    client.setQueryData(["runs"], ["kept"]);

    persistRefreshedSession(pair("a2"), getSessionSnapshot());
    expect(client.getQueryData(["runs"])).toEqual(["kept"]);

    persistSession(pair("b"));
    expect(client.getQueryData(["runs"])).toBeUndefined();

    client.setQueryData(["runs"], ["kept again"]);
    clearSession();
    expect(client.getQueryData(["runs"])).toBeUndefined();

    unbind();
    client.setQueryData(["runs"], ["after unbind"]);
    persistSession(pair("c"));
    expect(client.getQueryData(["runs"])).toEqual(["after unbind"]);
  });

  test("a storage event that changes nothing about the identity leaves the cache alone", () => {
    persistSession(pair("a"));
    const client = new QueryClient();
    const unbind = bindSessionQueryCache(client);
    client.setQueryData(["runs"], ["kept"]);

    window.dispatchEvent(new StorageEvent("storage", { key: "anubis.auth.token" }));

    expect(client.getQueryData(["runs"])).toEqual(["kept"]);
    unbind();
  });
});
