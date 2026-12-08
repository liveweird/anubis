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

  test("a 503 whose detail says the schema is older says to update, not to try again later", async () => {
    const retry = vi.fn();
    const error = new ApiError(503, { status: 503, detail: "The store's schema is older than this app needs" });
    renderWithProviders(<ProblemAlert error={error} onRetry={retry} />);

    expect(screen.getByRole("alert")).toHaveTextContent("The store is older than this app");
    expect(screen.getByRole("alert")).toHaveTextContent("Run the newer anubis once");
    expect(screen.getByRole("alert")).not.toHaveTextContent("Try again in a moment");
    await userEvent.setup().click(screen.getByRole("button", { name: "Try again" }));
    expect(retry).toHaveBeenCalledTimes(1);
  });

  test("any other 503 detail, or none, is the store that cannot answer", () => {
    const { unmount } = renderWithProviders(<ProblemAlert error={new ApiError(503, { detail: "The store cannot answer" })} onRetry={() => undefined} />);
    expect(screen.getByRole("alert")).toHaveTextContent("Try again in a moment");
    unmount();
    renderWithProviders(<ProblemAlert error={new ApiError(503, { detail: 5 })} onRetry={() => undefined} />);
    expect(screen.getByRole("alert")).toHaveTextContent("Try again in a moment");
  });

  test("anything else says the report could not be loaded", () => {
    renderWithProviders(<ProblemAlert error={new Error("boom")} onRetry={() => undefined} />);

    expect(screen.getByRole("alert")).toHaveTextContent("The report could not be loaded");
  });
});
