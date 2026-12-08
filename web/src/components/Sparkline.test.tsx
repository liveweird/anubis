import { afterEach, describe, expect, test, vi } from "vitest";
import { renderWithProviders, screen } from "../test/render";
import Sparkline from "./Sparkline";

describe("Sparkline", () => {
  afterEach(() => {
    vi.restoreAllMocks();
  });

  test("is one image that says its values, drawn from them", () => {
    // recharts warns that happy-dom lays out a zero-size container; that is the environment, not the component.
    vi.spyOn(console, "warn").mockImplementation(() => undefined);
    const { container } = renderWithProviders(<Sparkline values={[3, 2, 1]} label="Trend of 3 values" color="teal.7" />);

    expect(screen.getByRole("img", { name: "Trend of 3 values" })).toBeInTheDocument();
    expect(container.querySelector(".mantine-Sparkline-root")).not.toBeNull();
  });
});
