import { describe, expect, test, vi } from "vitest";
import userEvent from "@testing-library/user-event";
import { renderWithProviders, screen } from "../test/render";
import { APP_VERSION } from "../changelog/version";
import VersionStamp from "./VersionStamp";

describe("VersionStamp", () => {
  test("is the version, a link to where it points, with a title that says so", () => {
    renderWithProviders(<VersionStamp to="/changelog" current={false} onNavigate={() => {}} />);

    const stamp = screen.getByRole("link", { name: `v${APP_VERSION}` });
    expect(stamp).toHaveAttribute("href", "/changelog");
    expect(stamp).toHaveAttribute("title", "Open the changelog");
    expect(stamp).not.toHaveAttribute("aria-current");
  });

  test("says it is the current page while its page is open", () => {
    renderWithProviders(<VersionStamp to="/changelog" current onNavigate={() => {}} />);

    expect(screen.getByRole("link", { name: `v${APP_VERSION}` })).toHaveAttribute("aria-current", "page");
  });

  test("reports the click so the mobile navigation can close", async () => {
    const onNavigate = vi.fn();
    renderWithProviders(<VersionStamp to="/changelog" current={false} onNavigate={onNavigate} />);

    await userEvent.setup().click(screen.getByRole("link", { name: `v${APP_VERSION}` }));

    expect(onNavigate).toHaveBeenCalledOnce();
  });
});
