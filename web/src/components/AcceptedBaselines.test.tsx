import { afterEach, describe, expect, test } from "vitest";
import { act, renderWithProviders, screen, within } from "../test/render";
import { acceptance } from "../test/fixtures";
import i18n from "../i18n";
import AcceptedBaselines from "./AcceptedBaselines";

describe("AcceptedBaselines", () => {
  afterEach(async () => {
    await act(() => i18n.changeLanguage("en"));
  });

  test("is nothing at all when nobody re-accepted a baseline", () => {
    renderWithProviders(<AcceptedBaselines acceptances={[]} name="hammurabi" pack="conventions.v1" />);

    expect(screen.queryByRole("heading")).not.toBeInTheDocument();
    expect(screen.queryByRole("table")).not.toBeInTheDocument();
    expect(document.querySelector("section")).toBeNull();
  });

  test("lists the acceptances as given, each with its time, measurement, move and reason", () => {
    const newer = acceptance({ id: 2, oldValue: 8, newValue: 12, reason: "second\nline <b>2</b>", acceptedAt: "2026-12-07T08:00:00Z" });
    const older = acceptance({ id: 1, oldValue: null, newValue: 8, check: "suppressions", measurement: "count" });
    renderWithProviders(<AcceptedBaselines acceptances={[newer, older]} name="hammurabi" pack="conventions.v1" />);

    expect(screen.getByRole("heading", { name: "Accepted baselines", level: 2 })).toBeInTheDocument();
    const table = screen.getByRole("table", { name: "Accepted baselines of hammurabi, conventions.v1" });
    expect(within(table).getAllByRole("columnheader").map((header) => header.textContent)).toEqual([
      "Accepted",
      "Measurement",
      "Baseline",
      "Reason",
    ]);
    const rows = within(table).getAllByRole("row").slice(1);
    expect(rows.map((row) => Array.from(row.children).map((cell) => cell.textContent))).toEqual([
      ["2026-12-07 08:00 UTC", "ci-times · spread", "8 → 12", "second\nline <b>2</b>"],
      ["2026-12-05 09:30 UTC", "suppressions · count", "no baseline → 8", "a new, explained suppression"],
    ]);
    expect(table.querySelector("b")).toBeNull();
  });

  test("speaks Polish", async () => {
    await act(() => i18n.changeLanguage("pl"));
    renderWithProviders(<AcceptedBaselines acceptances={[acceptance()]} name="hammurabi" pack="conventions.v1" />);

    expect(screen.getByRole("heading", { name: "Zaakceptowane wartości bazowe" })).toBeInTheDocument();
    expect(screen.getByRole("table", { name: "Zaakceptowane wartości bazowe: hammurabi, conventions.v1" })).toBeInTheDocument();
  });
});
