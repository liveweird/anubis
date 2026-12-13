import { afterEach, beforeEach, describe, expect, test, vi } from "vitest";
import userEvent from "@testing-library/user-event";
import { Route, Routes } from "react-router-dom";
import { act, renderWithProviders, screen, within } from "../test/render";
import { packDetail, problem } from "../test/fixtures";
import { answerBy, jsonResponse } from "../test/http";
import i18n from "../i18n";
import Pack from "./Pack";

function renderPack(id = "docs.v1") {
  return renderWithProviders(
    <Routes>
      <Route path="/packs/:id" element={<Pack />} />
    </Routes>,
    { route: `/packs/${encodeURIComponent(id)}` },
  );
}

describe("Pack", () => {
  const fetchMock = vi.fn<(url: string, init?: RequestInit) => Promise<Response>>();

  beforeEach(() => {
    fetchMock.mockReset();
    vi.stubGlobal("fetch", fetchMock);
  });

  afterEach(async () => {
    vi.restoreAllMocks();
    vi.unstubAllGlobals();
    await act(() => i18n.changeLanguage("en"));
  });

  function serve(body: unknown = packDetail(), id = "docs.v1") {
    fetchMock.mockImplementation(answerBy({ [`/api/v1/packs/${encodeURIComponent(id)}`]: () => jsonResponse(200, body) }));
  }

  test("says it is loading, then has the id, the status, the dimension and the description in paragraphs", async () => {
    serve();
    renderPack();

    expect(screen.getByLabelText("Loading")).toBeInTheDocument();
    expect(await screen.findByRole("heading", { name: "docs.v1", level: 1 })).toBeInTheDocument();

    expect(document.title).toBe("docs.v1 · Anubis");
    expect(screen.getByText("Available")).toBeInTheDocument();
    expect(screen.getByText("Dimension: docs")).toBeInTheDocument();
    expect(screen.getByText("docs.v1 (DESIGN.md M2-6a): the Markdown a repo keeps tells the truth.")).toBeInTheDocument();
    expect(screen.getByText("A doc names another repo's file with its repo.")).toBeInTheDocument();
    expect(screen.getByRole("link", { name: "To the packs" })).toHaveAttribute("href", "/packs");
  });

  test("a pack no ADR adopted says so, and says what adopted means", async () => {
    serve();
    renderPack();

    const adopted = (await screen.findByRole("heading", { name: "Adopted by", level: 2 })).closest("section")!;
    expect(within(adopted).getByText("No ADR has adopted this pack, as far as Toadie's due work shows.")).toBeInTheDocument();
    expect(within(adopted).getByText(/derived, never declared/)).toBeInTheDocument();
  });

  test("an adopted pack lists the rule keys", async () => {
    serve(packDetail({ adoptedBy: ["ADR-0007", "ADR-0031"] }));
    renderPack();

    const adopted = (await screen.findByRole("heading", { name: "Adopted by", level: 2 })).closest("section")!;
    expect(within(adopted).getByText("ADR-0007, ADR-0031")).toBeInTheDocument();
    expect(within(adopted).queryByText(/No ADR has adopted/)).not.toBeInTheDocument();
  });

  test("each check says what it measures, when it applies and its bounds as plain sentences", async () => {
    serve();
    renderPack();
    await screen.findByRole("heading", { name: "docs.v1", level: 1 });

    const references = screen.getByRole("heading", { name: "doc-references", level: 3 }).closest("section")!;
    expect(within(references).getByText("broken_refs", { selector: "code" })).toBeInTheDocument();
    expect(within(references).getByText("refs", { selector: "code" })).toBeInTheDocument();
    expect(within(references).getByText("Every repo.")).toBeInTheDocument();
    expect(within(references).getByText("broken_refs ≤ 0")).toBeInTheDocument();

    const gap = screen.getByRole("heading", { name: "gradle-update-gap", level: 3 }).closest("section")!;
    expect(within(gap).getByText("Repos that have all of: gradle, kotlin.")).toBeInTheDocument();
    expect(within(gap).getByText("coverage_pct ≥ 36,000")).toBeInTheDocument();
    expect(within(gap).getByText("libyears ratchet: never worse than the baseline")).toBeInTheDocument();
  });

  test("a check with a text has a How to comply section with it rendered as Markdown, one without has none", async () => {
    serve();
    renderPack();
    await screen.findByRole("heading", { name: "docs.v1", level: 1 });

    const references = screen.getByRole("heading", { name: "doc-references", level: 3 }).closest("section")!;
    const comply = within(references).getByRole("heading", { name: "How to comply", level: 4 }).closest("section")!;
    expect(within(comply).getByRole("heading", { name: "What Anubis reads", level: 5 })).toBeInTheDocument();
    expect(within(comply).getByText("docs/guide.md", { selector: "code" })).toBeInTheDocument();
    expect(within(comply).getByText("broken", { selector: "strong" })).toBeInTheDocument();
    expect(within(comply).getAllByRole("listitem")).toHaveLength(1);

    const gap = screen.getByRole("heading", { name: "gradle-update-gap", level: 3 }).closest("section")!;
    expect(within(gap).queryByText("How to comply")).not.toBeInTheDocument();
    expect(screen.getAllByText("How to comply")).toHaveLength(1);
  });

  test("a check's card has the anchor a run report's link leads to, and the card the fragment names scrolls into view", async () => {
    const scrolled: Element[] = [];
    vi.spyOn(Element.prototype, "scrollIntoView").mockImplementation(function (this: Element) {
      scrolled.push(this);
    });
    serve();
    renderWithProviders(
      <Routes>
        <Route path="/packs/:id" element={<Pack />} />
      </Routes>,
      { route: "/packs/docs.v1#check-gradle-update-gap" },
    );

    const title = await screen.findByRole("heading", { name: "gradle-update-gap", level: 3 });
    expect(title).toHaveAttribute("id", "check-gradle-update-gap");
    expect(scrolled).toEqual([title]);
  });

  test("a fragment that names no element scrolls nothing", async () => {
    const scroll = vi.spyOn(Element.prototype, "scrollIntoView").mockImplementation(() => undefined);
    serve();
    renderWithProviders(
      <Routes>
        <Route path="/packs/:id" element={<Pack />} />
      </Routes>,
      { route: "/packs/docs.v1#check-nothing" },
    );

    await screen.findByRole("heading", { name: "docs.v1", level: 1 });
    expect(scroll).not.toHaveBeenCalled();
  });

  test("a check the pack puts no bar on says so", async () => {
    serve(packDetail({ checks: [{ id: "lonely", measures: ["x"], appliesTo: [], thresholds: [], guidance: null }] }));
    renderPack();

    expect(await screen.findByText("No threshold of this pack is on this check.")).toBeInTheDocument();
  });

  test("the changelog is listed as written", async () => {
    serve();
    renderPack();

    const changelog = (await screen.findByRole("heading", { name: "Changelog", level: 2 })).closest("section")!;
    expect(within(changelog).getAllByRole("listitem").map((item) => item.textContent)).toEqual([
      "v1: initial (material)",
      "v1: available (non-material)",
    ]);
  });

  test("the only version says so", async () => {
    serve();
    renderPack();

    const versions = (await screen.findByRole("heading", { name: "Other versions", level: 2 })).closest("section")!;
    expect(within(versions).getByText("This is the only version.")).toBeInTheDocument();
    expect(screen.queryByText(/not the newest/)).not.toBeInTheDocument();
  });

  test("an older version links the newer ones, with their status, and says it is not the newest", async () => {
    const old = packDetail({
      id: "buildtime.v0",
      name: "buildtime",
      version: "v0",
      status: "DEPRECATED",
      newest: false,
      description: "",
      versions: [
        { id: "buildtime.v2", version: "v2", status: "INCUBATING" },
        { id: "buildtime.v1", version: "v1", status: "AVAILABLE" },
      ],
    });
    fetchMock.mockImplementation(answerBy({
      "/api/v1/packs/buildtime.v0": () => jsonResponse(200, old),
      "/api/v1/packs/buildtime.v1": () => jsonResponse(200, packDetail({ id: "buildtime.v1", name: "buildtime", version: "v1" })),
    }));
    renderPack("buildtime.v0");
    const user = userEvent.setup();

    expect(await screen.findByText("This version is not the newest of buildtime.")).toBeInTheDocument();
    expect(screen.getByText("Deprecated")).toBeInTheDocument();
    const versions = screen.getByRole("heading", { name: "Other versions", level: 2 }).closest("section")!;
    expect(within(versions).getAllByRole("link").map((link) => [link.textContent, link.getAttribute("href")])).toEqual([
      ["buildtime.v2", "/packs/buildtime.v2"],
      ["buildtime.v1", "/packs/buildtime.v1"],
    ]);
    expect(within(versions).getByText("Incubating")).toBeInTheDocument();
    // The notice points at the highest version that is not incubating, not at buildtime.v2, which an ADR cannot adopt.
    expect(screen.getByRole("link", { name: "Open buildtime.v1" })).toHaveAttribute("href", "/packs/buildtime.v1");
    expect(screen.queryByRole("link", { name: "Open buildtime.v2" })).not.toBeInTheDocument();

    await user.click(screen.getByRole("link", { name: "Open buildtime.v1" }));
    expect(await screen.findByRole("heading", { name: "buildtime.v1", level: 1 })).toBeInTheDocument();
  });

  test("an older version whose newer versions are all incubating shows no notice, and still lists them", async () => {
    serve(packDetail({ newest: false, versions: [{ id: "docs.v2", version: "v2", status: "INCUBATING" }] }));
    renderPack();

    const versions = (await screen.findByRole("heading", { name: "Other versions", level: 2 })).closest("section")!;
    expect(within(versions).getByRole("link", { name: "docs.v2" })).toBeInTheDocument();
    expect(screen.queryByText(/not the newest/)).not.toBeInTheDocument();
  });

  test("when the history store did not answer, the page says adoption is unknown, not that nobody adopted the pack", async () => {
    serve(packDetail({ adoptedBy: null }));
    renderPack();

    const adopted = (await screen.findByRole("heading", { name: "Adopted by", level: 2 })).closest("section")!;
    expect(within(adopted).getByText("Adoption unknown: the history store did not answer")).toBeInTheDocument();
    expect(within(adopted).queryByText(/No ADR has adopted/)).not.toBeInTheDocument();
    expect(screen.getByRole("heading", { name: "Checks", level: 2 })).toBeInTheDocument();
  });

  test("a changelog or description that repeats a line, and thresholds on one measurement, render each once", async () => {
    serve(
      packDetail({
        description: "same\n\nsame",
        changelog: ["again (material)", "again (material)"],
        checks: [
          {
            id: "twice",
            measures: ["x"],
            appliesTo: [],
            thresholds: [{ measurement: "x", kind: "AT_LEAST", limit: 1 }, { measurement: "x", kind: "AT_MOST", limit: 9 }],
            guidance: null,
          },
        ],
      }),
    );
    renderPack();

    expect(await screen.findAllByText("same")).toHaveLength(2);
    expect(screen.getAllByText("again (material)")).toHaveLength(2);
    expect(screen.getByText("x ≥ 1")).toBeInTheDocument();
    expect(screen.getByText("x ≤ 9")).toBeInTheDocument();
  });

  test("an id this release does not ship is said, with the way back, and titles the tab so", async () => {
    fetchMock.mockImplementation(() => Promise.resolve(jsonResponse(404, problem(404, "Resource not found"))));
    renderPack("docs.v9");

    expect(await screen.findByRole("heading", { name: "No such pack version", level: 1 })).toBeInTheDocument();
    expect(screen.getByText("This release ships no pack with that id.")).toBeInTheDocument();
    expect(screen.getByRole("link", { name: "To the packs" })).toHaveAttribute("href", "/packs");
    expect(document.title).toBe("No such pack version · Anubis");
  });

  test("a store that cannot answer is said, and the read can be tried again", async () => {
    fetchMock.mockImplementation(() => Promise.resolve(jsonResponse(503, problem(503, "The store cannot answer"))));
    renderPack();
    const user = userEvent.setup();

    expect(await screen.findByText("The history store is not reachable or not ready yet. Try again in a moment.")).toBeInTheDocument();
    serve();
    await user.click(screen.getByRole("button", { name: "Try again" }));

    expect(await screen.findByRole("heading", { name: "docs.v1", level: 1 })).toBeInTheDocument();
  });

  test("speaks Polish", async () => {
    await i18n.changeLanguage("pl");
    serve(packDetail({ versions: [{ id: "docs.v2", version: "v2", status: "INCUBATING" }] }));
    renderPack();

    expect(await screen.findByRole("heading", { name: "Przyjęty przez", level: 2 })).toBeInTheDocument();
    expect(screen.getByText("Wymiar: docs")).toBeInTheDocument();
    expect(screen.getByText("broken_refs ≤ 0")).toBeInTheDocument();
    expect(screen.getByText("coverage_pct ≥ 36 000")).toBeInTheDocument();
    expect(screen.getByText("libyears, zapadka: nigdy gorzej niż wartość bazowa")).toBeInTheDocument();
    expect(screen.getByText("Rozwijany")).toBeInTheDocument();
    expect(screen.getByRole("heading", { name: "Jak spełnić wymagania", level: 4 })).toBeInTheDocument();
  });
});
