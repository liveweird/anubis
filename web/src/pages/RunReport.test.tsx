import { afterEach, beforeEach, describe, expect, test, vi } from "vitest";
import userEvent from "@testing-library/user-event";
import { Link, Route, Routes } from "react-router-dom";
import { act, renderWithProviders, screen, waitFor, within } from "../test/render";
import { acceptance, history, problem, resultDetail, resultSummary, run } from "../test/fixtures";
import { answerBy, jsonResponse } from "../test/http";
import i18n from "../i18n";
import RunReport from "./RunReport";

// The real sparkline is tested on its own (components/Sparkline.test.tsx); recharts measures a layout that happy-dom does not have.
vi.mock("../components/Sparkline", () => ({
  default: ({ values, label, color }: { values: number[]; label: string; color: string }) => (
    <div role="img" aria-label={label} data-color={color} data-values={values.join(",")} />
  ),
}));

const RUN_ID = "anubis-20261207T100000Z-ab12cd";
const RUN_URL = `/api/v1/runs/${RUN_ID}`;

function renderReport(route = `/runs/${RUN_ID}`) {
  return renderWithProviders(
    <>
      <Routes>
        <Route path="/runs/:runId" element={<RunReport />} />
        <Route path="/runs" element={<p>the runs</p>} />
      </Routes>
      {/* What the skip link does without its click handler: the address changes to another fragment. */}
      <Link to="#main-content">elsewhere</Link>
    </>,
    { route },
  );
}

const fetchMock = vi.fn<(url: string, init?: RequestInit) => Promise<Response>>();
let scrolled: Element[];

/** What every describe of the report page shares: a fetch to answer (`serve`) and the scrolls into view to watch. */
function useReportHarness() {
  beforeEach(() => {
    fetchMock.mockReset();
    vi.stubGlobal("fetch", fetchMock);
    scrolled = [];
    vi.spyOn(Element.prototype, "scrollIntoView").mockImplementation(function (this: Element) {
      scrolled.push(this);
    });
  });

  afterEach(async () => {
    vi.useRealTimers();
    vi.restoreAllMocks();
    vi.unstubAllGlobals();
    await act(() => i18n.changeLanguage("en"));
  });
}

const hammurabi = resultSummary();
const toadie = resultSummary({ id: 12, name: "toadie", pack: "docs.v1", score: 90, previousScore: 87, commit: null });
const same = resultSummary({ id: 13, name: "astrolabe", pack: "docs.v1", score: 70, previousScore: 70 });
const first = resultSummary({ id: 14, name: "anubis", pack: "docs.v1", score: 60, previousScore: null });
const unscored = resultSummary({ id: 15, name: "hermes", pack: "docs.v1", verdict: "NOT_APPLICABLE", score: null, previousScore: 50 });

function serve(extra: Record<string, () => Response> = {}, results = [hammurabi, toadie, same, first, unscored]) {
  fetchMock.mockImplementation(
    answerBy({
      [RUN_URL]: () => jsonResponse(200, run(results)),
      "/api/v1/results/11": () => jsonResponse(200, resultDetail(hammurabi)),
      "/api/v1/results/11/history?limit=100": () => jsonResponse(200, history([700, 600, 540])),
      ...extra,
    }),
  );
}

