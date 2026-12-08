import { afterEach, describe, expect, test, vi } from "vitest";
import { renderWithProviders, screen } from "../test/render";
import ScoreTrendChart from "./ScoreTrendChart";

describe("ScoreTrendChart", () => {
  afterEach(() => {
    vi.restoreAllMocks();
  });

  test("is one image that says its values, drawn from them", () => {
    // recharts warns that happy-dom lays out a zero-size container; that is the environment, not the component.
    vi.spyOn(console, "warn").mockImplementation(() => undefined);
    const points = [
      { label: "2026-12-01 10:00 UTC", score: 80 },
      { label: "2026-12-02 10:00 UTC", score: null },
      { label: "2026-12-03 10:00 UTC", score: 60 },
    ];
    const { container } = renderWithProviders(<ScoreTrendChart points={points} ariaLabel="widgets · docs.v1: Trend of 2 values" />);

    expect(screen.getByRole("img", { name: "widgets · docs.v1: Trend of 2 values" })).toBeInTheDocument();
    expect(container.querySelector(".mantine-LineChart-root")).not.toBeNull();
  });
});
