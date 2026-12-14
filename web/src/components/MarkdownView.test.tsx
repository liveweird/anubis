import { describe, expect, test } from "vitest";
import { renderWithProviders, screen } from "../test/render";
import MarkdownView from "./MarkdownView";
import classes from "./MarkdownView.module.css";

describe("MarkdownView", () => {
  test("renders bold text, bullets and inline code", () => {
    renderWithProviders(<MarkdownView>{"**Title**\n\n- one `code`\n- two"}</MarkdownView>);

    expect(screen.getByText("Title").tagName).toBe("STRONG");
    expect(screen.getAllByRole("listitem")).toHaveLength(2);
    expect(screen.getByText("code").tagName).toBe("CODE");
  });

  test("renders GFM: a table and a strikethrough", () => {
    renderWithProviders(<MarkdownView>{"| a | b |\n| - | - |\n| 1 | ~~2~~ |"}</MarkdownView>);

    expect(screen.getByRole("table")).toBeInTheDocument();
    expect(screen.getByText("2").tagName).toBe("DEL");
  });

  test("keeps real headings, and a link sits inside the document class that underlines it", () => {
    renderWithProviders(<MarkdownView>{"# Title\n\n[docs](https://example.com/docs)"}</MarkdownView>);

    expect(screen.getByRole("heading", { level: 1, name: "Title" })).toBeInTheDocument();
    expect(screen.getByRole("link", { name: "docs" }).closest(`.${classes.document}`)).not.toBeNull();
  });

  test("under a heading of its own, third-level headings render as fifth-level ones and the others stay", () => {
    renderWithProviders(<MarkdownView underHeading>{"### Reads\n\ntext\n\n## Other"}</MarkdownView>);

    expect(screen.getByRole("heading", { level: 5, name: "Reads" })).toBeInTheDocument();
    expect(screen.queryByRole("heading", { level: 3 })).not.toBeInTheDocument();
    expect(screen.getByRole("heading", { level: 2, name: "Other" })).toBeInTheDocument();
  });

  test("a javascript: link renders no javascript: href", () => {
    renderWithProviders(<MarkdownView>{"[x](javascript:alert(1))"}</MarkdownView>);

    expect(document.querySelector("a[href^='javascript:' i]")).toBeNull();
    expect(screen.getByText("x")).toBeInTheDocument();
  });

  test("renders no raw HTML", () => {
    renderWithProviders(<MarkdownView>{"<b>bold</b> and <script>alert(1)</script>"}</MarkdownView>);

    expect(document.querySelector("b")).toBeNull();
    expect(document.querySelector("script")).toBeNull();
  });
});
