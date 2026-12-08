import { describe, expect, test } from "vitest";
import { overviewCell } from "../test/fixtures";
import { overviewMatrix } from "./overview";

const cell = (repo: string, name: string, pack: string) => overviewCell({}, { id: Math.random(), repo, name, pack });

describe("overviewMatrix", () => {
  test("no pairs is no packs and no rows", () => {
    expect(overviewMatrix([])).toEqual({ packs: [], rows: [] });
  });

  test("the packs are sorted, a row is a repo address, and a repo with no result for a pack has an empty cell", () => {
    const widgetsDocs = cell("https://github.com/acme/widgets", "widgets", "docs.v1");
    const widgetsApi = cell("https://github.com/acme/widgets", "widgets", "api.v1");
    const gadgetsDocs = cell("https://github.com/acme/gadgets", "gadgets", "docs.v1");

    const { packs, rows } = overviewMatrix([widgetsDocs, gadgetsDocs, widgetsApi]);

    expect(packs).toEqual(["api.v1", "docs.v1"]);
    expect(rows.map((row) => [row.repo, row.name])).toEqual([
      ["https://github.com/acme/gadgets", "gadgets"],
      ["https://github.com/acme/widgets", "widgets"],
    ]);
    expect(rows[0].cells).toEqual([null, gadgetsDocs]);
    expect(rows[1].cells).toEqual([widgetsApi, widgetsDocs]);
  });

  test("two repos of one name are two rows, ordered by address", () => {
    const second = cell("https://github.com/zed/tool", "tool", "docs.v1");
    const first = cell("https://github.com/acme/tool", "tool", "docs.v1");

    const { rows } = overviewMatrix([second, first]);

    expect(rows.map((row) => row.repo)).toEqual(["https://github.com/acme/tool", "https://github.com/zed/tool"]);
  });

  test("rows are ordered by name before the address", () => {
    const b = cell("https://github.com/acme/a-repo", "b", "docs.v1");
    const a = cell("https://github.com/acme/z-repo", "a", "docs.v1");

    expect(overviewMatrix([b, a]).rows.map((row) => row.name)).toEqual(["a", "b"]);
  });
});
