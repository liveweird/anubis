import { Suspense } from "react";
import { afterEach, beforeEach, describe, expect, test, vi } from "vitest";
import userEvent from "@testing-library/user-event";
import { Route, Routes, useLocation } from "react-router-dom";
import { act, renderWithProviders, screen, waitFor } from "../test/render";
import { jsonResponse } from "../test/http";
import { consumeSignedOut, flagSignedOut } from "../authStore";
import Login from "./Login";

function DestinationProbe() {
  const location = useLocation();
  return <div>{`${location.pathname}${location.search}${location.hash}`}</div>;
}

const SESSION = { token: "access-1", expiresAt: 1, refreshToken: "refresh-1", refreshExpiresAt: 2 };

describe("Login", () => {
  const fetchMock = vi.fn<(url: string, init?: RequestInit) => Promise<Response>>();

  beforeEach(() => {
    fetchMock.mockReset();
    vi.stubGlobal("fetch", fetchMock);
  });

  afterEach(() => {
    vi.unstubAllGlobals();
    // The signed-out notice flag is module-level state: a test that flags it without rendering the page must not leak it.
    consumeSignedOut();
  });

  async function submit(email = "me@anubis.test", password = "correct-horse") {
    const user = userEvent.setup();
    await user.type(screen.getByLabelText("Email"), email);
    await user.type(screen.getByLabelText("Password"), password);
    await user.click(screen.getByRole("button", { name: "Sign in" }));
  }

  function renderRoutes(route: string, state?: unknown, landing = "/runs") {
    return renderWithProviders(
      <Routes>
        <Route path="/login" element={<Login />} />
        <Route path="*" element={<DestinationProbe />} />
        <Route path={landing} element={<DestinationProbe />} />
      </Routes>,
      { route, state },
    );
  }

  test("an empty submit says what is missing and sends nothing", async () => {
    renderWithProviders(<Login />, { route: "/login" });

    await userEvent.setup().click(screen.getByRole("button", { name: "Sign in" }));

    expect(await screen.findByText("Email is required")).toBeInTheDocument();
    expect(screen.getByText("Password is required")).toBeInTheDocument();
    expect(fetchMock).not.toHaveBeenCalled();
  });

  test("a successful sign-in keeps the session and lands on the runs", async () => {
    fetchMock.mockResolvedValue(jsonResponse(200, SESSION));
    renderRoutes("/login");

    await submit();

    expect(await screen.findByText("/runs")).toBeInTheDocument();
    expect(localStorage.getItem("anubis.auth.token")).toBe("access-1");
    expect(JSON.parse(String(fetchMock.mock.calls[0][1]?.body))).toEqual({ email: "me@anubis.test", password: "correct-horse" });
  });

  test("a sign-in restores the deep link: path, query AND fragment", async () => {
    fetchMock.mockResolvedValue(jsonResponse(200, SESSION));
    renderRoutes("/login", { from: { pathname: "/runs/abc", search: "?page=2", hash: "#anubis/docs.v1" } });

    await submit();

    expect(await screen.findByText("/runs/abc?page=2#anubis/docs.v1")).toBeInTheDocument();
  });

  test("a saved path without query or fragment is restored bare", async () => {
    fetchMock.mockResolvedValue(jsonResponse(200, SESSION));
    renderRoutes("/login", { from: { pathname: "/runs/abc" } });

    await submit();

    expect(await screen.findByText("/runs/abc")).toBeInTheDocument();
  });

  test("a wrong email or password says so and keeps the form", async () => {
    fetchMock.mockResolvedValue(jsonResponse(401, { title: "Unauthorized", status: 401 }));
    renderWithProviders(<Login />, { route: "/login" });

    await submit();

    expect(await screen.findByText("Invalid email or password")).toBeInTheDocument();
    expect(localStorage.getItem("anubis.auth.token")).toBeNull();
    expect(screen.getByLabelText("Email")).toHaveValue("me@anubis.test");
  });

  test("a lockout (429) says sign-in is limited for now", async () => {
    fetchMock.mockResolvedValue(jsonResponse(429, { title: "Too Many Requests", status: 429 }));
    renderWithProviders(<Login />, { route: "/login" });

    await submit();

    expect(await screen.findByText("Sign-in is temporarily limited. Try again later.")).toBeInTheDocument();
  });

  test("any other status is named, and what the server wrote is never shown", async () => {
    fetchMock.mockResolvedValue(jsonResponse(500, { title: "<b>boom</b>", detail: "secret detail", status: 500 }));
    renderWithProviders(<Login />, { route: "/login" });

    await submit();

    expect(await screen.findByText("Login failed (500)")).toBeInTheDocument();
    expect(document.body.textContent).not.toContain("secret detail");
  });

  test("a network failure and a time-out each get their own sentence", async () => {
    fetchMock.mockRejectedValueOnce(new TypeError("offline"));
    renderWithProviders(<Login />, { route: "/login" });

    await submit();
    expect(await screen.findByText("Login failed. Check your connection and try again.")).toBeInTheDocument();

    fetchMock.mockRejectedValueOnce(new DOMException("t", "TimeoutError"));
    await userEvent.setup().click(screen.getByRole("button", { name: "Sign in" }));
    expect(await screen.findByText("The server took too long to answer. Try again.")).toBeInTheDocument();
  });

  test("the signed-out notice shows until the next attempt, and only once", async () => {
    flagSignedOut();
    fetchMock.mockResolvedValue(jsonResponse(401, {}));
    const first = renderWithProviders(<Login />, { route: "/login" });
    expect(screen.getByText("You've been signed out.")).toBeInTheDocument();

    await submit();
    await screen.findByText("Invalid email or password");
    expect(screen.queryByText("You've been signed out.")).not.toBeInTheDocument();

    first.unmount();
    renderWithProviders(<Login />, { route: "/login" });
    expect(screen.queryByText("You've been signed out.")).not.toBeInTheDocument();
  });

  test("a speculative render cannot consume the signed-out notice before commit", async () => {
    let release!: () => void;
    let ready = false;
    const gate = new Promise<void>((resolve) => { release = resolve; });
    function SuspendUntilReady() {
      if (!ready) throw gate;
      return null;
    }

    flagSignedOut();
    const view = renderWithProviders(
      <Suspense fallback={<p>loading login</p>}>
        <Login />
        <SuspendUntilReady />
      </Suspense>,
      { route: "/login" },
    );
    expect(screen.getByText("loading login")).toBeInTheDocument();

    await act(async () => {
      ready = true;
      release();
      await gate;
    });
    expect(screen.getByText("You've been signed out.")).toBeInTheDocument();

    view.unmount();
    renderWithProviders(<Login />, { route: "/login" });
    await waitFor(() => expect(screen.queryByText("You've been signed out.")).not.toBeInTheDocument());
  });

  test("the card names the app and titles the tab", () => {
    renderWithProviders(<Login />, { route: "/login" });

    expect(screen.getByRole("heading", { name: "Anubis" })).toBeInTheDocument();
    expect(document.title).toBe("Sign in · Anubis");
  });
});
