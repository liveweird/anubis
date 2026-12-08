import { afterEach, describe, expect, test, vi } from "vitest";
import { act, render, screen } from "@testing-library/react";
import { APP_VERSION } from "../changelog/version";
import { markChangelogSeen, useChangelogUnseen } from "./useChangelogSeen";

const STORAGE_KEY = "anubis.changelog";

function Probe() {
  return <p>{useChangelogUnseen() ? "unseen" : "seen"}</p>;
}

describe("the changelog's seen state", () => {
  afterEach(() => {
    vi.unstubAllGlobals();
  });

  test("a device that never read the changelog has it unseen, and marking it seen clears every mounted reader at once", () => {
    render(<><Probe /><Probe /></>);
    expect(screen.getAllByText("unseen")).toHaveLength(2);

    act(() => markChangelogSeen());

    expect(screen.getAllByText("seen")).toHaveLength(2);
    expect(JSON.parse(localStorage.getItem(STORAGE_KEY)!)).toEqual({ seenVersion: APP_VERSION });
  });

  test("an older seen version is still unseen", () => {
    localStorage.setItem(STORAGE_KEY, JSON.stringify({ seenVersion: "0.0.1" }));
    render(<Probe />);
    expect(screen.getByText("unseen")).toBeInTheDocument();
  });

  test("a stored state of the wrong shape or not JSON counts as never seen, and is replaced when marked", () => {
    localStorage.setItem(STORAGE_KEY, JSON.stringify({ seenVersion: 7 }));
    const { unmount } = render(<Probe />);
    expect(screen.getByText("unseen")).toBeInTheDocument();
    unmount();

    localStorage.setItem(STORAGE_KEY, "{not valid json");
    render(<Probe />);
    expect(screen.getByText("unseen")).toBeInTheDocument();
    act(() => markChangelogSeen());
    expect(JSON.parse(localStorage.getItem(STORAGE_KEY)!)).toEqual({ seenVersion: APP_VERSION });
  });

  test("when the storage refuses the write, this tab remembers the version in memory, so the dot is still dismissed", async () => {
    // A fresh copy of the module: its in-memory fallback starts empty and cannot leak into the other tests.
    vi.resetModules();
    const fresh = await import("./useChangelogSeen");
    function FreshProbe() {
      return <p>{fresh.useChangelogUnseen() ? "unseen" : "seen"}</p>;
    }
    vi.stubGlobal("localStorage", {
      getItem: () => null,
      setItem: () => {
        throw new Error("quota");
      },
    });
    render(<FreshProbe />);
    expect(screen.getByText("unseen")).toBeInTheDocument();

    expect(() => act(() => fresh.markChangelogSeen())).not.toThrow();

    expect(screen.getByText("seen")).toBeInTheDocument();
  });

  test("another tab marking it seen (a storage event on the key) clears the dot here, and a cleared storage brings it back", () => {
    render(<Probe />);
    expect(screen.getByText("unseen")).toBeInTheDocument();

    localStorage.setItem(STORAGE_KEY, JSON.stringify({ seenVersion: APP_VERSION }));
    act(() => {
      window.dispatchEvent(new StorageEvent("storage", { key: STORAGE_KEY }));
    });
    expect(screen.getByText("seen")).toBeInTheDocument();

    localStorage.clear();
    act(() => {
      window.dispatchEvent(new StorageEvent("storage", { key: null }));
    });
    expect(screen.getByText("unseen")).toBeInTheDocument();
  });

  test("a storage event of another key leaves the dot alone, and no listener outlives its readers", () => {
    const removed = vi.spyOn(window, "removeEventListener");
    const { unmount } = render(<Probe />);
    localStorage.setItem(STORAGE_KEY, JSON.stringify({ seenVersion: APP_VERSION }));
    act(() => {
      window.dispatchEvent(new StorageEvent("storage", { key: "anubis.lang" }));
    });
    // Nothing re-read: the snapshot was taken before the write, and an unrelated key does not notify.
    expect(screen.getByText("unseen")).toBeInTheDocument();

    unmount();
    expect(removed).toHaveBeenCalledWith("storage", expect.any(Function));
    removed.mockRestore();
  });
});
