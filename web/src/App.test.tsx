import { afterEach, beforeEach, describe, expect, test, vi } from "vitest";
import userEvent from "@testing-library/user-event";
import { Link, useLocation } from "react-router-dom";
import { renderWithProviders, screen, waitFor } from "./test/render";
import { overview, packDetail, packList, packSummary, pairTrend, runPage, scorePoint } from "./test/fixtures";
import { jsonResponse } from "./test/http";
import { persistSession } from "./api/session";
import { consumeSignedOut } from "./authStore";
import { APP_VERSION } from "./changelog/version";
import i18n from "./i18n";
import App from "./App";

const SESSION = { token: "access-1", expiresAt: 1, refreshToken: "refresh-1", refreshExpiresAt: 2 };

function LocationProbe() {
  const { pathname, search, hash } = useLocation();
  return <p data-testid="where">{`${pathname}${search}${hash}`}</p>;
}

describe("App", () => {
  const fetchMock = vi.fn<(url: string, init?: RequestInit) => Promise<Response>>();

  beforeEach(() => {
    fetchMock.mockReset();
    // The runs list and the overview are empty and a pair has one result; every other call answers with nothing.
    fetchMock.mockImplementation((url) => {
      if (url.startsWith("/api/v1/runs?")) return Promise.resolve(jsonResponse(200, runPage([])));
      if (url === "/api/v1/overview") return Promise.resolve(jsonResponse(200, overview([])));
      if (url.startsWith("/api/v1/trend?")) return Promise.resolve(jsonResponse(200, pairTrend([scorePoint()])));
      if (url === "/api/v1/packs") return Promise.resolve(jsonResponse(200, packList([packSummary()])));
      if (url === "/api/v1/packs/docs.v1") return Promise.resolve(jsonResponse(200, packDetail()));
      return Promise.resolve(new Response(null, { status: 204 }));
    });
    vi.stubGlobal("fetch", fetchMock);
  });

  afterEach(async () => {
    vi.unstubAllGlobals();
    consumeSignedOut();
    await i18n.changeLanguage("en");
  });

  test("an anonymous visitor to a deep link meets the sign-in page, and signing in lands on that deep link with its fragment", async () => {
    fetchMock.mockImplementation((url) =>
      Promise.resolve(url === "/api/v1/login" ? jsonResponse(200, SESSION) : new Response(null, { status: 204 })),
    );
    renderWithProviders(<><App /><LocationProbe /></>, { route: "/runs/abc?page=2#anubis/docs.v1" });

    const user = userEvent.setup();
    await user.type(await screen.findByLabelText("Email"), "me@anubis.test");
    await user.type(screen.getByLabelText("Password"), "correct-horse");
    await user.click(screen.getByRole("button", { name: "Sign in" }));

    // The deep link's own page answers, at the deep link's address (the run is not there: 204 is no answer).
    await screen.findByRole("heading", { name: "Run abc" });
    expect(screen.getByTestId("where")).toHaveTextContent("/runs/abc?page=2#anubis/docs.v1");
  });

  test("an anonymous visitor to an evidence link signs in and lands on that card's run, at its fragment", async () => {
    fetchMock.mockImplementation((url) =>
      Promise.resolve(url === "/api/v1/login" ? jsonResponse(200, SESSION) : new Response(null, { status: 204 })),
    );
    renderWithProviders(<><App /><LocationProbe /></>, { route: "/runs/e2e-run-3#widgets/docs.v1" });

    const user = userEvent.setup();
    await user.type(await screen.findByLabelText("Email"), "me@anubis.test");
    await user.type(screen.getByLabelText("Password"), "correct-horse");
    await user.click(screen.getByRole("button", { name: "Sign in" }));

    await screen.findByRole("heading", { name: "Run e2e-run-3" });
    expect(screen.getByTestId("where")).toHaveTextContent("/runs/e2e-run-3#widgets/docs.v1");
  });

  test("an anonymous visitor to a pack's page, the link an ADR carries, signs in and lands on that page", async () => {
    fetchMock.mockImplementation((url) => {
      if (url === "/api/v1/login") return Promise.resolve(jsonResponse(200, SESSION));
      return Promise.resolve(url === "/api/v1/packs/docs.v1" ? jsonResponse(200, packDetail()) : new Response(null, { status: 204 }));
    });
    renderWithProviders(<><App /><LocationProbe /></>, { route: "/packs/docs.v1" });

    const user = userEvent.setup();
    await user.type(await screen.findByLabelText("Email"), "me@anubis.test");
    await user.type(screen.getByLabelText("Password"), "correct-horse");
    await user.click(screen.getByRole("button", { name: "Sign in" }));

    await screen.findByRole("heading", { name: "docs.v1", level: 1 });
    expect(screen.getByTestId("where")).toHaveTextContent(/^\/packs\/docs\.v1$/);
    expect(screen.getByRole("link", { name: "Packs" })).toHaveAttribute("aria-current", "page");
  });

  test("an anonymous visitor to the root signs in and lands on the overview", async () => {
    fetchMock.mockImplementation((url) => {
      if (url === "/api/v1/login") return Promise.resolve(jsonResponse(200, SESSION));
      return Promise.resolve(url === "/api/v1/overview" ? jsonResponse(200, overview([])) : new Response(null, { status: 204 }));
    });
    renderWithProviders(<><App /><LocationProbe /></>, { route: "/" });

    const user = userEvent.setup();
    await user.type(await screen.findByLabelText("Email"), "me@anubis.test");
    await user.type(screen.getByLabelText("Password"), "correct-horse");
    await user.click(screen.getByRole("button", { name: "Sign in" }));

    await screen.findByRole("heading", { name: "Overview", level: 1 });
    expect(screen.getByTestId("where")).toHaveTextContent(/^\/$/);
  });

  test("a signed-in visitor sees the shell and the runs page", async () => {
    persistSession(SESSION);
    renderWithProviders(<App />, { route: "/runs" });

    expect(await screen.findByRole("heading", { name: "Runs" })).toBeInTheDocument();
    expect(await screen.findByRole("heading", { name: "No kept run yet" })).toBeInTheDocument();
    expect(screen.getByRole("link", { name: "Runs" })).toHaveAttribute("aria-current", "page");
    expect(screen.getByRole("link", { name: "Overview" })).not.toHaveAttribute("aria-current");
    expect(screen.getByRole("link", { name: "Skip to content" })).toHaveAttribute("href", "#main-content");
  });

  test("the skip link moves focus to the main area and leaves the address, and so a deep link's card, alone", async () => {
    persistSession(SESSION);
    renderWithProviders(<><App /><LocationProbe /></>, { route: "/runs?page=1#anubis/docs.v1" });
    await screen.findByRole("heading", { name: "Runs" });

    await userEvent.setup().click(screen.getByRole("link", { name: "Skip to content" }));

    expect(document.getElementById("main-content")).toHaveFocus();
    expect(screen.getByTestId("where")).toHaveTextContent("/runs?page=1#anubis/docs.v1");
  });

  test("every page has exactly one h1, its title: the sign-in page, the overview, a pair's trend, the runs, a run and the not-found page", async () => {
    const h1 = () => screen.getAllByRole("heading", { level: 1 }).map((heading) => heading.textContent);
    const login = renderWithProviders(<App />, { route: "/login" });
    await screen.findByLabelText("Email");
    expect(h1()).toEqual(["Anubis"]);
    login.unmount();

    persistSession(SESSION);
    for (const [route, title] of [
      ["/", "Overview"],
      ["/trend?repo=https%3A%2F%2Fgithub.com%2Fexample%2Fhammurabi&pack=buildtime.v0", "hammurabi · buildtime.v0"],
      ["/trend", "No kept result for this repo and pack"],
      ["/runs", "Runs"],
      ["/runs/abc", "Run abc"],
      ["/packs", "Packs"],
      ["/packs/docs.v1", "docs.v1"],
      ["/nothing/here", "Page not found"],
    ]) {
      const page = renderWithProviders(<App />, { route });
      await screen.findByRole("heading", { level: 1, name: title });
      expect(h1()).toEqual([title]);
      page.unmount();
    }
  });

  test("the root is the overview, in place: its query and fragment stay, and its nav item is the current one", async () => {
    persistSession(SESSION);
    renderWithProviders(<><App /><LocationProbe /></>, { route: "/?a=1#b" });

    await screen.findByRole("heading", { name: "Overview", level: 1 });
    expect(screen.getByTestId("where")).toHaveTextContent("/?a=1#b");
    expect(screen.getByRole("link", { name: "Overview" })).toHaveAttribute("aria-current", "page");
    expect(screen.getByRole("link", { name: "Runs" })).not.toHaveAttribute("aria-current");
  });

  test("a pair's trend page keeps the overview's nav item current", async () => {
    persistSession(SESSION);
    renderWithProviders(<App />, { route: "/trend?repo=https%3A%2F%2Fgithub.com%2Fexample%2Fhammurabi&pack=buildtime.v0" });

    await screen.findByRole("heading", { name: "hammurabi · buildtime.v0", level: 1 });
    expect(screen.getByRole("link", { name: "Overview" })).toHaveAttribute("aria-current", "page");
    expect(screen.getByRole("link", { name: "Runs" })).not.toHaveAttribute("aria-current");
  });

  test("the packs list and a pack's page keep the Packs nav item current, and no other", async () => {
    persistSession(SESSION);
    const list = renderWithProviders(<App />, { route: "/packs" });
    await screen.findByRole("heading", { name: "Packs", level: 1 });
    expect(screen.getByRole("link", { name: "Packs" })).toHaveAttribute("aria-current", "page");
    expect(screen.getByRole("link", { name: "Overview" })).not.toHaveAttribute("aria-current");
    expect(screen.getByRole("link", { name: "Runs" })).not.toHaveAttribute("aria-current");
    list.unmount();

    renderWithProviders(<App />, { route: "/packs/docs.v1" });
    await screen.findByRole("heading", { name: "docs.v1", level: 1 });
    expect(screen.getByRole("link", { name: "Packs" })).toHaveAttribute("aria-current", "page");
  });

  test("a signed-in visit to /login goes on to the overview", async () => {
    persistSession(SESSION);
    renderWithProviders(<App />, { route: "/login" });

    expect(await screen.findByRole("heading", { name: "Overview", level: 1 })).toBeInTheDocument();
  });

  test("an unknown address is the not-found page, with the way back to the overview, and no nav item is current", async () => {
    persistSession(SESSION);
    renderWithProviders(<App />, { route: "/nothing/here" });

    expect(await screen.findByRole("heading", { name: "Page not found" })).toBeInTheDocument();
    expect(screen.getByRole("link", { name: "Go to the overview" })).toHaveAttribute("href", "/");
    expect(screen.getByRole("link", { name: "Runs" })).not.toHaveAttribute("aria-current");
    expect(screen.getByRole("link", { name: "Overview" })).not.toHaveAttribute("aria-current");
  });

  test("a page below the runs keeps the nav item active, and the nav closes on a click (mobile)", async () => {
    persistSession(SESSION);
    renderWithProviders(<App />, { route: "/runs/abc" });
    await screen.findByRole("heading", { name: "Run abc" });
    expect(screen.getByRole("link", { name: "Runs" })).toHaveAttribute("aria-current", "page");

    const user = userEvent.setup();
    const burger = screen.getByLabelText("Open or close the navigation");
    await user.click(burger);
    expect(burger).toHaveAttribute("aria-expanded", "true");
    await user.click(screen.getByRole("link", { name: "Runs" }));
    await waitFor(() => expect(burger).toHaveAttribute("aria-expanded", "false"));
  });

  test("signing out ends the session, revokes it at the server, and shows the sign-in page with its notice", async () => {
    persistSession(SESSION);
    renderWithProviders(<App />, { route: "/runs" });
    await screen.findByRole("heading", { name: "Runs" });

    const user = userEvent.setup();
    await user.click(screen.getByRole("button", { name: /^Account/ }));
    await user.click(screen.getByRole("button", { name: "Sign out" }));

    expect(await screen.findByLabelText("Email")).toBeInTheDocument();
    expect(screen.getByText("You've been signed out.")).toBeInTheDocument();
    expect(localStorage.getItem("anubis.auth.token")).toBeNull();
    await waitFor(() => expect(fetchMock.mock.calls.map(([url]) => url)).toContain("/api/v1/logout"));
  });

  test("signing out of a deep page and signing in again lands on the overview, not on the page signed out from", async () => {
    fetchMock.mockImplementation((url) => {
      if (url === "/api/v1/login") return Promise.resolve(jsonResponse(200, SESSION));
      if (url === "/api/v1/overview") return Promise.resolve(jsonResponse(200, overview([])));
      if (url.startsWith("/api/v1/runs?")) return Promise.resolve(jsonResponse(200, runPage([])));
      return Promise.resolve(new Response(null, { status: 204 }));
    });
    persistSession(SESSION);
    renderWithProviders(<><App /><LocationProbe /></>, { route: "/runs?page=1" });
    await screen.findByRole("heading", { name: "Runs" });

    const user = userEvent.setup();
    await user.click(screen.getByRole("button", { name: /^Account/ }));
    await user.click(screen.getByRole("button", { name: "Sign out" }));
    await user.type(await screen.findByLabelText("Email"), "me@anubis.test");
    await user.type(screen.getByLabelText("Password"), "correct-horse");
    await user.click(screen.getByRole("button", { name: "Sign in" }));

    await screen.findByRole("heading", { name: "Overview", level: 1 });
    expect(screen.getByTestId("where")).toHaveTextContent(/^\/$/);
  });

  test("a refresh the server rejects signs the user out where they stand", async () => {
    persistSession(SESSION);
    function Caller() {
      return <Link to="/runs" onClick={() => void import("./api/http").then((m) => m.authedFetch("/api/v1/runs"))}>load</Link>;
    }
    renderWithProviders(<><App /><Caller /></>, { route: "/runs" });
    await screen.findByRole("heading", { name: "Runs" });
    fetchMock.mockImplementation(() => Promise.resolve(jsonResponse(401, {})));

    await userEvent.setup().click(screen.getByRole("link", { name: "load" }));

    expect(await screen.findByLabelText("Email")).toBeInTheDocument();
    expect(screen.getByText("You've been signed out.")).toBeInTheDocument();
  });

  test("the language switch changes the page's words and is kept", async () => {
    persistSession(SESSION);
    renderWithProviders(<App />, { route: "/runs" });
    await screen.findByRole("heading", { name: "Runs" });

    const user = userEvent.setup();
    await user.click(screen.getByRole("button", { name: /^Account/ }));
    await user.click(screen.getByLabelText("Polski"));

    expect(await screen.findByRole("heading", { name: "Uruchomienia" })).toBeInTheDocument();
    expect(screen.getByRole("link", { name: "Zestawienie" })).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Wyloguj" })).toBeInTheDocument();
    expect(document.documentElement.lang).toBe("pl");
    expect(localStorage.getItem("anubis.lang")).toBe("pl");
  });

  test("the version in the navigation foot opens the changelog, which is then the current page and clears the what's-new dot", async () => {
    persistSession(SESSION);
    renderWithProviders(<App />, { route: "/runs" });
    await screen.findByRole("heading", { name: "Runs" });
    expect(screen.getByTitle("What's new")).toBeInTheDocument();

    const user = userEvent.setup();
    const stamp = screen.getByRole("link", { name: `v${APP_VERSION}` });
    expect(stamp).not.toHaveAttribute("aria-current");
    await user.click(stamp);

    expect(await screen.findByRole("heading", { name: "Changelog", level: 1 })).toBeInTheDocument();
    expect(screen.getByRole("link", { name: `v${APP_VERSION}` })).toHaveAttribute("aria-current", "page");
    expect(screen.getByRole("heading", { name: `v${APP_VERSION}`, level: 2 })).toBeInTheDocument();
    // The page marks the version seen in an effect after it renders, so the dot clears a moment after the heading appears.
    await waitFor(() => expect(screen.queryByTitle("What's new")).toBeNull());
    expect(screen.getByRole("link", { name: "Runs" })).not.toHaveAttribute("aria-current");
  });

  test("the account menu leads to the changelog too", async () => {
    persistSession(SESSION);
    renderWithProviders(<App />, { route: "/runs" });
    await screen.findByRole("heading", { name: "Runs" });

    const user = userEvent.setup();
    await user.click(screen.getByRole("button", { name: /^Account/ }));
    await user.click(screen.getByRole("link", { name: /^Changelog/ }));

    expect(await screen.findByRole("heading", { name: "Changelog", level: 1 })).toBeInTheDocument();
  });

  test("an anonymous visitor to the changelog signs in and lands on it", async () => {
    fetchMock.mockImplementation((url) =>
      Promise.resolve(url === "/api/v1/login" ? jsonResponse(200, SESSION) : new Response(null, { status: 204 })),
    );
    renderWithProviders(<><App /><LocationProbe /></>, { route: "/changelog" });

    const user = userEvent.setup();
    await user.type(await screen.findByLabelText("Email"), "me@anubis.test");
    await user.type(screen.getByLabelText("Password"), "correct-horse");
    await user.click(screen.getByRole("button", { name: "Sign in" }));

    await screen.findByRole("heading", { name: "Changelog", level: 1 });
    expect(screen.getByTestId("where")).toHaveTextContent(/^\/changelog$/);
  });

  test("the sign-in page is in the visitor's language too, and the tab title follows", async () => {
    await i18n.changeLanguage("pl");
    renderWithProviders(<App />, { route: "/login" });

    expect(await screen.findByLabelText("E-mail")).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Zaloguj się" })).toBeInTheDocument();
    expect(document.title).toBe("Zaloguj się · Anubis");
  });
});
