import { useState } from "react";
import { QueryClient, useMutation } from "@tanstack/react-query";
import { describe, expect, test } from "vitest";
import { act, fireEvent, renderWithProviders, screen, waitFor } from "../test/render";
import { clearSession, getSessionSnapshot, getToken, persistRefreshedSession, persistSession } from "../api/session";
import { bindSessionQueryCache } from "../utils/sessionQueryCache";
import SessionBoundary from "./SessionBoundary";

function session(token: string) {
  return { token, expiresAt: 1, refreshToken: `refresh-${token}`, refreshExpiresAt: 2 };
}

function ResultPanel({ request, published }: { request: () => Promise<string>; published: () => void }) {
  const [result, setResult] = useState("empty");
  const mutation = useMutation({
    mutationFn: request,
    onSuccess: (value) => {
      published();
      setResult(value);
    },
  });
  return (
    <div>
      <button onClick={() => mutation.mutate()}>Run</button>
      <span>{getToken()}:{result}</span>
    </div>
  );
}

describe("session boundary", () => {
  test("a late mutation cannot show the old session's result after a cross-tab switch", async () => {
    persistSession(session("token-a"));
    let release!: (value: string) => void;
    const response = new Promise<string>((resolve) => { release = resolve; });
    let publications = 0;
    const client = new QueryClient();
    const unbind = bindSessionQueryCache(client);
    try {
      renderWithProviders(
        <SessionBoundary>
          <ResultPanel request={() => response} published={() => { publications += 1; }} />
        </SessionBoundary>,
        { queryClient: client },
      );
      fireEvent.click(screen.getByRole("button", { name: "Run" }));
      expect(screen.getByText("token-a:empty")).toBeInTheDocument();

      await act(async () => {
        localStorage.setItem("anubis.auth.token", "token-b");
        localStorage.setItem("anubis.auth.sessionIdentity", "external-session-b");
        window.dispatchEvent(new StorageEvent("storage", {
          key: "anubis.auth.sessionIdentity",
          newValue: "external-session-b",
          storageArea: localStorage,
        }));
      });
      expect(screen.getByText("token-b:empty")).toBeInTheDocument();

      await act(async () => { release("A's private result"); });
      await waitFor(() => expect(publications).toBe(1));
      expect(screen.getByText("token-b:empty")).toBeInTheDocument();
      expect(screen.queryByText(/A's private result/)).not.toBeInTheDocument();
    } finally {
      unbind();
      client.clear();
    }
  });

  test("a new sign-in remounts local state, while token rotation keeps it", async () => {
    persistSession(session("token-a"));
    renderWithProviders(
      <SessionBoundary>
        <ResultPanel request={async () => "saved for A"} published={() => undefined} />
      </SessionBoundary>,
    );
    fireEvent.click(screen.getByRole("button", { name: "Run" }));
    await screen.findByText("token-a:saved for A");

    const beforeRefresh = getSessionSnapshot();
    await act(async () => {
      expect(persistRefreshedSession(session("token-a2"), beforeRefresh)).not.toBeNull();
    });
    // Not remounted: the local result survives the rotation (the token text itself only re-reads on the next render).
    expect(screen.getByText(/:saved for A$/)).toBeInTheDocument();

    await act(async () => { persistSession(session("token-b")); });
    expect(screen.getByText("token-b:empty")).toBeInTheDocument();
  });

  test("signing out keeps what is mounted (the route guard moves the page), and an anonymous start renders too", async () => {
    renderWithProviders(
      <SessionBoundary>
        <ResultPanel request={async () => "anonymous result"} published={() => undefined} />
      </SessionBoundary>,
    );
    fireEvent.click(screen.getByRole("button", { name: "Run" }));
    await screen.findByText(/:anonymous result$/);

    await act(async () => { persistSession(session("token-a")); });
    expect(screen.getByText(/^token-a:empty$/)).toBeInTheDocument();
    fireEvent.click(screen.getByRole("button", { name: "Run" }));
    await screen.findByText(/:anonymous result$/);

    await act(async () => { clearSession(); });
    expect(screen.getByText(/:anonymous result$/)).toBeInTheDocument();
  });
});
