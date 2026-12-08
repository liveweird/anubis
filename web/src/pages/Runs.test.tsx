import { describe, expect, test } from "vitest";
import { renderWithProviders, screen } from "../test/render";
import Runs from "./Runs";

describe("Runs", () => {
  test("holds the runs' place and titles the tab", () => {
    renderWithProviders(<Runs />, { route: "/runs" });

    expect(screen.getByRole("heading", { name: "Runs" })).toBeInTheDocument();
    expect(document.title).toBe("Runs · Anubis");
  });
});
