import { describe, expect, test } from "vitest";
import { renderWithProviders } from "../test/render";
import { useDocumentTitle } from "./useDocumentTitle";

function Title({ title }: { title: string }) {
  useDocumentTitle(title);
  return null;
}

describe("useDocumentTitle", () => {
  test("titles the tab with the page and the brand, and puts the bare brand back on unmount", () => {
    const view = renderWithProviders(<Title title="Runs" />);
    expect(document.title).toBe("Runs · Anubis");

    view.unmount();
    expect(document.title).toBe("Anubis");
  });

  test("a page titled with the brand, or with nothing, gets the bare brand", () => {
    const view = renderWithProviders(<Title title="Anubis" />);
    expect(document.title).toBe("Anubis");
    view.unmount();

    renderWithProviders(<Title title="" />);
    expect(document.title).toBe("Anubis");
  });
});
