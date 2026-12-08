import { afterEach, beforeEach, describe, expect, test, vi } from "vitest";
import userEvent from "@testing-library/user-event";
import { Route, Routes, useLocation } from "react-router-dom";
import { act, renderWithProviders, screen, within } from "../test/render";
import { packList, packSummary, problem } from "../test/fixtures";
import { answerBy, jsonResponse } from "../test/http";
import i18n from "../i18n";
import Packs from "./Packs";

function Where() {
  const { pathname } = useLocation();
  return <p data-testid="where">{pathname}</p>;
}

function renderPacks() {
  return renderWithProviders(
    <Routes>
      <Route path="/packs" element={<Packs />} />
      <Route path="*" element={<Where />} />
    </Routes>,
    { route: "/packs" },
  );
}

const items = [
  packSummary({ id: "buildtime.v1", name: "buildtime", version: "v1", dimension: "build-times", adoptedBy: ["ADR-0002"] }),
  packSummary({ id: "buildtime.v0", name: "buildtime", version: "v0", dimension: "build-times", status: "DEPRECATED", newest: false }),
  packSummary({ id: "docs.v1", adoptedBy: ["ADR-0007", "ADR-0031"] }),
  packSummary({ id: "next.v1", name: "next", dimension: "docs", status: "INCUBATING" }),
];

describe("Packs", () => {
  const fetchMock = vi.fn<(url: string, init?: RequestInit) => Promise<Response>>();

  beforeEach(() => {
    fetchMock.mockReset();
    vi.stubGlobal("fetch", fetchMock);
  });

  afterEach(async () => {
    vi.unstubAllGlobals();
    await act(() => i18n.changeLanguage("en"));
  });

  function serve(body: unknown = packList(items)) {
    fetchMock.mockImplementation(answerBy({ "/api/v1/packs": () => jsonResponse(200, body) }));
  }

  test("says it is loading, titles the tab, and says what 'adopted by' means before it lists anything", async () => {
    serve();
    renderPacks();

    expect(screen.getByLabelText("Loading")).toBeInTheDocument();
    await screen.findByRole("table", { name: "Versions of docs" });

    expect(screen.getByRole("heading", { name: "Packs", level: 1 })).toBeInTheDocument();
    expect(document.title).toBe("Packs · Anubis");
    expect(screen.getByText(/derived, never declared/)).toHaveTextContent("last saw it");
    expect(screen.getByText(/derived, never declared/)).toHaveTextContent("no rule has listed yet, shows none");
  });

  test("groups the versions by name, the newest first, each with its status, dimension and the rules that adopted it", async () => {
    serve();
    renderPacks();
    await screen.findByRole("table", { name: "Versions of docs" });

    expect(screen.getAllByRole("heading", { level: 2 }).map((heading) => heading.textContent)).toEqual(["buildtime", "docs", "next"]);
    const buildtime = screen.getByRole("table", { name: "Versions of buildtime" });
    const [newest, oldest] = within(buildtime).getAllByRole("row").slice(1);
    expect(within(newest).getByRole("rowheader")).toHaveTextContent("buildtime.v1newest");
    expect(within(newest).getByText("Available")).toBeInTheDocument();
    expect(within(newest).getAllByRole("cell").map((cell) => cell.textContent)).toEqual(["Available", "build-times", "ADR-0002"]);
    expect(within(oldest).getByRole("rowheader")).toHaveTextContent(/^buildtime\.v0$/);
    expect(within(oldest).getByText("Deprecated")).toBeInTheDocument();
  });

  test("a pack nobody adopted says so in words, not in a dash alone, and a name with one version is not marked newest", async () => {
    serve();
    renderPacks();
    const table = await screen.findByRole("table", { name: "Versions of next" });
    const row = within(table).getAllByRole("row")[1];

    expect(within(row).getByText("Incubating")).toBeInTheDocument();
    expect(within(row).getAllByRole("cell")[2]).toHaveTextContent("Not adopted as far as Toadie's due work shows");
    expect(within(row).getByRole("rowheader")).toHaveTextContent(/^next\.v1$/);
    expect(within(screen.getByRole("table", { name: "Versions of docs" })).getByText("ADR-0007, ADR-0031")).toBeInTheDocument();
  });

  test("when the history store did not answer, the rows say adoption is unknown rather than none", async () => {
    serve(packList([packSummary({ adoptedBy: null }), packSummary({ id: "next.v1", name: "next", adoptedBy: ["ADR-0001"] })]));
    renderPacks();
    const docs = await screen.findByRole("table", { name: "Versions of docs" });

    expect(within(docs).getAllByRole("cell")[2]).toHaveTextContent("Adoption unknown: the history store did not answer");
    expect(within(docs).queryByText(/Not adopted/)).not.toBeInTheDocument();
    expect(within(screen.getByRole("table", { name: "Versions of next" })).getByText("ADR-0001")).toBeInTheDocument();
  });

  test("a version's id opens its page", async () => {
    serve();
    renderPacks();
    const user = userEvent.setup();

    const link = await screen.findByRole("link", { name: "buildtime.v0" });
    expect(link).toHaveAttribute("href", "/packs/buildtime.v0");
    await user.click(link);

    expect(await screen.findByTestId("where")).toHaveTextContent("/packs/buildtime.v0");
  });

  test("a release with no packs says so", async () => {
    serve(packList([]));
    renderPacks();

    expect(await screen.findByText("This release ships no packs.")).toBeInTheDocument();
    expect(screen.queryByRole("table")).not.toBeInTheDocument();
  });

  test("a store that cannot answer is said, and the read can be tried again", async () => {
    fetchMock.mockImplementation(() => Promise.resolve(jsonResponse(503, problem(503, "The store cannot answer"))));
    renderPacks();
    const user = userEvent.setup();

    expect(await screen.findByText("The history store is not reachable or not ready yet. Try again in a moment.")).toBeInTheDocument();
    serve();
    await user.click(screen.getByRole("button", { name: "Try again" }));

    expect(await screen.findByRole("table", { name: "Versions of docs" })).toBeInTheDocument();
  });

  test("speaks Polish", async () => {
    await i18n.changeLanguage("pl");
    serve();
    renderPacks();

    expect(await screen.findByRole("table", { name: "Wersje pakietu docs" })).toBeInTheDocument();
    expect(screen.getByRole("heading", { name: "Pakiety", level: 1 })).toBeInTheDocument();
    expect(screen.getAllByText("Dostępny").length).toBeGreaterThan(0);
  });
});
