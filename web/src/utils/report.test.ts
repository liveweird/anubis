import { describe, expect, test } from "vitest";
import { history } from "../test/fixtures";
import {
  cardId,
  cardIdFromHash,
  formatInstant,
  formatNumber,
  formatSigned,
  isImprovement,
  lastChange,
  scoreDelta,
  shortCommit,
  trendValues,
  withUnit,
} from "./report";

describe("report rules", () => {
  test("an instant reads as UTC to the minute", () => {
    expect(formatInstant("2026-12-07T10:04:30Z")).toBe("2026-12-07 10:04 UTC");
  });

  test("a commit is cut to seven characters", () => {
    expect(shortCommit("0123456789abcdef")).toBe("0123456");
    expect(shortCommit("abc")).toBe("abc");
  });

  test("numbers follow the locale, at most two decimals, a missing one is a dash", () => {
    expect(formatNumber(1234.567, "en")).toBe("1,234.57");
    expect(formatNumber(1.5, "pl")).toBe("1,5");
    expect(formatNumber(null, "en")).toBe("—");
  });

  test("a negative number takes U+2212 like the change column, in every locale", () => {
    expect(formatNumber(-10, "en")).toBe("−10");
    expect(formatNumber(-12.5, "pl")).toBe("−12,5");
    expect(formatNumber(10, "en")).toBe("10");
  });

  test("the shared vector: the evidence link's fragment for an odd repo name finds its card", () => {
    // The same string ReportUrlTest pins as the link the Kotlin side builds for run `a/b`: repo `my repo#?ü&=+`, pack buildtime.v0.
    const fragment = "#my%20repo%23%3F%C3%BC%26%3D%2B/buildtime.v0";
    const id = cardIdFromHash(fragment);
    expect(id).toBe("my repo#?ü&=+/buildtime.v0");
    expect(cardId({ name: "my repo#?ü&=+", pack: "buildtime.v0" })).toBe(id);
  });

  test("a unit follows its number after a space, and a unit-less number has no trailing space", () => {
    expect(withUnit("540", "s")).toBe("540 s");
    expect(withUnit("9", "")).toBe("9");
  });

  test("a signed number takes U+2212 for a fall, plus for a rise and none for zero", () => {
    expect(formatSigned(-3, "en")).toBe("−3");
    expect(formatSigned(2.5, "en")).toBe("+2.5");
    expect(formatSigned(0, "en")).toBe("0");
  });

  test("a score delta needs both scores", () => {
    expect(scoreDelta(80, 83)).toBe(-3);
    expect(scoreDelta(80, 80)).toBe(0);
    expect(scoreDelta(null, 80)).toBeNull();
    expect(scoreDelta(80, null)).toBeNull();
  });

  test("a trend keeps one measurement's values and skips a point that did not take it", () => {
    const base = history([10, 20, 30]);
    base.items[1] = { ...base.items[1], measurements: [] };
    expect(trendValues(base, { check: "ci-times", name: "p90" })).toEqual([10, 30]);
    expect(trendValues(base, { check: "ci-times", name: "other" })).toEqual([]);
    expect(trendValues(base, { check: "docs", name: "p90" })).toEqual([]);
  });

  test("the last change is the newest minus the one before, rounded to two decimals", () => {
    expect(lastChange([])).toBeNull();
    expect(lastChange([5])).toBeNull();
    expect(lastChange([1, 4, 4.3])).toBeCloseTo(0.3, 5);
    expect(lastChange([0.1, 0.1004])).toBe(0);
  });

  test("a change is an improvement by the measurement's direction, and none when it is zero", () => {
    expect(isImprovement(2, "HIGHER_IS_BETTER")).toBe(true);
    expect(isImprovement(-2, "HIGHER_IS_BETTER")).toBe(false);
    expect(isImprovement(-2, "LOWER_IS_BETTER")).toBe(true);
    expect(isImprovement(2, "LOWER_IS_BETTER")).toBe(false);
    expect(isImprovement(0, "LOWER_IS_BETTER")).toBeNull();
  });

  test("the card a fragment names: decoded, taken as written when malformed, none when empty", () => {
    expect(cardIdFromHash("#hammurabi/buildtime.v0")).toBe("hammurabi/buildtime.v0");
    expect(cardIdFromHash("#my%20repo/docs.v1")).toBe("my repo/docs.v1");
    expect(cardIdFromHash("#bad%E0%A4%A/docs.v1")).toBe("bad%E0%A4%A/docs.v1");
    expect(cardIdFromHash("plain")).toBe("plain");
    expect(cardIdFromHash("#")).toBeNull();
    expect(cardIdFromHash("")).toBeNull();
  });
});
