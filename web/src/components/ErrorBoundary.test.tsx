import { afterEach, describe, expect, test, vi } from "vitest";
import userEvent from "@testing-library/user-event";
import { Link } from "react-router-dom";
import { renderWithProviders, screen } from "../test/render";
import ErrorBoundary, { RouteErrorBoundary } from "./ErrorBoundary";

function Boom(): never {
  throw new Error("render crash");
}

describe("ErrorBoundary", () => {
  afterEach(() => vi.restoreAllMocks());

  test("a render crash becomes the fallback, and the reload button reloads", async () => {
    vi.spyOn(console, "error").mockImplementation(() => undefined);
    const reload = vi.fn();
    vi.stubGlobal("location", { ...window.location, reload });
    try {
      renderWithProviders(<ErrorBoundary><Boom /></ErrorBoundary>);

      expect(screen.getByText("Something went wrong")).toBeInTheDocument();
      await userEvent.setup().click(screen.getByRole("button", { name: "Reload" }));
      expect(reload).toHaveBeenCalledTimes(1);
    } finally {
      vi.unstubAllGlobals();
    }
  });

  test("children render untouched when nothing throws", () => {
    renderWithProviders(<ErrorBoundary><p>fine</p></ErrorBoundary>);

    expect(screen.getByText("fine")).toBeInTheDocument();
  });

  test("the route boundary recovers when the location changes", async () => {
    vi.spyOn(console, "error").mockImplementation(() => undefined);
    let crash = true;
    function Maybe() {
      if (crash) throw new Error("render crash");
      return <p>recovered</p>;
    }
    renderWithProviders(<><Link to="/next">go</Link><RouteErrorBoundary><Maybe /></RouteErrorBoundary></>, { route: "/here" });
    expect(screen.getByText("Something went wrong")).toBeInTheDocument();

    crash = false;
    await userEvent.setup().click(screen.getByRole("link", { name: "go" }));

    expect(await screen.findByText("recovered")).toBeInTheDocument();
  });
});
