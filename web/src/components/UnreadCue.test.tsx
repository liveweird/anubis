import { describe, expect, test } from "vitest";
import { renderWithProviders, screen } from "../test/render";
import UnreadCue, { UnreadAnchor } from "./UnreadCue";

describe("UnreadCue", () => {
  test("without children it is a dot, hidden from assistive technology", () => {
    const { container } = renderWithProviders(<UnreadCue />);

    const dot = container.querySelector("[data-unread-cue='dot']");
    expect(dot).toHaveAttribute("aria-hidden", "true");
    expect(dot).toBeEmptyDOMElement();
  });

  test("with children it is a count badge of the size asked for, hidden from assistive technology", () => {
    const { container } = renderWithProviders(<><UnreadCue>New</UnreadCue><UnreadCue size="xs">3</UnreadCue></>);

    const badges = container.querySelectorAll("[data-unread-cue='count']");
    expect(badges).toHaveLength(2);
    expect(badges[0]).toHaveAttribute("aria-hidden", "true");
    expect(badges[0]).toHaveTextContent("New");
    expect(badges[0]).toHaveAttribute("data-size", "sm");
    expect(badges[1]).toHaveAttribute("data-size", "xs");
  });

  test("an anchor pins the dot to what it wraps while it shows, with the title on the wrapper", () => {
    const { container, rerender } = renderWithProviders(<UnreadAnchor show title="What's new"><button type="button">Host</button></UnreadAnchor>);

    expect(screen.getByTitle("What's new")).toContainElement(screen.getByRole("button", { name: "Host" }));
    expect(container.querySelector("[data-unread-cue='dot']")).not.toBeNull();

    rerender(<UnreadAnchor show={false}><button type="button">Host</button></UnreadAnchor>);
    expect(container.querySelector("[data-unread-cue]")).toBeNull();
  });
});
