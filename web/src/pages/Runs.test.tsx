import { afterEach, beforeEach, describe, expect, test, vi } from "vitest";
import userEvent from "@testing-library/user-event";
import { Route, Routes, useLocation } from "react-router-dom";
import { act, renderWithProviders, screen, waitFor, within } from "../test/render";
import { runPage, runSummary } from "../test/fixtures";
import { answerBy, jsonResponse } from "../test/http";
import i18n from "../i18n";
import Runs from "./Runs";

function Where() {
  const { pathname, search } = useLocation();
  return <p data-testid="where">{`${pathname}${search}`}</p>;
}

function renderRuns(route = "/runs") {
  return renderWithProviders(
    <Routes>
      <Route path="/runs" element={<><Runs /><Where /></>} />
      <Route path="/runs/:runId" element={<Where />} />
    </Routes>,
    { route },
  );
}

describe("Runs", () => {
  const fetchMock = vi.fn<(url: string, init?: RequestInit) => Promise<Response>>();

  beforeEach(() => {
    fetchMock.mockReset();
    vi.stubGlobal("fetch", fetchMock);
  });

  afterEach(async () => {
    vi.unstubAllGlobals();
    // The page is still mounted here: the switch back re-renders it, which is an update React wants inside act.
    await act(() => i18n.changeLanguage("en"));
  });

  const first = runSummary();
  const second = runSummary({
    id: "anubis-20261206T100000Z-000000",
    kind: "DUE",
    startedAt: "2026-12-06T10:00:00Z",
    results: 1,
    verdicts: { NOT_APPLICABLE: 1, ERROR: 1 },
  });

  test("says it is loading, titles the tab, then lists the runs newest first with their verdict counts as badges", async () => {
    fetchMock.mockImplementation(answerBy({ "/api/v1/runs?page=1&pageSize=20": () => jsonResponse(200, runPage([first, second])) }));
    renderRuns();

    expect(screen.getByLabelText("Loading")).toBeInTheDocument();
    const table = await screen.findByRole("table", { name: "Kept runs" });

    expect(screen.getByRole("heading", { name: "Runs", level: 1 })).toBeInTheDocument();
    expect(document.title).toBe("Runs · Anubis");
    expect(within(table).getAllByRole("columnheader").map((h) => h.textContent)).toEqual([
      "Started",
      "Kind",
      "Version",
      "Results",
      "Verdicts",
    ]);
    const rows = within(table).getAllByRole("row").slice(1);
    expect(rows).toHaveLength(2);
    expect(within(rows[0]).getByRole("rowheader")).toHaveTextContent("2026-12-07 10:00 UTC");
    expect(rows[0]).toHaveTextContent("Sweep");
    expect(rows[0]).toHaveTextContent("0.16.0");
    expect(within(rows[0]).getByText("2 Pass")).toBeInTheDocument();
    expect(within(rows[0]).getByText("1 Fail")).toBeInTheDocument();
    expect(rows[1]).toHaveTextContent("Due");
    expect(rows[1].textContent).toMatch(/1 Error.*1 Not applicable/);
    expect(screen.getByText("2 runs")).toBeInTheDocument();
    expect(screen.queryByRole("navigation", { name: "Pages of runs" })).not.toBeInTheDocument();
  });

  test("a row opens the run's report", async () => {
    fetchMock.mockImplementation(answerBy({ "/api/v1/runs?page=1&pageSize=20": () => jsonResponse(200, runPage([first, second])) }));
    renderRuns();
    const user = userEvent.setup();
    const table = await screen.findByRole("table", { name: "Kept runs" });
    const rows = within(table).getAllByRole("row").slice(1);

    expect(within(rows[0]).getByRole("link")).toHaveAttribute("href", "/runs/anubis-20261207T100000Z-ab12cd");
    await user.click(rows[1].querySelectorAll("td")[0]);
    expect(await screen.findByTestId("where")).toHaveTextContent("/runs/anubis-20261206T100000Z-000000");
  });

  test("a Ctrl or Cmd click on a row leaves it where it is, for the link to open in another tab", async () => {
    fetchMock.mockImplementation(answerBy({ "/api/v1/runs?page=1&pageSize=20": () => jsonResponse(200, runPage([first])) }));
    renderRuns();
    const user = userEvent.setup();
    const table = await screen.findByRole("table", { name: "Kept runs" });
    const cell = within(table).getAllByRole("row")[1].querySelectorAll("td")[0];

    await user.keyboard("{Control>}");
    await user.click(cell);
    await user.keyboard("{/Control}{Meta>}");
    await user.click(cell);
    await user.keyboard("{/Meta}");

    expect(screen.getByTestId("where")).toHaveTextContent("/runs");
    expect(screen.getByTestId("where")).not.toHaveTextContent("/runs/");
  });

  test("the started link navigates without the row navigating a second time", async () => {
    fetchMock.mockImplementation(answerBy({ "/api/v1/runs?page=1&pageSize=20": () => jsonResponse(200, runPage([first])) }));
    renderRuns();

    await userEvent.setup().click(await screen.findByRole("link", { name: "2026-12-07 10:00 UTC" }));

    expect(await screen.findByTestId("where")).toHaveTextContent("/runs/anubis-20261207T100000Z-ab12cd");
  });

  test("pages: the address's page is asked for, the pager moves on and says how many pages", async () => {
    fetchMock.mockImplementation((url) =>
      Promise.resolve(
        jsonResponse(200, runPage([url.includes("page=2") ? second : first], { page: url.includes("page=2") ? 2 : 1, total: 41 })),
      ),
    );
    renderRuns("/runs?page=2");
    const user = userEvent.setup();

    expect(await screen.findByText("2026-12-06 10:00 UTC")).toBeInTheDocument();
    expect(fetchMock.mock.calls[0][0]).toBe("/api/v1/runs?page=2&pageSize=20");
    expect(screen.getByText("41 runs")).toBeInTheDocument();
    const pager = screen.getByRole("navigation", { name: "Pages of runs" });

    await user.click(within(pager).getByRole("button", { name: "First page" }));

    expect(await screen.findByText("2026-12-07 10:00 UTC")).toBeInTheDocument();
    expect(screen.getByTestId("where")).toHaveTextContent("/runs?page=1");
    await user.click(within(pager).getByRole("button", { name: "Next page" }));
    await waitFor(() => expect(screen.getByTestId("where")).toHaveTextContent("/runs?page=2"));
    expect(await screen.findByText("2026-12-06 10:00 UTC")).toBeInTheDocument();
    expect(within(pager).getByRole("button", { name: "Previous page" })).toBeInTheDocument();
    expect(within(pager).getByRole("button", { name: "Last page" })).toBeInTheDocument();
  });

  test("a page the address spells badly is the first", async () => {
    fetchMock.mockImplementation(() => Promise.resolve(jsonResponse(200, runPage([first]))));
    renderRuns("/runs?page=abc");
    await screen.findByRole("table", { name: "Kept runs" });
    expect(fetchMock.mock.calls[0][0]).toBe("/api/v1/runs?page=1&pageSize=20");
  });

  test("a page past the last says there is nothing on it", async () => {
    fetchMock.mockImplementation(() => Promise.resolve(jsonResponse(200, runPage([], { page: 9, total: 3 }))));
    renderRuns("/runs?page=9");

    expect(await screen.findByText("There are no runs on this page.")).toBeInTheDocument();
    expect(screen.queryByRole("table")).not.toBeInTheDocument();
    expect(screen.getByText("3 runs")).toBeInTheDocument();
  });

  test("a zero or fractional page is the first", async () => {
    fetchMock.mockImplementation(() => Promise.resolve(jsonResponse(200, runPage([first]))));
    renderRuns("/runs?page=0");
    await screen.findByRole("table");
    expect(fetchMock.mock.calls[0][0]).toBe("/api/v1/runs?page=1&pageSize=20");
  });

  test("no kept run yet says how a run is kept", async () => {
    fetchMock.mockImplementation(() => Promise.resolve(jsonResponse(200, runPage([]))));
    renderRuns();

    expect(await screen.findByRole("heading", { name: "No kept run yet" })).toBeInTheDocument();
    expect(screen.getByText("anubis run --all").tagName).toBe("CODE");
    expect(screen.getByText(/hourly agent/)).toBeInTheDocument();
    expect(screen.queryByRole("table")).not.toBeInTheDocument();
  });

  test("a store that cannot answer (503) is said so and can be tried again", async () => {
    let calls = 0;
    fetchMock.mockImplementation(() => {
      calls += 1;
      return Promise.resolve(calls === 1 ? jsonResponse(503, { status: 503 }) : jsonResponse(200, runPage([first])));
    });
    renderRuns();

    expect(await screen.findByText("The store cannot answer")).toBeInTheDocument();
    await userEvent.setup().click(screen.getByRole("button", { name: "Try again" }));

    expect(await screen.findByRole("table", { name: "Kept runs" })).toBeInTheDocument();
  });

  test("any other failure says the report could not be loaded", async () => {
    fetchMock.mockImplementation(() => Promise.resolve(jsonResponse(500, { status: 500 })));
    renderRuns();

    expect(await screen.findByText("The report could not be loaded")).toBeInTheDocument();
  });

  test("it speaks Polish when the language is", async () => {
    await i18n.changeLanguage("pl");
    fetchMock.mockImplementation(() => Promise.resolve(jsonResponse(200, runPage([first, second], { total: 2 }))));
    renderRuns();

    expect(await screen.findByRole("table", { name: "Zapisane uruchomienia" })).toBeInTheDocument();
    expect(screen.getByText("2 uruchomienia")).toBeInTheDocument();
    expect(screen.getByText("2 Zaliczone")).toBeInTheDocument();
  });
});