describe("RunReport", () => {
  useReportHarness();

  test("a header and one card per result, whose id is repoName/pack, with verdict, score, delta and short commit", async () => {
    serve();
    renderReport();

    expect(screen.getByLabelText("Loading")).toBeInTheDocument();
    const card = await screen.findByRole("article", { name: "hammurabi/buildtime.v0" });

    expect(document.title).toBe(`Run ${RUN_ID} · Anubis`);
    expect(screen.getByRole("heading", { level: 1, name: `Run ${RUN_ID}` })).toBeInTheDocument();
    expect(screen.getByRole("link", { name: "All runs" })).toHaveAttribute("href", "/runs");
    const facts = screen.getByText("Kind").closest("dl") as HTMLElement;
    expect(facts).toHaveTextContent("Sweep");
    expect(facts).toHaveTextContent("2026-12-07 10:00 UTC");
    expect(facts).toHaveTextContent("2026-12-07 10:04 UTC");
    expect(facts).toHaveTextContent("0.16.0");
    expect(within(facts).getByText("5")).toBeInTheDocument();
    expect(card.id).toBe("hammurabi/buildtime.v0");
    expect(document.getElementById("toadie/docs.v1")).not.toBeNull();
    expect(within(card).getByRole("heading", { level: 2 })).toHaveTextContent("hammurabi/buildtime.v0");
    expect(within(card).getByText("Pass")).toBeInTheDocument();
    expect(within(card).getByText("Score 82")).toBeInTheDocument();
    expect(within(card).getByText("−3 since last")).toBeInTheDocument();
    expect(within(card).getByText("Commit 0123456")).toBeInTheDocument();
    expect(screen.getByText("+3 since last")).toBeInTheDocument();
    expect(screen.getByText("no change since last")).toBeInTheDocument();
    expect(screen.getByText("Score 60")).toBeInTheDocument();
    expect(screen.getByText("No score")).toBeInTheDocument();
    expect(screen.getAllByText(/since last/)).toHaveLength(3);
    expect(screen.getAllByText(/^Commit /)).toHaveLength(4);
    expect(scrolled).toEqual([]);
    expect(within(card).getByRole("button")).toHaveAttribute("aria-expanded", "false");
    expect(fetchMock.mock.calls.map(([url]) => url)).toEqual([RUN_URL]);
  });

  test("the card named by the fragment opens and scrolls into view once its data is loaded; the others stay shut and unread", async () => {
    serve();
    renderReport(`/runs/${RUN_ID}#hammurabi/buildtime.v0`);

    const card = await screen.findByRole("article", { name: "hammurabi/buildtime.v0" });

    expect(within(card).getByRole("button")).toHaveAttribute("aria-expanded", "true");
    expect(scrolled).toEqual([card]);
    expect(await within(card).findByRole("table", { name: "Thresholds of hammurabi/buildtime.v0" })).toBeInTheDocument();
    expect(screen.getAllByRole("button", { expanded: true })).toHaveLength(1);
    expect(fetchMock.mock.calls.map(([url]) => url).sort()).toEqual(
      [RUN_URL, "/api/v1/results/11", "/api/v1/results/11/history?limit=100"].sort(),
    );
  });

  test("the card the fragment names takes focus on its button, after the scroll", async () => {
    serve();
    renderReport(`/runs/${RUN_ID}#toadie/docs.v1`);

    const card = await screen.findByRole("article", { name: "toadie/docs.v1" });

    await waitFor(() => expect(within(card).getByRole("button")).toHaveFocus());
    expect(scrolled).toEqual([card]);
  });

  test("a later change of the fragment does not close the card the reader came for, nor open another", async () => {
    serve();
    renderReport(`/runs/${RUN_ID}#hammurabi/buildtime.v0`);
    const card = await screen.findByRole("article", { name: "hammurabi/buildtime.v0" });
    await within(card).findByRole("table", { name: "Thresholds of hammurabi/buildtime.v0" });

    await userEvent.setup().click(screen.getByRole("link", { name: "elsewhere" }));

    expect(within(card).getByRole("button")).toHaveAttribute("aria-expanded", "true");
    expect(screen.getAllByRole("button", { expanded: true })).toHaveLength(1);
    expect(scrolled).toEqual([card]);
  });

  test("two results with one repo name and pack share the fragment: the first card opens, and each toggles alone", async () => {
    const twin = resultSummary({ id: 31, name: "hammurabi", pack: "buildtime.v0" });
    serve(
      {
        "/api/v1/results/31": () => jsonResponse(200, resultDetail(twin)),
        "/api/v1/results/31/history?limit=100": () => jsonResponse(200, history([1])),
      },
      [hammurabi, twin],
    );
    renderReport(`/runs/${RUN_ID}#hammurabi/buildtime.v0`);
    const user = userEvent.setup();

    const cards = await screen.findAllByRole("article", { name: "hammurabi/buildtime.v0" });
    expect(cards).toHaveLength(2);
    expect(within(cards[0]).getByRole("button")).toHaveAttribute("aria-expanded", "true");
    expect(within(cards[1]).getByRole("button")).toHaveAttribute("aria-expanded", "false");

    await user.click(within(cards[1]).getByRole("button"));
    expect(within(cards[0]).getByRole("button")).toHaveAttribute("aria-expanded", "true");
    expect(within(cards[1]).getByRole("button")).toHaveAttribute("aria-expanded", "true");
    await user.click(within(cards[0]).getByRole("button"));
    expect(within(cards[0]).getByRole("button")).toHaveAttribute("aria-expanded", "false");
    expect(within(cards[1]).getByRole("button")).toHaveAttribute("aria-expanded", "true");
  });

  test("the shared vector: the link of run a/b for repo `my repo#?ü&=+` lands on that card", async () => {
    const odd = resultSummary({ id: 41, name: "my repo#?ü&=+", pack: "buildtime.v0" });
    fetchMock.mockImplementation(
      answerBy({
        "/api/v1/runs/a%2Fb": () => jsonResponse(200, run([hammurabi, odd], { id: "a/b" })),
        "/api/v1/results/41": () => jsonResponse(200, resultDetail(odd)),
        "/api/v1/results/41/history?limit=100": () => jsonResponse(200, history([1])),
      }),
    );
    renderReport("/runs/a%2Fb#my%20repo%23%3F%C3%BC%26%3D%2B/buildtime.v0");

    const card = await screen.findByRole("article", { name: "my repo#?ü&=+/buildtime.v0" });

    expect(within(card).getByRole("button")).toHaveAttribute("aria-expanded", "true");
    expect(scrolled).toEqual([card]);
  });

  test("a fragment with a percent escape still finds its card, and one that matches nothing opens nothing", async () => {
    const spaced = resultSummary({ id: 21, name: "my repo", pack: "docs.v1" });
    serve({ "/api/v1/results/21": () => jsonResponse(200, resultDetail(spaced)), "/api/v1/results/21/history?limit=100": () => jsonResponse(200, history([1])) }, [spaced]);
    renderReport(`/runs/${RUN_ID}#my%20repo/docs.v1`);

    const card = await screen.findByRole("article", { name: "my repo/docs.v1" });
    expect(within(card).getByRole("button")).toHaveAttribute("aria-expanded", "true");
  });

  test("a fragment that names no card scrolls nowhere and opens nothing", async () => {
    serve();
    renderReport(`/runs/${RUN_ID}#nobody/docs.v1`);

    await screen.findByRole("article", { name: "hammurabi/buildtime.v0" });

    expect(scrolled).toEqual([]);
    expect(screen.queryAllByRole("button", { expanded: true })).toHaveLength(0);
  });

  test("a card opens on a click and shuts on the next; the fragment's card can be shut too", async () => {
    serve();
    renderReport(`/runs/${RUN_ID}#hammurabi/buildtime.v0`);
    const user = userEvent.setup();
    const card = await screen.findByRole("article", { name: "hammurabi/buildtime.v0" });
    const button = within(card).getByRole("button");
    await within(card).findByRole("table", { name: "Thresholds of hammurabi/buildtime.v0" });

    await user.click(button);
    expect(button).toHaveAttribute("aria-expanded", "false");
    expect(within(card).queryByRole("region")).not.toBeInTheDocument();

    await user.click(button);
    expect(button).toHaveAttribute("aria-expanded", "true");
    expect(button).toHaveAttribute("aria-controls", "result-11-detail");
    expect(within(card).getByRole("region", { name: "Detail of hammurabi/buildtime.v0" })).toBeInTheDocument();

    const other = screen.getByRole("article", { name: "toadie/docs.v1" });
    await user.click(within(other).getByRole("button"));
    expect(within(other).getByRole("button")).toHaveAttribute("aria-expanded", "true");
  });
});

