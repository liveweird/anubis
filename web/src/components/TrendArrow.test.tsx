import { afterEach, describe, expect, test } from "vitest";
import { act, renderWithProviders, screen } from "../test/render";
import i18n from "../i18n";
import TrendArrow from "./TrendArrow";

describe("TrendArrow", () => {
  afterEach(async () => {
    await act(() => i18n.changeLanguage("en"));
  });

  test("a score that fell is an image that says how much", () => {
    renderWithProviders(<TrendArrow score={50} previousScore={75} />);

    const arrow = screen.getByRole("img", { name: "−25 since last" });
    expect(arrow).toHaveAttribute("title", "−25 since last");
    expect(arrow.querySelector("svg")).toHaveAttribute("aria-hidden", "true");
  });

  test("a score that rose says so", () => {
    renderWithProviders(<TrendArrow score={90} previousScore={87} />);

    expect(screen.getByRole("img", { name: "+3 since last" })).toBeInTheDocument();
  });

  test("a score that held says there is no change", () => {
    renderWithProviders(<TrendArrow score={70} previousScore={70} />);

    expect(screen.getByRole("img", { name: "no change since last" })).toBeInTheDocument();
  });

  test("no score, or no earlier one, shows nothing", () => {
    const { rerender } = renderWithProviders(<TrendArrow score={null} previousScore={50} />);
    expect(screen.queryByRole("img")).not.toBeInTheDocument();

    rerender(<TrendArrow score={50} previousScore={null} />);
    expect(screen.queryByRole("img")).not.toBeInTheDocument();
  });

  test("speaks Polish when the language is", async () => {
    await i18n.changeLanguage("pl");
    renderWithProviders(<TrendArrow score={50} previousScore={75} />);

    expect(screen.getByRole("img", { name: "−25 od ostatniego" })).toBeInTheDocument();
  });
});
