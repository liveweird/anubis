import { afterEach, beforeEach, describe, expect, test, vi } from "vitest";
import userEvent from "@testing-library/user-event";
import { Route, Routes, useLocation } from "react-router-dom";
import { act, renderWithProviders, screen, within } from "../test/render";
import { acceptance, pairTrend, problem, scorePoint } from "../test/fixtures";
import { jsonResponse } from "../test/http";
import i18n from "../i18n";
import Trend from "./Trend";

// The real chart is tested on its own (components/ScoreTrendChart.test.tsx); recharts measures a layout that happy-dom does not have.
vi.mock("../components/ScoreTrendChart", () => ({
  default: ({ points, ariaLabel }: { points: { label: string; score: number | null }[]; ariaLabel: string }) => (
    <div role="img" aria-label={ariaLabel} data-points={points.map((point) => `${point.label}=${point.score}`).join(",")} />
  ),
}));

function Where() {
  const { pathname, search, hash } = useLocation();
  return <p data-testid="where">{`${pathname}${search}${hash}`}</p>;
}

const ADDRESS = "https://github.com/example/hammurabi";
const QUERY = `repo=${encodeURIComponent(ADDRESS)}&pack=buildtime.v0`;

function renderTrend(search = `?${QUERY}`) {
  return renderWithProviders(
    <Routes>
      <Route path="/trend" element={<><Trend /><Where /></>} />
      <Route path="*" element={<Where />} />
    </Routes>,
    { route: `/trend${search}` },
  );
}

// Newest first, as the server sends them.
const newest = scorePoint({ resultId: 13, runId: "run-3", at: "2026-12-03T10:00:00Z", verdict: "FAIL", score: 50, commit: "ffffffffeeeeeeee" });
const middle = scorePoint({ resultId: 12, runId: "run a/b", at: "2026-12-02T10:00:00Z", verdict: "ERROR", score: null, commit: null });
const oldest = scorePoint({ resultId: 11, runId: "run-1", at: "2026-12-01T10:00:00Z", verdict: "PASS", score: 80, commit: "0123456789abcdef" });

