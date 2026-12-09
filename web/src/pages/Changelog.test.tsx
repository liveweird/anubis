import { afterEach, describe, expect, test } from "vitest";
import { act, renderWithProviders, screen } from "../test/render";
import Changelog from "./Changelog";
import { CHANGELOG } from "../changelog/entries";
import { APP_VERSION } from "../changelog/version";
import i18n from "../i18n";

/** A body's bold title line, without its `**` markers. */
function titleOf(body: string): string {
  return body.split("\n")[0].replace(/^\*\*|\*\*$/g, "");
}

const STORAGE_KEY = "anubis.changelog";

describe("Changelog page", () => {
  afterEach(async () => {
    await act(() => i18n.changeLanguage("en"));
    document.title = "";
  });

  test("renders one entry per release with its version as a heading and its date, newest first", () => {
    renderWithProviders(<Changelog />);

    const releases = screen.getAllByRole("listitem").filter((item) => item.querySelector("time") !== null);
    expect(releases).toHaveLength(CHANGELOG.length);
    for (const [index, entry] of CHANGELOG.entries()) {
      expect(releases[index]).toHaveTextContent(`v${entry.version}`);
      expect(releases[index].querySelector("time")).toHaveAttribute("datetime", entry.date);
      expect(releases[index].querySelector("h2")).toHaveTextContent(`v${entry.version}`);
    }
    expect(screen.getAllByRole("heading", { level: 2 })[0]).toHaveTextContent(`v${APP_VERSION}`);
  });

  test("shows the English bodies by default, under a titled page", () => {
    renderWithProviders(<Changelog />);

    expect(screen.getByRole("heading", { level: 1, name: "Changelog" })).toBeInTheDocument();
    expect(document.title).toBe("Changelog · Anubis");
    // The newest entry's title is bold text: a plain-text run of its own (Markdown splits formatted text into nodes).
    // The newest entry's own title, read from its body: a release changes the entry, never this test.
    expect(screen.getByText(titleOf(CHANGELOG[0].en))).toBeInTheDocument();
    expect(screen.getByText(/^An account menu in the header holds the language, the theme and Sign out\./)).toBeInTheDocument();
  });

  test("shows the Polish bodies when the UI language is Polish", async () => {
    await act(() => i18n.changeLanguage("pl"));
    renderWithProviders(<Changelog />);

    expect(screen.getByRole("heading", { level: 1, name: "Historia zmian" })).toBeInTheDocument();
    expect(screen.getByText(titleOf(CHANGELOG[0].pl))).toBeInTheDocument();
    expect(screen.queryByText(/An account menu in the header/)).not.toBeInTheDocument();
  });

  test("renders a body's Markdown: inline code is code", () => {
    renderWithProviders(<Changelog />);

    expect(screen.getAllByText("anubis run --all").length).toBeGreaterThan(0);
    expect(screen.getAllByText("anubis run --all")[0].tagName).toBe("CODE");
  });

  test("marks the current version as seen on mount", () => {
    expect(localStorage.getItem(STORAGE_KEY)).toBeNull();

    renderWithProviders(<Changelog />);

    expect(JSON.parse(localStorage.getItem(STORAGE_KEY)!)).toEqual({ seenVersion: APP_VERSION });
  });

  test("tolerates corrupt stored state and still marks seen", () => {
    localStorage.setItem(STORAGE_KEY, "{not valid json");

    renderWithProviders(<Changelog />);

    expect(JSON.parse(localStorage.getItem(STORAGE_KEY)!)).toEqual({ seenVersion: APP_VERSION });
  });
});
