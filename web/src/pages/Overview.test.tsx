import { afterEach, beforeEach, describe, expect, test, vi } from "vitest";
import userEvent from "@testing-library/user-event";
import { Route, Routes, useLocation } from "react-router-dom";
import { act, renderWithProviders, screen, within } from "../test/render";
import { overview, overviewCell, runnerHealth } from "../test/fixtures";
import { answerBy, jsonResponse } from "../test/http";
import i18n from "../i18n";
import Overview from "./Overview";

function Where() {
  const { pathname, search, hash } = useLocation();
  return <p data-testid="where">{`${pathname}${search}${hash}`}</p>;
}

function renderOverview() {
  return renderWithProviders(
    <Routes>
      <Route path="/" element={<Overview />} />
      <Route path="*" element={<Where />} />
    </Routes>,
    { route: "/" },
  );
}

const HAMMURABI = "https://github.com/example/hammurabi";
const TOADIE = "https://github.com/example/toadie";

// Down, level, up, no earlier score and no score at all: every state a cell can be in; hammurabi never kept docs.v1.
const cells = [
  overviewCell(
    { runId: "run-3", at: "2026-12-08T09:00:00Z" },
    { id: 1, repo: HAMMURABI, name: "hammurabi", pack: "buildtime.v0", verdict: "FAIL", score: 50, previousScore: 75 },
  ),
  overviewCell(
    { runId: "run a/b", at: "2026-12-07T12:00:00Z" },
    { id: 2, repo: TOADIE, name: "toadie", pack: "buildtime.v0", verdict: "NOT_APPLICABLE", score: null, previousScore: 50 },
  ),
  overviewCell(
    { runId: "run-2", at: "2026-12-04T12:00:00Z" },
    { id: 3, repo: TOADIE, name: "toadie", pack: "docs.v1", verdict: "PASS", score: 90, previousScore: 87 },
  ),
  overviewCell(
    { runId: "run-1", at: "2026-12-08T11:59:30Z" },
    { id: 4, repo: "https://github.com/example/astrolabe", name: "astrolabe", pack: "docs.v1", verdict: "PASS", score: 70, previousScore: 70 },
  ),
  overviewCell(
    { runId: "run-0", at: "2026-11-24T12:00:00Z" },
    { id: 5, repo: "https://github.com/example/anubis", name: "anubis", pack: "docs.v1", verdict: "PASS", score: 60, previousScore: null },
  ),
];

