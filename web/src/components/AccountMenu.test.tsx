import { afterEach, describe, expect, test } from "vitest";
import userEvent from "@testing-library/user-event";
import { act, renderWithProviders, screen, waitFor, within } from "../test/render";
import { markChangelogSeen } from "../hooks/useChangelogSeen";
import i18n from "../i18n";
import AccountMenu from "./AccountMenu";

const SCHEME_KEY = "mantine-color-scheme-value";

async function openPopover(route = "/runs") {
  renderWithProviders(<AccountMenu />, { route });
  const user = userEvent.setup();
  await user.click(screen.getByRole("button", { name: /^Account/ }));
  return user;
}

describe("AccountMenu", () => {
  afterEach(async () => {
    document.documentElement.removeAttribute("data-mantine-color-scheme");
    await act(() => i18n.changeLanguage("en"));
  });

  test("the trigger is a labelled button and opening it shows a labelled dialog with the language, the theme, the changelog link and Sign out", async () => {
    await openPopover();

    const dialog = screen.getByRole("dialog", { name: /^Account/ });
    expect(within(dialog).getByRole("radiogroup", { name: "Language" })).toBeInTheDocument();
    expect(within(dialog).getByRole("radiogroup", { name: "Theme" })).toBeInTheDocument();
    // No ARIA menu is involved: a radiogroup is not allowed inside one.
    expect(screen.queryByRole("menu")).toBeNull();
    expect(screen.queryByRole("menuitem")).toBeNull();
    expect(screen.getByRole("link", { name: /Changelog/ })).toHaveAttribute("href", "/changelog");
    expect(screen.getByRole("button", { name: "Sign out" })).toBeInTheDocument();
  });

  test("the theme is light, dark or system, applied at once and kept the way Mantine keeps it", async () => {
    const user = await openPopover();
    const theme = screen.getByRole("radiogroup", { name: "Theme" });
    expect(within(theme).getByRole("radio", { name: "Light" })).toBeChecked();

    await user.click(within(theme).getByLabelText("Dark"));
    expect(document.documentElement).toHaveAttribute("data-mantine-color-scheme", "dark");
    expect(localStorage.getItem(SCHEME_KEY)).toBe("dark");
    expect(within(theme).getByRole("radio", { name: "Dark" })).toBeChecked();
    // Picking a theme leaves the popover open: it is a control, not an action.
    expect(screen.getByRole("button", { name: "Sign out" })).toBeInTheDocument();

    await user.click(within(theme).getByLabelText("System"));
    expect(localStorage.getItem(SCHEME_KEY)).toBe("auto");
    expect(within(theme).getByRole("radio", { name: "System" })).toBeChecked();

    await user.click(within(theme).getByLabelText("Light"));
    expect(document.documentElement).toHaveAttribute("data-mantine-color-scheme", "light");
    expect(localStorage.getItem(SCHEME_KEY)).toBe("light");
  });

  test("a stored theme is the one the control starts on", async () => {
    localStorage.setItem(SCHEME_KEY, "dark");
    await openPopover();

    expect(within(screen.getByRole("radiogroup", { name: "Theme" })).getByRole("radio", { name: "Dark" })).toBeChecked();
  });

  test("the language switch is in the popover, and its own words follow it", async () => {
    const user = await openPopover();

    await user.click(within(screen.getByRole("radiogroup", { name: "Language" })).getByLabelText("Polski"));

    expect(await screen.findByRole("radiogroup", { name: "Motyw" })).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Wyloguj" })).toBeInTheDocument();
    expect(localStorage.getItem("anubis.lang")).toBe("pl");
  });

  test("a changelog nobody has read on this device is marked on the button, in its name and on the item, and reading it clears the marks", async () => {
    const user = await openPopover();

    expect(screen.getByTitle("What's new")).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Account (What's new)" })).toBeInTheDocument();
    const item = screen.getByRole("link", { name: "Changelog (What's new)" });
    expect(within(item).getByText("New").closest("[data-unread-cue]")).toHaveAttribute("aria-hidden", "true");

    act(() => markChangelogSeen());
    await user.keyboard("{Escape}");

    expect(screen.queryByTitle("What's new")).toBeNull();
    expect(screen.getByRole("button", { name: "Account" })).toBeInTheDocument();
  });

  test("a read changelog leaves no mark, and its item says it is the open page on its own page", async () => {
    act(() => markChangelogSeen());
    await openPopover("/changelog");

    expect(screen.queryByTitle("What's new")).toBeNull();
    const item = screen.getByRole("link", { name: "Changelog" });
    expect(item).toHaveAttribute("aria-current", "page");
    expect(within(item).queryByText("New")).toBeNull();
  });

  test("on any other page the changelog item is not the current page", async () => {
    act(() => markChangelogSeen());
    await openPopover("/runs");

    expect(screen.getByRole("link", { name: "Changelog" })).not.toHaveAttribute("aria-current");
  });

  test("the controls are reached by Tab in order, and an arrow key moves a segment of the theme", async () => {
    const user = await openPopover();
    const dialog = screen.getByRole("dialog", { name: /^Account/ });
    const theme = within(dialog).getByRole("radiogroup", { name: "Theme" });

    // The focus trap puts focus inside the dialog; walking forward visits the language group, the theme group, Changelog and Sign out.
    const where = () => {
      const active = document.activeElement as HTMLElement;
      const text = active.textContent ?? "";
      return active.closest("[role=radiogroup]")?.getAttribute("aria-label") ?? ["Changelog", "Sign out"].find((name) => text.startsWith(name)) ?? text;
    };
    const stops = [where()];
    for (let i = 0; i < 3; i += 1) {
      await user.tab();
      stops.push(where());
    }
    expect(stops).toEqual(["Language", "Theme", "Changelog", "Sign out"]);

    within(theme).getByRole("radio", { name: "Light" }).focus();
    await user.keyboard("{ArrowRight}");
    expect(localStorage.getItem(SCHEME_KEY)).toBe("dark");
    expect(within(theme).getByRole("radio", { name: "Dark" })).toBeChecked();
  });

  test("Escape closes the popover and returns focus to the trigger", async () => {
    const user = await openPopover();
    const trigger = screen.getByRole("button", { name: /^Account/ });
    expect(screen.getByRole("dialog", { name: /^Account/ })).toBeInTheDocument();

    await user.keyboard("{Escape}");

    await waitFor(() => expect(screen.queryByRole("dialog")).toBeNull());
    expect(trigger).toHaveFocus();
    expect(trigger).toHaveAttribute("aria-expanded", "false");
  });

  test("the trigger toggles the popover, and following the changelog link closes it", async () => {
    const user = await openPopover();
    const trigger = screen.getByRole("button", { name: /^Account/ });
    expect(trigger).toHaveAttribute("aria-expanded", "true");

    await user.click(trigger);
    await waitFor(() => expect(screen.queryByRole("dialog")).toBeNull());

    await user.click(trigger);
    await user.click(screen.getByRole("link", { name: /Changelog/ }));
    await waitFor(() => expect(screen.queryByRole("dialog")).toBeNull());
  });
});
