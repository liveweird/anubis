import { describe, expect, test } from "vitest";
import { Route, Routes, useLocation } from "react-router-dom";
import { act, renderWithProviders, screen } from "./test/render";
import { TOKEN_KEY } from "./api/session";
import { RedirectIfAuthed, RequireAuth } from "./auth";
import { notifyAuthChange } from "./authStore";

function LocationProbe() {
  const location = useLocation();
  return (
    <div
      data-testid="location"
      data-pathname={location.pathname}
      data-search={location.search}
      data-hash={location.hash}
    />
  );
}

function TestRoutes() {
  return (
    <Routes>
      <Route path="/login" element={<RedirectIfAuthed><LoginProbe /></RedirectIfAuthed>} />
      <Route element={<RequireAuth />}>
        <Route path="/" element={<div>overview page</div>} />
        <Route path="/runs" element={<div>runs page</div>} />
        <Route path="/runs/:id" element={<LocationProbe />} />
      </Route>
    </Routes>
  );
}

function LoginProbe() {
  const location = useLocation();
  return <div data-testid="login" data-from={JSON.stringify((location.state as { from?: unknown } | null)?.from ?? null)}>login page</div>;
}

describe("route guards", () => {
  test("RequireAuth redirects an anonymous visitor to /login, remembering the path, query and fragment", () => {
    renderWithProviders(<TestRoutes />, { route: "/runs/7?page=2#anubis/docs.v1" });

    expect(screen.getByText("login page")).toBeInTheDocument();
    expect(JSON.parse(screen.getByTestId("login").dataset.from!)).toMatchObject({
      pathname: "/runs/7",
      search: "?page=2",
      hash: "#anubis/docs.v1",
    });
  });

  test("RequireAuth renders the outlet for a signed-in visitor", () => {
    localStorage.setItem(TOKEN_KEY, "token");

    renderWithProviders(<TestRoutes />, { route: "/runs" });

    expect(screen.getByText("runs page")).toBeInTheDocument();
  });

  test("RedirectIfAuthed bounces a signed-in visitor off /login to the overview", () => {
    localStorage.setItem(TOKEN_KEY, "token");

    renderWithProviders(<TestRoutes />, { route: "/login" });

    expect(screen.getByText("overview page")).toBeInTheDocument();
  });

  test("RedirectIfAuthed sends a signed-in visitor to the saved destination's query string and fragment", () => {
    localStorage.setItem(TOKEN_KEY, "token");

    renderWithProviders(<TestRoutes />, {
      route: "/login",
      state: { from: { pathname: "/runs/7", search: "?page=2", hash: "#anubis/docs.v1" } },
    });

    const destination = screen.getByTestId("location");
    expect(destination).toHaveAttribute("data-pathname", "/runs/7");
    expect(destination).toHaveAttribute("data-search", "?page=2");
    expect(destination).toHaveAttribute("data-hash", "#anubis/docs.v1");
  });

  test("guards follow the session as it changes under them", () => {
    localStorage.setItem(TOKEN_KEY, "token");
    renderWithProviders(<TestRoutes />, { route: "/runs" });
    expect(screen.getByText("runs page")).toBeInTheDocument();

    act(() => {
      localStorage.removeItem(TOKEN_KEY);
      notifyAuthChange();
    });

    expect(screen.getByText("login page")).toBeInTheDocument();
  });
});
