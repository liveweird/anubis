import { describe, expect, test, vi } from "vitest";
import userEvent from "@testing-library/user-event";
import { ApiError } from "../api/http";
import { renderWithProviders, screen } from "../test/render";
import ProblemAlert from "./ProblemAlert";

describe("ProblemAlert", () => {
  test("a 503 says the store cannot answer, and the button tries again", async () => {
    const retry = vi.fn();
    renderWithProviders(<ProblemAlert error={new ApiError(503, null)} onRetry={retry} />);

    expect(screen.getByRole("alert")).toHaveTextContent("The store cannot answer");
    await userEvent.setup().click(screen.getByRole("button", { name: "Try again" }));

    expect(retry).toHaveBeenCalledTimes(1);
  });

  test("anything else says the report could not be loaded", () => {
    renderWithProviders(<ProblemAlert error={new Error("boom")} onRetry={() => undefined} />);

    expect(screen.getByRole("alert")).toHaveTextContent("The report could not be loaded");
  });
});