describe("Overview", () => {
  const fetchMock = vi.fn<(url: string, init?: RequestInit) => Promise<Response>>();

  beforeEach(() => {
    fetchMock.mockReset();
    vi.stubGlobal("fetch", fetchMock);
    // The ages are told against the moment the answer arrived: pin it (only the Date, so the waits keep their real timers).
    vi.useFakeTimers({ toFake: ["Date"] });
    vi.setSystemTime(new Date("2026-12-08T12:00:00Z"));
  });

  afterEach(async () => {
    vi.useRealTimers();
    vi.unstubAllGlobals();
    await act(() => i18n.changeLanguage("en"));
  });

  function serve(body: unknown = overview(cells), runner: unknown = runnerHealth()) {
    fetchMock.mockImplementation(
      answerBy({ "/api/v1/overview": () => jsonResponse(200, body), "/api/v1/runner": () => jsonResponse(200, runner) }),
    );
  }

  test("says it is loading, titles the tab, then lays the pairs out as repos by packs", async () => {
    serve();
    renderOverview();

    expect(screen.getByLabelText("Loading")).toBeInTheDocument();
    const table = await screen.findByRole("table", { name: "Latest results by repo and pack" });

    expect(screen.getByRole("heading", { name: "Overview", level: 1 })).toBeInTheDocument();
    expect(document.title).toBe("Overview · Anubis");
    expect(within(table).getAllByRole("columnheader").map((header) => header.textContent)).toEqual(["Repo", "buildtime.v0", "docs.v1"]);
    const rows = within(table).getAllByRole("row").slice(1);
    expect(rows.map((row) => within(row).getByRole("rowheader").textContent)).toEqual([
      "anubishttps://github.com/example/anubis",
      "astrolabehttps://github.com/example/astrolabe",
      "hammurabihttps://github.com/example/hammurabi",
      "toadiehttps://github.com/example/toadie",
    ]);
  });

  test("the runner's health is a line above the matrix, and a late runner an alert there", async () => {
    serve();
    const { unmount } = renderWithProviders(<Overview />);
    const line = await screen.findByText("Runner: due run 12 minutes ago · sweep 3 hours ago (40 results)");
    const table = await screen.findByRole("table", { name: "Latest results by repo and pack" });
    expect(line.compareDocumentPosition(table) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
    unmount();

    serve(overview(cells), runnerHealth({ status: "STALE", reasons: [{ code: "NO_RECENT_ATTEMPT", kind: "DUE", at: "2026-12-08T07:00:00Z", count: null, note: null }] }));
    renderOverview();
    expect(await screen.findByText("The runner is late")).toBeInTheDocument();
    expect(await screen.findByRole("table", { name: "Latest results by repo and pack" })).toBeInTheDocument();
  });

  test("a pack's column header links to the pack's catalogue page", async () => {
    serve();
    renderOverview();
    const table = await screen.findByRole("table", { name: "Latest results by repo and pack" });
    const user = userEvent.setup();

    const docs = within(table).getByRole("columnheader", { name: "docs.v1" });
    expect(within(docs).getByRole("link", { name: "docs.v1" })).toHaveAttribute("href", "/packs/docs.v1");
    expect(within(table).getByRole("link", { name: "buildtime.v0" })).toHaveAttribute("href", "/packs/buildtime.v0");
    await user.click(within(docs).getByRole("link", { name: "docs.v1" }));
    expect(await screen.findByTestId("where")).toHaveTextContent(/^\/packs\/docs\.v1$/);
  });

  test("a filled cell has the verdict, the score, the change since last, how long ago and the trend link", async () => {
    serve();
    renderOverview();
    const table = await screen.findByRole("table", { name: "Latest results by repo and pack" });
    const [anubis, astrolabe, hammurabi, toadie] = within(table).getAllByRole("row").slice(1);

    const down = within(hammurabi).getAllByRole("cell")[0];
    expect(within(down).getByText("Fail")).toBeInTheDocument();
    expect(within(down).getByRole("link", { name: "Score 50, hammurabi, buildtime.v0: open the result" })).toHaveTextContent("Score 50");
    expect(within(down).getByRole("img", { name: "−25 since last" })).toBeInTheDocument();
    expect(within(down).getByText("3 hours ago")).toHaveAttribute("datetime", "2026-12-08T09:00:00Z");
    expect(within(down).getByText("3 hours ago")).toHaveAttribute("title", "2026-12-08 09:00 UTC");
    expect(within(down).getByRole("link", { name: "hammurabi, buildtime.v0: trend" })).toHaveTextContent("Trend");

    const up = within(toadie).getAllByRole("cell")[1];
    expect(within(up).getByText("Pass")).toBeInTheDocument();
    expect(within(up).getByRole("img", { name: "+3 since last" })).toBeInTheDocument();
    expect(within(up).getByText("4 days ago")).toBeInTheDocument();

    const level = within(astrolabe).getAllByRole("cell")[1];
    expect(within(level).getByRole("img", { name: "no change since last" })).toBeInTheDocument();
    expect(within(level).getByText("this minute")).toBeInTheDocument();

    const first = within(anubis).getAllByRole("cell")[1];
    expect(within(first).getByRole("link", { name: "Score 60, anubis, docs.v1: open the result" })).toHaveTextContent("Score 60");
    expect(within(first).queryByRole("img")).not.toBeInTheDocument();
    expect(within(first).getByText("2 weeks ago")).toBeInTheDocument();

    const unscored = within(toadie).getAllByRole("cell")[0];
    expect(within(unscored).getByText("Not applicable")).toBeInTheDocument();
    expect(within(unscored).getByRole("link", { name: "No score, toadie, buildtime.v0: open the result" })).toHaveTextContent("No score");
    expect(within(unscored).queryByRole("img")).not.toBeInTheDocument();
  });

  test("a result kept more than 30 days ago is dimmed and says how long, never hidden", async () => {
    serve(overview([
      // Exactly 30 days before the pinned now: still current.
      overviewCell({ runId: "run-edge", at: "2026-11-08T12:00:00Z" }, { id: 11, repo: HAMMURABI, name: "hammurabi", pack: "docs.v1", score: 80 }),
      // 30 days and a second.
      overviewCell({ runId: "run-over", at: "2026-11-08T11:59:59Z" }, { id: 12, repo: HAMMURABI, name: "hammurabi", pack: "buildtime.v0", score: 70 }),
      overviewCell({ runId: "run-old", at: "2026-10-27T12:00:00Z" }, { id: 13, repo: TOADIE, name: "toadie", pack: "docs.v1", verdict: "FAIL", score: 40 }),
      overviewCell({ runId: "run-new", at: "2026-12-07T12:00:00Z" }, { id: 14, repo: TOADIE, name: "toadie", pack: "buildtime.v0", score: 90 }),
    ]));
    renderOverview();
    const table = await screen.findByRole("table", { name: "Latest results by repo and pack" });
    const [hammurabi, toadie] = within(table).getAllByRole("row").slice(1);
    const [overCell, edgeCell] = within(hammurabi).getAllByRole("cell");
    const [newCell, oldCell] = within(toadie).getAllByRole("cell");

    expect(edgeCell).not.toContainElement(within(edgeCell).queryByText(/Last kept/));
    expect(edgeCell.querySelector("[data-stale]")).toBeNull();
    expect(newCell.querySelector("[data-stale]")).toBeNull();

    const over = overCell.querySelector("[data-stale]");
    expect(over).toHaveAttribute("title", "Last kept 30 days ago");
    expect(over).toHaveStyle({ opacity: "0.8" });
    expect(within(overCell).getByText("Last kept 30 days ago")).toBeInTheDocument();

    // The verdict, the score and the links stay: dimmed, not hidden.
    const old = oldCell.querySelector("[data-stale]");
    expect(old).toHaveAttribute("title", "Last kept 42 days ago");
    expect(within(oldCell).getByText("Last kept 42 days ago")).toBeInTheDocument();
    expect(within(oldCell).getByText("Fail")).toBeVisible();
    expect(within(oldCell).getByRole("link", { name: "Score 40, toadie, docs.v1: open the result" })).toHaveTextContent("Score 40");
    expect(within(oldCell).getByRole("link", { name: "toadie, docs.v1: trend" })).toBeVisible();
  });

  test("a stale cell says its age in Polish, with the plural of the number", async () => {
    await i18n.changeLanguage("pl");
    serve(overview([
      overviewCell({ at: "2026-10-27T12:00:00Z" }, { id: 21, repo: TOADIE, name: "toadie", pack: "docs.v1" }),
      overviewCell({ at: "2026-11-06T12:00:00Z" }, { id: 22, repo: TOADIE, name: "toadie", pack: "buildtime.v0" }),
      overviewCell({ at: "2026-11-05T12:00:00Z" }, { id: 23, repo: HAMMURABI, name: "hammurabi", pack: "docs.v1" }),
    ]));
    renderOverview();

    const table = await screen.findByRole("table", { name: "Najnowsze wyniki według repozytorium i pakietu" });
    expect(within(table).getByText("Ostatnio zapisany 42 dni temu")).toBeInTheDocument();
    expect(within(table).getByText("Ostatnio zapisany 32 dni temu")).toBeInTheDocument();
    expect(within(table).getByText("Ostatnio zapisany 33 dni temu")).toBeInTheDocument();
  });

  test("a pair nobody kept says so in words, not in a dash alone", async () => {
    serve();
    renderOverview();
    const table = await screen.findByRole("table", { name: "Latest results by repo and pack" });
    const hammurabi = within(table).getAllByRole("row")[3];

    const empty = within(hammurabi).getAllByRole("cell")[1];
    expect(empty).toHaveTextContent("No kept result");
    expect(within(empty).queryByRole("link")).not.toBeInTheDocument();
  });

  test("the score opens the card in the run that kept it, the trend link the pair's trend page", async () => {
    serve();
    renderOverview();
    const user = userEvent.setup();

    const open = await screen.findByRole("link", { name: "No score, toadie, buildtime.v0: open the result" });
    expect(open).toHaveAttribute("href", "/runs/run%20a%2Fb#toadie/buildtime.v0");
    await user.click(open);
    expect(await screen.findByTestId("where")).toHaveTextContent("/runs/run%20a%2Fb#toadie/buildtime.v0");
  });

  test("the trend link names the pair in its query", async () => {
    serve();
    renderOverview();
    const user = userEvent.setup();

    const trend = await screen.findByRole("link", { name: "hammurabi, buildtime.v0: trend" });
    expect(trend).toHaveAttribute("href", "/trend?repo=https%3A%2F%2Fgithub.com%2Fexample%2Fhammurabi&pack=buildtime.v0");
    await user.click(trend);
    expect(await screen.findByTestId("where")).toHaveTextContent("/trend?repo=https%3A%2F%2Fgithub.com%2Fexample%2Fhammurabi&pack=buildtime.v0");
  });

  test("more pairs than the overview shows is said, with its limit", async () => {
    serve(overview(cells, { truncated: true }));
    renderOverview();

    expect(await screen.findByText("More pairs are kept than the overview shows (its limit is 5).")).toBeInTheDocument();
    expect(screen.getByRole("table")).toBeInTheDocument();
  });

  test("no pair is said as no kept run yet, with how one is kept", async () => {
    serve(overview([]));
    renderOverview();

    expect(await screen.findByRole("heading", { name: "No kept run yet" })).toBeInTheDocument();
    expect(screen.getByText("anubis run --all").tagName).toBe("CODE");
    expect(screen.queryByRole("table")).not.toBeInTheDocument();
    expect(screen.queryByText(/More pairs/)).not.toBeInTheDocument();
  });

  test("a store that cannot answer (503) is said so and can be tried again", async () => {
    let calls = 0;
    fetchMock.mockImplementation((url) => {
      if (url === "/api/v1/runner") return Promise.resolve(jsonResponse(200, runnerHealth()));
      calls += 1;
      return Promise.resolve(calls === 1 ? jsonResponse(503, { status: 503 }) : jsonResponse(200, overview(cells)));
    });
    renderOverview();

    expect(await screen.findByText("The store cannot answer")).toBeInTheDocument();
    await userEvent.setup().click(screen.getByRole("button", { name: "Try again" }));

    expect(await screen.findByRole("table", { name: "Latest results by repo and pack" })).toBeInTheDocument();
  });

  test("any other failure says the report could not be loaded", async () => {
    fetchMock.mockImplementation(() => Promise.resolve(jsonResponse(500, { status: 500 })));
    renderOverview();

    expect(await screen.findByText("The report could not be loaded")).toBeInTheDocument();
    // The runner's line fails on its own, and says so in one dimmed line.
    expect(await screen.findByText("Runner: status unavailable")).toBeInTheDocument();
  });

  test("it speaks Polish when the language is", async () => {
    await i18n.changeLanguage("pl");
    serve();
    renderOverview();

    const table = await screen.findByRole("table", { name: "Najnowsze wyniki według repozytorium i pakietu" });
    expect(screen.getByRole("heading", { name: "Zestawienie", level: 1 })).toBeInTheDocument();
    expect(within(table).getAllByRole("columnheader")[0]).toHaveTextContent("Repozytorium");
    expect(within(table).getByRole("link", { name: "Wynik 50, hammurabi, buildtime.v0: otwórz wynik" })).toHaveTextContent("Wynik 50");
    expect(within(table).getByText("3 godziny temu")).toBeInTheDocument();
    expect(within(table).getByRole("img", { name: "−25 od ostatniego" })).toBeInTheDocument();
    expect(within(table).getAllByText("Brak zapisanego wyniku")).toHaveLength(3);
  });
});