describe("RunReport detail", () => {
  useReportHarness();

  test("an opened card shows its thresholds with bound, limit, value, margin, outcome and reason", async () => {
    serve();
    renderReport(`/runs/${RUN_ID}#hammurabi/buildtime.v0`);

    const table = await screen.findByRole("table", { name: "Thresholds of hammurabi/buildtime.v0" });

    const rows = within(table).getAllByRole("row").slice(1);
    expect(within(table).getAllByRole("columnheader").map((h) => h.textContent)).toEqual([
      "Check",
      "Bound",
      "Limit",
      "Value",
      "Margin",
      "Outcome",
      "Reason",
    ]);
    expect(Array.from(rows[0].children).map((c) => c.textContent)).toEqual(["ci-times · p90", "at most", "600", "540", "60", "Holds", ""]);
    expect(Array.from(rows[1].children).map((c) => c.textContent)).toEqual([
      "ci-times · spread",
      "ratchet",
      "—",
      "—",
      "—",
      "Not measured",
      "no baseline yet",
    ]);
  });

  test("a ratchet whose baseline a person re-accepted says when, from which value to which, and why, under its reason", async () => {
    // The ages are told against the moment the answer arrived: pin it (only the Date, so the waits keep their real timers).
    vi.useFakeTimers({ toFake: ["Date"] });
    vi.setSystemTime(new Date("2026-12-09T09:30:00.500Z"));
    const base = resultDetail(hammurabi);
    const accepted = resultDetail(hammurabi, {
      thresholds: [
        base.thresholds[0],
        { ...base.thresholds[1], limit: 8, value: 9, margin: -1, outcome: "BREAKS", reason: null, acceptance: acceptance() },
      ],
    });
    serve({ "/api/v1/results/11": () => jsonResponse(200, accepted) });
    renderReport(`/runs/${RUN_ID}#hammurabi/buildtime.v0`);

    const table = await screen.findByRole("table", { name: "Thresholds of hammurabi/buildtime.v0" });

    const [plain, ratchet] = within(table).getAllByRole("row").slice(1);
    expect(plain.lastElementChild).toHaveTextContent("");
    expect(within(plain as HTMLElement).queryByText(/Baseline accepted/)).not.toBeInTheDocument();
    const note = ratchet.lastElementChild as HTMLElement;
    expect(note).toHaveTextContent("Baseline accepted 4 days ago (2026-12-05 09:30 UTC) · 5 → 8");
    expect(within(note).getByText("Reason: a new, explained suppression")).toBeInTheDocument();
  });

  test("a negative margin is shown in red and a breaking threshold says so", async () => {
    const broken = resultDetail(hammurabi, {
      thresholds: [{ ordinal: 0, check: "ci-times", measurement: "p90", kind: "AT_LEAST", limit: 50, value: 40, margin: -10, outcome: "BREAKS", reason: null, acceptance: null }],
    });
    serve({ "/api/v1/results/11": () => jsonResponse(200, broken) });
    renderReport(`/runs/${RUN_ID}#hammurabi/buildtime.v0`);

    const table = await screen.findByRole("table", { name: "Thresholds of hammurabi/buildtime.v0" });

    expect(within(table).getByText("Breaks")).toBeInTheDocument();
    expect(within(table).getByText("at least")).toBeInTheDocument();
    expect(within(table).getByText("−10")).toBeInTheDocument();
  });

  test("measurements carry the unit, the baseline, the change since the previous point and a sparkline that says its values", async () => {
    serve();
    renderReport(`/runs/${RUN_ID}#hammurabi/buildtime.v0`);

    const table = await screen.findByRole("table", { name: "Measurements of hammurabi/buildtime.v0" });

    const row = within(table).getAllByRole("row")[1];
    expect(within(row).getByRole("rowheader")).toHaveTextContent("ci-times · p90");
    expect(row).toHaveTextContent("540 s");
    expect(row).toHaveTextContent("560 s");
    expect(await within(row).findByText("−60 (better)")).toBeInTheDocument();
    const sparkline = await within(row).findByRole("img", { name: "Trend of 3 values: first 700, last 540, lowest 540, highest 700" });
    // Lower is better and the last step fell: the line is drawn in the good colour, from the values oldest first.
    expect(sparkline).toHaveAttribute("data-color", "teal.7");
    expect(sparkline).toHaveAttribute("data-values", "700,600,540");
  });

  test("a change the wrong way is worse, no change is said so, one point has no earlier one, no baseline is a dash", async () => {
    const detail = resultDetail(hammurabi, {
      measurements: [
        { check: "ci-times", name: "p90", value: 5, unit: "s", direction: "LOWER_IS_BETTER", baseline: null, provenance: null },
        { check: "docs", name: "pages", value: 9, unit: "", direction: "HIGHER_IS_BETTER", baseline: null, provenance: null },
      ],
    });
    const trend = history([4, 5]);
    trend.items[0].measurements.push({ check: "docs", name: "pages", value: 9, unit: "", direction: "HIGHER_IS_BETTER", baseline: null, provenance: null });
    trend.items[1].measurements.push({ check: "docs", name: "pages", value: 9, unit: "", direction: "HIGHER_IS_BETTER", baseline: null, provenance: null });
    serve({ "/api/v1/results/11": () => jsonResponse(200, detail), "/api/v1/results/11/history?limit=100": () => jsonResponse(200, trend) });
    renderReport(`/runs/${RUN_ID}#hammurabi/buildtime.v0`);

    const table = await screen.findByRole("table", { name: "Measurements of hammurabi/buildtime.v0" });

    expect(await within(table).findByText("+1 (worse)")).toBeInTheDocument();
    expect(await within(table).findByRole("img", { name: /first 4, last 5/ })).toHaveAttribute("data-color", "red.7");
    expect(within(table).getAllByRole("img")).toHaveLength(2);
    expect(within(table).getByText("no change")).toBeInTheDocument();
    expect(within(table).getAllByText("—").length).toBeGreaterThan(0);
  });

  test("a measurement with no earlier point says so", async () => {
    serve({ "/api/v1/results/11/history?limit=100": () => jsonResponse(200, history([540])) });
    renderReport(`/runs/${RUN_ID}#hammurabi/buildtime.v0`);

    const table = await screen.findByRole("table", { name: "Measurements of hammurabi/buildtime.v0" });

    expect(await within(table).findByText("no earlier point")).toBeInTheDocument();
    expect(within(table).queryByRole("img")).not.toBeInTheDocument();
  });

  test("while the trend loads the measurements are already there, with a spinner where the change will be", async () => {
    let release: () => void = () => undefined;
    const held = new Promise<void>((resolve) => {
      release = resolve;
    });
    serve();
    const answer = fetchMock.getMockImplementation()!;
    fetchMock.mockImplementation((url, init) => (url.endsWith("/history?limit=100") ? held.then(() => answer(url, init)) : answer(url, init)));
    renderReport(`/runs/${RUN_ID}#hammurabi/buildtime.v0`);

    const table = await screen.findByRole("table", { name: "Measurements of hammurabi/buildtime.v0" });
    expect(within(table).getByLabelText("Loading")).toBeInTheDocument();
    expect(within(table).queryByRole("img")).not.toBeInTheDocument();

    release();
    expect(await within(table).findByText("\u221260 (better)")).toBeInTheDocument();
    expect(within(table).queryByLabelText("Loading")).not.toBeInTheDocument();
  });

  test("a trend that cannot be loaded is said so without losing the rest", async () => {
    serve({ "/api/v1/results/11/history?limit=100": () => jsonResponse(503, problem(503, "Service Unavailable")) });
    renderReport(`/runs/${RUN_ID}#hammurabi/buildtime.v0`);

    expect(await screen.findByText("The trend could not be loaded.")).toBeInTheDocument();
    expect(screen.getByRole("table", { name: "Thresholds of hammurabi/buildtime.v0" })).toBeInTheDocument();
    expect(screen.getByRole("table", { name: "Measurements of hammurabi/buildtime.v0" })).toBeInTheDocument();
  });

  test("checks show duration, provenance and findings as N of M kept, each with path:line, severity and message", async () => {
    serve();
    renderReport(`/runs/${RUN_ID}#hammurabi/buildtime.v0`);

    expect(await screen.findByRole("heading", { level: 3, name: "Checks" })).toBeInTheDocument();
    expect(screen.getByRole("heading", { level: 4, name: "ci-times" })).toBeInTheDocument();
    expect(screen.getByText("1,250 ms · Source: anubis 0.16.0")).toBeInTheDocument();
    expect(screen.getByText("2 of 12 kept")).toBeInTheDocument();
    const list = screen.getByRole("list", { name: "Findings of ci-times" });
    const items = within(list).getAllByRole("listitem");
    expect(items[0]).toHaveTextContent("ci.yml:14 High job build is slow");
    expect(items[1]).toHaveTextContent("README.md Low no CI badge");
  });

  test("each check links to how to comply with it, on the page of its result's pack, in Polish too", async () => {
    serve();
    renderReport(`/runs/${RUN_ID}#hammurabi/buildtime.v0`);

    const link = await screen.findByRole("link", { name: "How to comply with ci-times" });
    expect(link).toHaveTextContent("How to comply");
    expect(link).toHaveAttribute("href", "/packs/buildtime.v0#check-ci-times");

    await act(() => i18n.changeLanguage("pl"));
    expect(screen.getByRole("link", { name: "Jak spełnić wymagania: ci-times" })).toHaveAttribute("href", "/packs/buildtime.v0#check-ci-times");
  });

  test("a check that errored, did not apply or did not run says why, and one without findings lists none", async () => {
    const detail = resultDetail(hammurabi, {
      checks: [
        { id: "a", durationMs: 5, error: "timed out", notApplicable: null, provenance: null, findingCount: 0, findings: [] },
        { id: "b", durationMs: null, error: null, notApplicable: "no Gradle build", provenance: null, findingCount: 0, findings: [] },
      ],
    });
    serve({ "/api/v1/results/11": () => jsonResponse(200, detail) });
    renderReport(`/runs/${RUN_ID}#hammurabi/buildtime.v0`);

    expect(await screen.findByText("Error: timed out")).toBeInTheDocument();
    expect(screen.getByText("5 ms")).toBeInTheDocument();
    expect(screen.getByText("Not applicable: no Gradle build")).toBeInTheDocument();
    expect(screen.getByText("did not run")).toBeInTheDocument();
    expect(screen.queryByRole("list")).not.toBeInTheDocument();
  });

  test("a result with nothing in it says so for thresholds, measurements and checks", async () => {
    serve({ "/api/v1/results/11": () => jsonResponse(200, resultDetail(hammurabi, { thresholds: [], measurements: [], checks: [] })) });
    renderReport(`/runs/${RUN_ID}#hammurabi/buildtime.v0`);

    expect(await screen.findByText("No thresholds.")).toBeInTheDocument();
    expect(screen.getByText("No measurements.")).toBeInTheDocument();
    expect(screen.getByText("No checks.")).toBeInTheDocument();
  });

  test("a result kept without detail says so and still shows its measurements", async () => {
    const old = resultSummary({ detailed: false, thresholds: 0 });
    serve(
      {
        "/api/v1/results/11": () => jsonResponse(200, resultDetail(old, { thresholds: [], checks: [] })),
      },
      [old],
    );
    renderReport(`/runs/${RUN_ID}#hammurabi/buildtime.v0`);

    expect(await screen.findByText(/Kept without detail/)).toBeInTheDocument();
    expect(await screen.findByRole("table", { name: "Measurements of hammurabi/buildtime.v0" })).toBeInTheDocument();
    expect(screen.queryByRole("heading", { name: "Thresholds" })).not.toBeInTheDocument();
    expect(screen.queryByRole("heading", { name: "Checks" })).not.toBeInTheDocument();
  });

  test("a result the store no longer has is said so inside its card", async () => {
    serve({ "/api/v1/results/11": () => jsonResponse(404, problem(404, "Not Found")) });
    renderReport(`/runs/${RUN_ID}#hammurabi/buildtime.v0`);

    expect(await screen.findByText("The store keeps no such result.")).toBeInTheDocument();
  });

  test("a result the store cannot read can be tried again", async () => {
    let calls = 0;
    serve({
      "/api/v1/results/11": () => {
        calls += 1;
        return calls === 1 ? jsonResponse(503, problem(503, "Service Unavailable")) : jsonResponse(200, resultDetail(hammurabi));
      },
    });
    renderReport(`/runs/${RUN_ID}#hammurabi/buildtime.v0`);

    expect(await screen.findByText("The store cannot answer")).toBeInTheDocument();
    await userEvent.setup().click(screen.getByRole("button", { name: "Try again" }));

    expect(await screen.findByRole("table", { name: "Thresholds of hammurabi/buildtime.v0" })).toBeInTheDocument();
  });

  test("an unknown run is said so, with the way back", async () => {
    fetchMock.mockImplementation(answerBy({}));
    renderReport();

    expect(await screen.findByText("Run not found")).toBeInTheDocument();
    expect(screen.getByText("The store keeps no run with this id.")).toBeInTheDocument();
    expect(screen.getByRole("link", { name: "All runs" })).toBeInTheDocument();
  });

  test("a store that cannot answer (503) is said so and can be tried again", async () => {
    let calls = 0;
    fetchMock.mockImplementation(() => {
      calls += 1;
      return Promise.resolve(calls === 1 ? jsonResponse(503, problem(503, "Service Unavailable")) : jsonResponse(200, run([hammurabi])));
    });
    renderReport();

    expect(await screen.findByText("The store cannot answer")).toBeInTheDocument();
    await userEvent.setup().click(screen.getByRole("button", { name: "Try again" }));

    expect(await screen.findByRole("article", { name: "hammurabi/buildtime.v0" })).toBeInTheDocument();
  });

  test("any other failure says the report could not be loaded", async () => {
    fetchMock.mockImplementation(() => Promise.resolve(jsonResponse(500, problem(500, "Internal Server Error"))));
    renderReport();

    expect(await screen.findByText("The report could not be loaded")).toBeInTheDocument();
  });

  test("a run that kept no results says so", async () => {
    serve({}, []);
    renderReport();

    expect(await screen.findByText("This run kept no results.")).toBeInTheDocument();
    expect(screen.queryByRole("article")).not.toBeInTheDocument();
  });

  test("the run's id is escaped in the request and shown as written", async () => {
    fetchMock.mockImplementation(answerBy({ "/api/v1/runs/a%2Fb": () => jsonResponse(200, run([hammurabi], { id: "a/b" })) }));
    renderReport("/runs/a%2Fb");

    expect(await screen.findByRole("article", { name: "hammurabi/buildtime.v0" })).toBeInTheDocument();
    expect(screen.getByRole("heading", { level: 1, name: "Run a/b" })).toBeInTheDocument();
  });

  test("it speaks Polish, deltas and all", async () => {
    await i18n.changeLanguage("pl");
    serve();
    renderReport(`/runs/${RUN_ID}#hammurabi/buildtime.v0`);

    const card = await screen.findByRole("article", { name: "hammurabi/buildtime.v0" });
    expect(within(card).getByText("−3 od ostatniego")).toBeInTheDocument();
    expect(screen.getByText("+3 od ostatniego")).toBeInTheDocument();
    expect(screen.getByText("bez zmian od ostatniego")).toBeInTheDocument();
    expect(await screen.findByRole("table", { name: "Progi: hammurabi/buildtime.v0" })).toBeInTheDocument();
    await waitFor(() => expect(screen.getByText("−60 (lepiej)")).toBeInTheDocument());
  });
});
