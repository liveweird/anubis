import { describe, expect, test } from "vitest";
import { packDetail, packSummary } from "../test/fixtures";
import { descriptionParagraphs, groupByName, newerVersion } from "./packs";

describe("groupByName", () => {
  test("no packs is no groups", () => {
    expect(groupByName([])).toEqual([]);
  });

  test("the versions of a name sit together, in the order sent, and so do the names", () => {
    const groups = groupByName([
      packSummary({ id: "buildtime.v1", name: "buildtime", version: "v1" }),
      packSummary({ id: "buildtime.v0", name: "buildtime", version: "v0", newest: false }),
      packSummary({ id: "docs.v1", name: "docs", version: "v1" }),
    ]);

    expect(groups.map((group) => [group.name, group.versions.map((pack) => pack.id)])).toEqual([
      ["buildtime", ["buildtime.v1", "buildtime.v0"]],
      ["docs", ["docs.v1"]],
    ]);
  });
});

describe("descriptionParagraphs", () => {
  test("a hard-wrapped comment is one paragraph, and a blank line starts the next", () => {
    expect(descriptionParagraphs("docs.v1 (DESIGN.md): the Markdown\na repo keeps tells the truth.\n\nA second\n  paragraph.")).toEqual([
      "docs.v1 (DESIGN.md): the Markdown a repo keeps tells the truth.",
      "A second paragraph.",
    ]);
  });

  test("an empty description, or blank lines alone, has no paragraph", () => {
    expect(descriptionParagraphs("")).toEqual([]);
    expect(descriptionParagraphs("\n\n  \n")).toEqual([]);
  });
});

describe("newerVersion", () => {
  const versions = [
    { id: "docs.v4", version: "v4", status: "INCUBATING" },
    { id: "docs.v3", version: "v3", status: "DEPRECATED" },
    { id: "docs.v2", version: "v2", status: "AVAILABLE" },
    { id: "docs.v0", version: "v0", status: "AVAILABLE" },
  ] as const;

  test("is the highest version above this one that is not incubating", () => {
    expect(newerVersion(packDetail({ version: "v1", newest: false, versions: [...versions] }))?.id).toBe("docs.v3");
  });

  test("never a version below this one, nor an incubating one", () => {
    expect(newerVersion(packDetail({ version: "v3", newest: false, versions: [...versions] }))).toBeUndefined();
    expect(newerVersion(packDetail({ version: "v10", versions: [...versions] }))).toBeUndefined();
  });

  test("numbers are numbers: v10 is above v9", () => {
    const found = newerVersion(packDetail({ version: "v9", versions: [{ id: "docs.v10", version: "v10", status: "AVAILABLE" }] }));
    expect(found?.id).toBe("docs.v10");
  });

  test("a pack with no other version has none", () => {
    expect(newerVersion(packDetail())).toBeUndefined();
  });
});
