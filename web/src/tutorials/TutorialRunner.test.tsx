import { afterEach, describe, expect, test, vi } from "vitest";
import userEvent from "@testing-library/user-event";
import { renderWithProviders, screen, waitFor } from "../test/render";
import type { TutorialStep } from "./definitions";
import TutorialRunner from "./TutorialRunner";

const steps = [
    {
        title: "tutorials.features.overview.matrix.title",
        body: "tutorials.features.overview.matrix.body",
        target: "visible",
        illustration: "matrix",
    },
    {
        title: "tutorials.features.trend.history.title",
        body: "tutorials.features.trend.history.body",
        target: "missing",
        illustration: "history",
    },
    {
        title: "tutorials.features.runReport.results.title",
        body: "tutorials.features.runReport.results.body",
        target: "invisible",
        illustration: "verdict",
    },
    {
        title: "tutorials.features.pack.checks.title",
        body: "tutorials.features.pack.checks.body",
        illustration: "pack",
    },
] as const satisfies readonly TutorialStep[];

function renderRunner(overrides: Partial<Parameters<typeof TutorialRunner>[0]> = {}) {
    const onClose = vi.fn();
    const onOpenLibrary = vi.fn();
    const result = renderWithProviders(
        <>
            <div data-tour="visible">Visible target</div>
            <div data-tour="invisible">Invisible target</div>
            <TutorialRunner steps={steps} onClose={onClose} onOpenLibrary={onOpenLibrary} {...overrides} />
        </>,
    );
    return { ...result, onClose, onOpenLibrary };
}

afterEach(() => {
    vi.restoreAllMocks();
});

describe("TutorialRunner", () => {
    test("walks every illustrated step, measures visible targets, and finishes", async () => {
        const viewportWidth = window.innerWidth;
        let visibleRect = { top: 10, left: 20, right: 120, bottom: 60, width: 100, height: 50, x: 20, y: 10, toJSON: vi.fn() };
        vi.spyOn(HTMLElement.prototype, "getBoundingClientRect").mockImplementation(function (this: HTMLElement) {
            if (this.dataset.tour === "invisible") {
                return { top: -20, left: -20, right: -10, bottom: -10, width: 10, height: 10, x: -20, y: -20, toJSON: vi.fn() };
            }
            return visibleRect;
        });

        const { onClose, unmount } = renderRunner();
        const user = userEvent.setup();

        expect(await screen.findByRole("dialog", { name: "Latest judgements at a glance" })).toBeInTheDocument();
        expect(screen.getByText("Step 1 of 4")).toBeInTheDocument();
        expect(screen.getAllByText(/Repository/)).toHaveLength(2);
        expect(screen.getByTestId("tutorial-spotlight")).toHaveStyle({ top: "6px", left: "16px", width: "108px", height: "58px" });
        expect(screen.queryByRole("button", { name: "Back" })).not.toBeInTheDocument();

        visibleRect = { top: 10, left: viewportWidth - 120, right: viewportWidth - 20, bottom: 60, width: 100, height: 50, x: viewportWidth - 120, y: 10, toJSON: vi.fn() };
        window.dispatchEvent(new Event("resize"));
        await waitFor(() => expect(screen.getByRole("dialog")).toHaveStyle({ left: `${viewportWidth - 120 - 390 - 16}px` }));

        visibleRect = { top: 20, left: 200, right: viewportWidth - 200, bottom: 70, width: viewportWidth - 400, height: 50, x: 200, y: 20, toJSON: vi.fn() };
        window.dispatchEvent(new Event("resize"));
        await waitFor(() => expect(screen.getByRole("dialog")).toHaveStyle({ left: `${(viewportWidth - 390) / 2}px`, top: "86px" }));

        visibleRect = { top: 700, left: 200, right: viewportWidth - 200, bottom: 750, width: viewportWidth - 400, height: 50, x: 200, y: 700, toJSON: vi.fn() };
        window.dispatchEvent(new Event("resize"));
        await waitFor(() => expect(screen.getByRole("dialog")).toHaveStyle({ top: "244px" }));

        Object.defineProperty(window, "innerWidth", { configurable: true, value: 500 });
        visibleRect = { top: 0, left: 0, right: 80, bottom: 40, width: 80, height: 40, x: 0, y: 0, toJSON: vi.fn() };
        window.dispatchEvent(new Event("resize"));
        await waitFor(() => expect(screen.getByTestId("tutorial-spotlight")).toHaveStyle({ top: "4px", left: "4px" }));
        Object.defineProperty(window, "innerWidth", { configurable: true, value: viewportWidth });
        window.dispatchEvent(new Event("scroll"));

        await user.click(screen.getByRole("button", { name: "Next" }));
        expect(await screen.findByRole("dialog", { name: "One repository and pack over time" })).toBeInTheDocument();
        expect(screen.getByText("Older")).toBeInTheDocument();
        expect(screen.queryByTestId("tutorial-spotlight")).not.toBeInTheDocument();

        const delayedTarget = document.createElement("div");
        delayedTarget.dataset.tour = "missing";
        document.body.append(delayedTarget);
        await waitFor(() => expect(screen.getByTestId("tutorial-spotlight")).toBeInTheDocument());
        delayedTarget.remove();

        await user.click(screen.getByRole("button", { name: "Back" }));
        expect(screen.getByRole("dialog", { name: "Latest judgements at a glance" })).toBeInTheDocument();
        expect(screen.getByRole("button", { name: "Next" })).toHaveFocus();
        await user.click(screen.getByRole("button", { name: "Next" }));
        await user.click(screen.getByRole("button", { name: "Next" }));
        expect(await screen.findByRole("dialog", { name: "A judgement for each repository and pack" })).toBeInTheDocument();
        expect(screen.getByText("Pass")).toBeInTheDocument();
        expect(screen.queryByTestId("tutorial-spotlight")).not.toBeInTheDocument();

        await user.click(screen.getByRole("button", { name: "Next" }));
        expect(await screen.findByRole("dialog", { name: "Understand every judgement" })).toBeInTheDocument();
        expect(screen.getByText("Quality dimension")).toBeInTheDocument();
        expect(screen.getByText("How to comply")).toBeInTheDocument();
        expect(screen.getByRole("button", { name: "Done" })).toBeInTheDocument();

        await user.click(screen.getByRole("button", { name: "Back" }));
        expect(await screen.findByRole("dialog", { name: "A judgement for each repository and pack" })).toBeInTheDocument();
        await user.click(screen.getByRole("button", { name: "Next" }));
        await user.click(screen.getByRole("button", { name: "Done" }));
        expect(onClose).toHaveBeenCalledOnce();
        unmount();
    });

    test("opens the library and lets Escape close the modal", async () => {
        const { onClose, onOpenLibrary } = renderRunner({ steps: [steps[1]] });
        const user = userEvent.setup();

        await user.click(await screen.findByRole("button", { name: "All tutorials" }));
        expect(onOpenLibrary).toHaveBeenCalledOnce();

        await user.keyboard("{Escape}");
        expect(onClose).toHaveBeenCalledOnce();
    });

    test("renders nothing for an empty tutorial", () => {
        renderRunner({ steps: [] });

        expect(screen.queryByRole("dialog")).not.toBeInTheDocument();
    });
});