describe("Trend", () => {
  const fetchMock = vi.fn<(url: string, init?: RequestInit) => Promise<Response>>();

  beforeEach(() => {
    fetchMock.mockReset();
    vi.stubGlobal("fetch", fetchMock);
  });

  afterEach(async () => {
    vi.unstubAllGlobals();
    await act(() => i18n.changeLanguage("en"));
  });

  function serve(page = pairTrend([newest, middle, oldest])) {
    fetchMock.mockImplementation(() => Promise.resolve(jsonResponse(200, page)));
  }

  test("says it is loading, then names the pair and lists its results newest first, each a link to its card", async () => {
    serve();
    renderTrend();

    expect(screen.getByLabelText("Loading")).toBeInTheDocument();
    const table = await screen.findByRole("table", { name: "Kept results of hammurabi, buildtime.v0" });

    expect(fetchMock.mock.calls[0][0]).toBe(`/api/v1/trend?repo=${encodeURIComponent(ADDRESS)}&pack=buildtime.v0&page=1&pageSize=100`);
    expect(screen.getByRole("heading", { name: "hammurabi · buildtime.v0", level: 1 })).toBeInTheDocument();
    expect(document.title).toBe("hammurabi · buildtime.v0 · Anubis");
    expect(screen.getByText(ADDRESS)).toBeInTheDocument();
    expect(screen.getByRole("link", { name: "To the overview" })).toHaveAttribute("href", "/");
    expect(within(table).getAllByRole("columnheader").map((header) => header.textContent)).toEqual(["Finished", "Verdict", "Score", "Commit"]);
    const rows = within(table).getAllByRole("row").slice(1);
    expect(rows.map((row) => row.textContent)).toEqual([
      "2026-12-03 10:00 UTCFail50fffffff",
      "2026-12-02 10:00 UTCError——",
      "2026-12-01 10:00 UTCPass800123456",
    ]);
    expect(within(rows[0]).getByRole("link")).toHaveAttribute("href", "/runs/run-3#hammurabi/buildtime.v0");
    expect(within(rows[1]).getByRole("link")).toHaveAttribute("href", "/runs/run%20a%2Fb#hammurabi/buildtime.v0");
    expect(screen.getByText("3 results")).toBeInTheDocument();
    expect(screen.queryByRole("navigation", { name: "Pages of results" })).not.toBeInTheDocument();
  });

  test("has no accepted-baselines section when nobody re-accepted one", async () => {
    serve();
    renderTrend();
    await screen.findByRole("table", { name: "Kept results of hammurabi, buildtime.v0" });

    expect(screen.queryByRole("heading", { name: "Accepted baselines" })).not.toBeInTheDocument();
  });

  test("lists the accepted baselines between the chart and the results, newest first, the reason as text", async () => {
    const newer = acceptance({ id: 2, oldValue: 8, newValue: 12, reason: "**second** <i>one</i>", acceptedAt: "2026-12-07T08:00:00Z" });
    serve(pairTrend([newest, middle, oldest], { acceptances: [newer, acceptance()] }));
    renderTrend();

    const table = await screen.findByRole("table", { name: "Accepted baselines of hammurabi, buildtime.v0" });

    const rows = within(table).getAllByRole("row").slice(1);
    expect(rows.map((row) => Array.from(row.children).map((cell) => cell.textContent))).toEqual([
      ["2026-12-07 08:00 UTC", "ci-times · spread", "8 → 12", "**second** <i>one</i>"],
      ["2026-12-05 09:30 UTC", "ci-times · spread", "5 → 8", "a new, explained suppression"],
    ]);
    expect(table.querySelector("i, strong")).toBeNull();
    const tables = screen.getAllByRole("table").map((each) => each.getAttribute("aria-label"));
    expect(tables).toEqual(["Accepted baselines of hammurabi, buildtime.v0", "Kept results of hammurabi, buildtime.v0"]);
  });

  test("a page past the last still lists the accepted baselines", async () => {
    serve(pairTrend([], { page: 9, total: 3, acceptances: [acceptance()] }));
    renderTrend(`?${QUERY}&page=9`);

    expect(await screen.findByText("There are no results on this page.")).toBeInTheDocument();
    expect(screen.getByRole("table", { name: "Accepted baselines of hammurabi, buildtime.v0" })).toBeInTheDocument();
  });

  test("charts the scores oldest first, with a gap for a result without one, and says them in words", async () => {
    serve();
    renderTrend();

    const chart = await screen.findByRole("img", { name: /^hammurabi · buildtime\.v0: / });
    expect(chart).toHaveAttribute("aria-label", "hammurabi · buildtime.v0: Trend of 2 values: first 80, last 50, lowest 50, highest 80");
    expect(chart).toHaveAttribute("data-points", "2026-12-01 10:00 UTC=80,2026-12-02 10:00 UTC=null,2026-12-03 10:00 UTC=50");
  });

  test("fewer than two scores is a sentence instead of a chart, and the table is still there", async () => {
    serve(pairTrend([newest, middle]));
    renderTrend();

    expect(await screen.findByText("A chart needs at least two results with a score.")).toBeInTheDocument();
    expect(screen.queryByRole("img")).not.toBeInTheDocument();
    expect(screen.getByRole("table", { name: "Kept results of hammurabi, buildtime.v0" })).toBeInTheDocument();
  });

  test("pages: the address's page is asked for, the pager moves on and keeps the pair in the address", async () => {
    fetchMock.mockImplementation((url) =>
      Promise.resolve(jsonResponse(200, pairTrend([url.includes("page=2") ? oldest : newest], { page: url.includes("page=2") ? 2 : 1, total: 150 }))),
    );
    renderTrend(`?${QUERY}&page=2`);
    const user = userEvent.setup();

    expect(await screen.findByText("2026-12-01 10:00 UTC")).toBeInTheDocument();
    expect(fetchMock.mock.calls[0][0]).toContain("&page=2&pageSize=100");
    expect(screen.getByText("150 results")).toBeInTheDocument();
    const pager = screen.getByRole("navigation", { name: "Pages of results" });

    await user.click(within(pager).getByRole("button", { name: "First page" }));

    expect(await screen.findByText("2026-12-03 10:00 UTC")).toBeInTheDocument();
    const where = screen.getByTestId("where").textContent ?? "";
    expect(new URLSearchParams(where.slice(where.indexOf("?"))).get("repo")).toBe(ADDRESS);
    expect(where).toContain("pack=buildtime.v0");
    expect(where).toContain("page=1");
  });

  test("a page past the last says there are no results on it, and still the total", async () => {
    serve(pairTrend([], { page: 9, total: 3 }));
    renderTrend(`?${QUERY}&page=9`);

    expect(await screen.findByText("There are no results on this page.")).toBeInTheDocument();
    expect(screen.queryByRole("table")).not.toBeInTheDocument();
    expect(screen.getByText("3 results")).toBeInTheDocument();
  });

  test("a page the address spells badly is the first", async () => {
    serve();
    renderTrend(`?${QUERY}&page=abc`);
    await screen.findByRole("table");

    expect(fetchMock.mock.calls[0][0]).toContain("&page=1&pageSize=100");
  });

  test.each([
    ["no repo", `?pack=buildtime.v0`],
    ["no pack", `?repo=${encodeURIComponent(ADDRESS)}`],
    ["an empty repo", `?repo=&pack=buildtime.v0`],
    ["an empty pack", `?repo=${encodeURIComponent(ADDRESS)}&pack=`],
  ])("%s is the not-found page, with no call to the server", async (_name, search) => {
    renderTrend(search);

    expect(await screen.findByRole("heading", { name: "No kept result for this repo and pack", level: 1 })).toBeInTheDocument();
    expect(document.title).toBe("No kept result for this repo and pack · Anubis");
    expect(screen.getByRole("link", { name: "To the overview" })).toHaveAttribute("href", "/");
    expect(fetchMock).not.toHaveBeenCalled();
  });

  test.each([404, 400])("the server's %i is the not-found page", async (status) => {
    fetchMock.mockImplementation(() => Promise.resolve(jsonResponse(status, problem(status, "x"))));
    renderTrend();

    expect(await screen.findByRole("heading", { name: "No kept result for this repo and pack", level: 1 })).toBeInTheDocument();
    expect(screen.queryByRole("table")).not.toBeInTheDocument();
  });

  test("a store that cannot answer (503) is said so under the pair's heading and can be tried again", async () => {
    let calls = 0;
    fetchMock.mockImplementation(() => {
      calls += 1;
      return Promise.resolve(calls === 1 ? jsonResponse(503, { status: 503 }) : jsonResponse(200, pairTrend([newest, oldest])));
    });
    renderTrend();

    expect(await screen.findByText("The store cannot answer")).toBeInTheDocument();
    expect(screen.getByRole("heading", { name: "buildtime.v0", level: 1 })).toBeInTheDocument();
    await userEvent.setup().click(screen.getByRole("button", { name: "Try again" }));

    expect(await screen.findByRole("table", { name: "Kept results of hammurabi, buildtime.v0" })).toBeInTheDocument();
  });

  test("any other failure says the report could not be loaded", async () => {
    fetchMock.mockImplementation(() => Promise.resolve(jsonResponse(500, { status: 500 })));
    renderTrend();

    expect(await screen.findByText("The report could not be loaded")).toBeInTheDocument();
  });

  test("it speaks Polish when the language is", async () => {
    await i18n.changeLanguage("pl");
    serve();
    renderTrend();

    expect(await screen.findByRole("table", { name: "Zapisane wyniki: hammurabi, buildtime.v0" })).toBeInTheDocument();
    expect(screen.getByRole("link", { name: "Do zestawienia" })).toBeInTheDocument();
    expect(screen.getByText("3 wyniki")).toBeInTheDocument();
    expect(screen.getByText("Niezaliczone")).toBeInTheDocument();
    expect(within(screen.getByRole("table")).getAllByRole("columnheader").map((header) => header.textContent)).toEqual(["Koniec", "Werdykt", "Wynik", "Commit"]);
  });
});
