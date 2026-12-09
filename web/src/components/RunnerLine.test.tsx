import { afterEach, beforeEach, describe, expect, test, vi } from "vitest";
import { act, renderWithProviders, screen } from "../test/render";
import { runnerAttempt, runnerHealth, runnerKind } from "../test/fixtures";
import { jsonResponse } from "../test/http";
import i18n from "../i18n";
import RunnerLine from "./RunnerLine";

describe("RunnerLine", () => {
  const fetchMock = vi.fn<(url: string, init?: RequestInit) => Promise<Response>>();

  beforeEach(() => {
    fetchMock.mockReset();
    vi.stubGlobal("fetch", fetchMock);
  });

  afterEach(async () => {
    vi.unstubAllGlobals();
    await act(() => i18n.changeLanguage("en"));
  });

  function serve(body: unknown, status = 200) {
    fetchMock.mockImplementation((url) => {
      expect(url).toBe("/api/v1/runner");
      return Promise.resolve(jsonResponse(status, body));
    });
    return renderWithProviders(<RunnerLine />);
  }

  test("says nothing while the answer is on its way", () => {
    fetchMock.mockImplementation(() => new Promise(() => undefined));
    renderWithProviders(<RunnerLine />);

    expect(screen.queryByRole("status")).not.toBeInTheDocument();
    expect(screen.queryByRole("alert")).not.toBeInTheDocument();
  });

  test("a healthy runner is one dimmed status line: the due run, and the sweep kept with its results", async () => {
    serve(runnerHealth());

    const line = await screen.findByRole("status");
    expect(line).toHaveTextContent("Runner: due run 12 minutes ago · sweep 3 hours ago (40 results)");
    expect(screen.queryByRole("alert")).not.toBeInTheDocument();
  });

  test("one kept result is told in the singular", async () => {
    const kept = runnerHealth().sweep.newestKept;
    serve(runnerHealth({ sweep: runnerKind({ newest: runnerAttempt(), newestKept: kept && { ...kept, results: 1 } }) }));
    expect(await screen.findByRole("status")).toHaveTextContent("sweep 3 hours ago (1 result)");
  });

  test("a sweep with attempts but none kept says so", async () => {
    serve(runnerHealth({ sweep: runnerKind({ newest: runnerAttempt() }) }));
    expect(await screen.findByRole("status")).toHaveTextContent("Runner: due run 12 minutes ago · no sweep kept yet");
  });

  test("a runner whose sweep never ran leaves that part out", async () => {
    serve(runnerHealth({ sweep: runnerKind() }));
    expect(await screen.findByRole("status")).toHaveTextContent(/^Runner: due run 12 minutes ago$/);
  });

  test("a runner with no due run recorded says so", async () => {
    serve(runnerHealth({ due: runnerKind(), sweep: runnerKind({ newest: runnerAttempt(), newestKept: runnerAttempt({ runId: "s", results: 2 }) }) }));
    expect(await screen.findByRole("status")).toHaveTextContent("Runner: no due run recorded · sweep 12 minutes ago (2 results)");
  });

  test("a sweep the runner is set not to make is said so, not told by the age of an old one", async () => {
    serve(runnerHealth({ sweepHours: 0 }));

    expect(await screen.findByRole("status")).toHaveTextContent(/^Runner: due run 12 minutes ago · sweep off$/);
  });

  test("a sweep that is off in Polish", async () => {
    await act(() => i18n.changeLanguage("pl"));
    serve(runnerHealth({ sweepHours: 0 }));

    expect(await screen.findByRole("status")).toHaveTextContent("Runner: przebieg należnych 12 minut temu · przegląd wyłączony");
  });

  test("an unknown runner (nothing recorded, or a store older than the attempts) is one dimmed line", async () => {
    serve(runnerHealth({ status: "UNKNOWN", due: runnerKind(), sweep: runnerKind() }));

    expect(await screen.findByRole("status")).toHaveTextContent("Runner: no run recorded yet");
  });

  test("a late runner is a yellow status alert with each stale reason and where to look", async () => {
    serve(
      runnerHealth({
        status: "STALE",
        reasons: [
          { code: "NO_RECENT_ATTEMPT", kind: "DUE", at: "2026-12-08T07:00:00Z", count: null, note: null },
          { code: "NO_RECENT_ATTEMPT", kind: "SWEEP", at: "2026-12-08T09:00:00Z", count: null, note: null },
          { code: "NO_RECENT_KEPT_SWEEP", kind: "SWEEP", at: "2026-12-07T08:00:00Z", count: null, note: null },
        ],
      }),
    );

    const alert = await screen.findByRole("status");
    expect(alert).toHaveTextContent("The runner is late");
    expect(alert).toHaveTextContent("No due run has been recorded for 5 hours: the runner may be down or its runs may be timing out; see scripts/schedule.sh status.");
    expect(alert).toHaveTextContent("No sweep attempt has been recorded for 3 hours: the runner may be down or its runs may be timing out; see scripts/schedule.sh status.");
    expect(alert).toHaveTextContent("No sweep has been kept for 1 day: see scripts/schedule.sh status.");
    expect(alert.querySelectorAll("code")).toHaveLength(3);
    expect(screen.queryByRole("alert")).not.toBeInTheDocument();
  });

  test("a failing runner is a red alert with how many errors in a row, and what the newest said when it said anything", async () => {
    serve(
      runnerHealth({
        status: "FAILING",
        reasons: [
          { code: "CONSECUTIVE_ERRORS", kind: "DUE", at: null, count: 3, note: "store: connection refused" },
          { code: "CONSECUTIVE_ERRORS", kind: "SWEEP", at: null, count: 5, note: null },
        ],
      }),
    );

    const alert = await screen.findByRole("alert");
    expect(alert).toHaveTextContent("The runner keeps failing");
    const items = screen.getAllByRole("listitem").map((item) => item.textContent);
    expect(items).toEqual(["The last 3 due runs ended in an error: store: connection refused", "The last 5 sweeps ended in an error"]);
  });

  test("a stale reason without its instant is worded all the same", async () => {
    serve(
      runnerHealth({ status: "STALE", reasons: [{ code: "NO_RECENT_ATTEMPT", kind: "DUE", at: null, count: null, note: null }] }),
    );

    expect(await screen.findByRole("status")).toHaveTextContent("No due run has been recorded for");
  });

  test("an answer that fails is one dimmed line, not a broken page", async () => {
    serve({ type: "about:blank", title: "Service Unavailable", status: 503, detail: "The store cannot answer", instance: "/api/v1/runner" }, 503);

    expect(await screen.findByRole("status")).toHaveTextContent("Runner: status unavailable");
  });

  test("speaks Polish, with the ages in Polish too", async () => {
    await act(() => i18n.changeLanguage("pl"));
    serve(runnerHealth());

    expect(await screen.findByRole("status")).toHaveTextContent(
      "Runner: przebieg należnych 12 minut temu · przegląd 3 godziny temu (40 wyników)",
    );
  });

  test("a failing runner in Polish", async () => {
    await act(() => i18n.changeLanguage("pl"));
    serve(
      runnerHealth({
        status: "FAILING",
        reasons: [{ code: "CONSECUTIVE_ERRORS", kind: "DUE", at: null, count: 3, note: "toadie: down" }],
      }),
    );

    expect(await screen.findByRole("alert")).toHaveTextContent("Przebieg należnych zakończył się błędem 3 razy z rzędu: toadie: down");
  });
});
