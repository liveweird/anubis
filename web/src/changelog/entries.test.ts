import { describe, expect, test } from "vitest";
// The release's other two places for its version, read as text by Vite (`?raw`): the root of the repo is three directories above this file,
// and a `?raw` import needs no Node types and no guess about the working directory.
import buildGradle from "../../../build.gradle.kts?raw";
import serverSpec from "../../../server/src/main/resources/openapi/documentation.yaml?raw";
import { CHANGELOG } from "./entries";
import { APP_VERSION } from "./version";

describe("changelog entries", () => {
  test("the app version is the newest entry's version", () => {
    expect(APP_VERSION).toBe(CHANGELOG[0].version);
  });

  test("the app version is the release's: the root build.gradle.kts version and the server spec's info.version", () => {
    expect(/^version = "([^"]+)"/m.exec(buildGradle)?.[1]).toBe(APP_VERSION);
    expect(/^info:\n(?: {2}.*\n)*? {2}version: (\S+)/m.exec(serverSpec)?.[1]).toBe(APP_VERSION);
  });

  test("entries are sorted newest first (same-day releases keep authoring order)", () => {
    for (let i = 1; i < CHANGELOG.length; i++) {
      expect(CHANGELOG[i - 1].date >= CHANGELOG[i].date).toBe(true);
    }
  });

  test("versions are unique, and strictly descending by semantic version", () => {
    const versions = CHANGELOG.map((e) => e.version);
    expect(new Set(versions).size).toBe(versions.length);
    const parts = (version: string) => version.split(".").map(Number);
    for (let i = 1; i < versions.length; i++) {
      const [newer, older] = [parts(versions[i - 1]), parts(versions[i])];
      const firstDifference = newer.findIndex((part, index) => part !== older[index]);
      expect(newer[firstDifference]).toBeGreaterThan(older[firstDifference]);
    }
  });

  test("the oldest entry is 0.1.0, the scaffold", () => {
    expect(CHANGELOG.at(-1)?.version).toBe("0.1.0");
  });

  test("every entry has a version, an ISO date, and both language bodies with a bold title and two to five bullets", () => {
    for (const entry of CHANGELOG) {
      expect(entry.version).toMatch(/^\d+\.\d+\.\d+$/);
      expect(entry.date).toMatch(/^\d{4}-\d{2}-\d{2}$/);
      for (const text of [entry.en, entry.pl]) {
        expect(text).toMatch(new RegExp(`^\\*\\*Anubis ${entry.version.replaceAll(".", "\\.")} — .+\\*\\*\n\n`));
        const bullets = text.split("\n").filter((line) => line.startsWith("- "));
        expect(bullets.length).toBeGreaterThanOrEqual(2);
        expect(bullets.length).toBeLessThanOrEqual(5);
      }
    }
  });
});
