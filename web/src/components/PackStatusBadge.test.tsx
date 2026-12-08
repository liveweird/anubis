import { afterEach, describe, expect, test } from "vitest";
import { act, renderWithProviders, screen } from "../test/render";
import i18n from "../i18n";
import PackStatusBadge from "./PackStatusBadge";

describe("PackStatusBadge", () => {
  afterEach(async () => {
    await act(() => i18n.changeLanguage("en"));
  });

  test.each([
    ["INCUBATING", "Incubating"],
    ["AVAILABLE", "Available"],
    ["DEPRECATED", "Deprecated"],
  ] as const)("%s is said in words", (status, word) => {
    renderWithProviders(<PackStatusBadge status={status} />);

    expect(screen.getByText(word)).toBeInTheDocument();
  });

  test("the words follow the language", async () => {
    await act(() => i18n.changeLanguage("pl"));
    renderWithProviders(<PackStatusBadge status="DEPRECATED" />);

    expect(screen.getByText("Wycofany")).toBeInTheDocument();
  });
});
