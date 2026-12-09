import { afterEach, describe, expect, test } from "vitest";
import { act, renderWithProviders, screen } from "../test/render";
import { acceptance } from "../test/fixtures";
import i18n from "../i18n";
import AcceptanceNote from "./AcceptanceNote";

const NOW = Date.parse("2026-12-09T09:30:00.500Z");

describe("AcceptanceNote", () => {
  afterEach(async () => {
    await act(() => i18n.changeLanguage("en"));
  });

  test("says when (relative, with the exact instant in the text), from which value to which, and the reason", () => {
    renderWithProviders(<AcceptanceNote acceptance={acceptance()} now={NOW} />);

    const when = screen.getByText("4 days ago");
    expect(when).toHaveAttribute("datetime", "2026-12-05T09:30:00.500Z");
    expect(screen.getByText(/^Baseline accepted/)).toHaveTextContent("Baseline accepted 4 days ago (2026-12-05 09:30 UTC) · 5 → 8");
    expect(screen.getByText("Reason: a new, explained suppression")).toBeInTheDocument();
  });

  test("an instant ahead of the page's clock is just now, never in the future", async () => {
    renderWithProviders(<AcceptanceNote acceptance={acceptance({ acceptedAt: "2026-12-09T09:35:00Z" })} now={NOW} />);

    expect(screen.getByText("just now")).toHaveAttribute("datetime", "2026-12-09T09:35:00Z");
    expect(screen.getByText(/^Baseline accepted/)).toHaveTextContent("Baseline accepted just now (2026-12-09 09:35 UTC) · 5 → 8");

    await act(() => i18n.changeLanguage("pl"));
    expect(screen.getByText("przed chwilą")).toBeInTheDocument();
  });

  test("a pair that had no baseline says so, and the numbers follow the language", async () => {
    await act(() => i18n.changeLanguage("pl"));
    renderWithProviders(<AcceptanceNote acceptance={acceptance({ oldValue: null, newValue: 1234.5 })} now={NOW} />);

    expect(screen.getByText(/^Wartość bazowa zaakceptowana/)).toHaveTextContent("brak wartości bazowej → 1234,5");
    expect(screen.getByText("Powód: a new, explained suppression")).toBeInTheDocument();
  });

  test("the reason is text: markup and markdown stay as written, and its line breaks are kept", () => {
    const reason = "**why**\n<b>because</b> [x](https://example.test)";
    const { container } = renderWithProviders(<AcceptanceNote acceptance={acceptance({ reason })} now={NOW} />);

    const text = screen.getByText((_, element) => element?.textContent === `Reason: ${reason}`);
    expect(text).toBeInTheDocument();
    expect(text.querySelector("b, a, strong")).toBeNull();
    expect(container.querySelector("b, a, strong")).toBeNull();
    expect(text).toHaveStyle({ whiteSpace: "pre-wrap" });
  });
});
