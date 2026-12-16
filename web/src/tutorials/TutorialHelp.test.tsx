import { expect, test, vi } from "vitest";
import userEvent from "@testing-library/user-event";
import { Link, useLocation } from "react-router-dom";
import i18n from "../i18n";
import { fireEvent, renderWithProviders, screen, waitFor, within } from "../test/render";
import { appTour, featureTutorials, type TutorialStep } from "./definitions";
import TutorialHelp from "./TutorialHelp";

const help = () => screen.getByRole("button", { name: "Start this page’s tutorial" });
const libraryButton = () => screen.getByRole("button", { name: "All tutorials" });

function LocationProbe() {
  const { pathname, search, hash } = useLocation();
  return <span data-testid="tutorial-location">{`${pathname}${search}${hash}`}</span>;
}

function renderHelp(route: string) {
  const onLaunch = vi.fn();
  return {
    ...renderWithProviders(<>
      <TutorialHelp onLaunch={onLaunch} />
      <LocationProbe />
      <Link to="/runs?page=2">Change page</Link>
    </>, { route }),
    onLaunch,
  };
}

async function expectStep(key: TutorialStep["title"]) {
  const dialog = await screen.findByRole("dialog");
  expect(within(dialog).getByText(String(i18n.t(key)))).toBeInTheDocument();
}

test("the help icon binds each sidebar section and detail route to its own guide", async () => {
  const user = userEvent.setup();
  for (const [route, features] of [
    ["/", "overview"],
    ["/runs", "runs"],
    ["/packs", "packs"],
    ["/changelog", "changelog"],
    ["/trend?repo=widgets&pack=docs.v1", "trend"],
    ["/runs/abc#widgets/docs.v1", "runReport"],
    ["/packs/docs.v1/", "pack"],
  ] as const) {
    const { onLaunch, unmount } = renderHelp(route);
    const trigger = help();
    await user.click(trigger);
    expect(onLaunch).toHaveBeenCalledOnce();
    await expectStep(featureTutorials[features][0].title);
    expect(screen.getByTestId("tutorial-location")).toHaveTextContent(route);
    await user.keyboard("{Escape}");
    expect(screen.queryByRole("dialog")).not.toBeInTheDocument();
    await waitFor(() => expect(trigger).toHaveFocus());
    unmount();
  }
});

test("the library can restart this guide or navigate to another section's guide", async () => {
  renderHelp("/?keep=1#detail");
  const user = userEvent.setup();
  await user.click(help());
  await user.click(libraryButton());
  let library = screen.getByRole("dialog", { name: "Tutorials" });
  await user.click(within(library).getByRole("button", { name: "Overview" }));
  await expectStep(featureTutorials.overview[0].title);
  expect(screen.getByTestId("tutorial-location")).toHaveTextContent("/?keep=1#detail");

  await user.click(libraryButton());
  library = screen.getByRole("dialog", { name: "Tutorials" });
  await user.click(within(library).getByRole("button", { name: "Packs" }));
  await expectStep(featureTutorials.packs[0].title);
  expect(screen.getByTestId("tutorial-location")).toHaveTextContent(/^\/packs$/);

  fireEvent.click(screen.getByText("Change page"));
  expect(screen.queryByRole("dialog")).not.toBeInTheDocument();
  await waitFor(() => expect(help()).toHaveFocus());

  fireEvent.click(screen.getByText("Change page"));
  expect(screen.queryByRole("dialog")).not.toBeInTheDocument();
});

test("unknown routes offer the library and quick tour, with dismissal returning focus to help", async () => {
  const { unmount } = renderHelp("/runs/unknown/extra");
  const user = userEvent.setup();
  const trigger = screen.getByRole("button", { name: "Tutorials" });

  await user.click(trigger);
  const library = screen.getByRole("dialog", { name: "Tutorials" });
  await user.click(within(library).getByRole("button", { name: "Exit tutorial" }));
  await waitFor(() => expect(trigger).toHaveFocus());

  await user.click(trigger);
  await user.click(screen.getByRole("button", { name: "Quick app tour" }));
  await expectStep(appTour[0].title);

  await user.click(libraryButton());
  fireEvent.click(screen.getByText("Change page"));
  expect(screen.queryByRole("dialog")).not.toBeInTheDocument();
  await waitFor(() => expect(help()).toHaveFocus());

  await user.click(help());
  unmount();
  await new Promise<void>((resolve) => requestAnimationFrame(() => resolve()));
});
