import { describe, expect, test } from "vitest";
import { renderWithProviders, screen } from "../test/render";
import VerdictBadge from "./VerdictBadge";

describe("VerdictBadge", () => {
  test("a verdict is a word, with its count when it counts results", () => {
    renderWithProviders(
      <>
        <VerdictBadge verdict="FAIL" />
        <VerdictBadge verdict="NOT_APPLICABLE" count={4} />
      </>,
    );

    expect(screen.getByText("Fail")).toBeInTheDocument();
    expect(screen.getByText("4 Not applicable")).toBeInTheDocument();
  });
});
