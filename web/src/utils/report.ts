// The report's pure rules: how an instant, a number, a score change and a trend are spelled. No React here, so each is tested alone.

import type { History, Measurement } from "../api/runs";
import { TREND_PATH } from "../authStore";

/** `2026-12-07T10:00:00Z` as `2026-12-07 10:00 UTC`: the store's instants are UTC, and one spelling reads the same in every locale. */
export function formatInstant(iso: string): string {
  return `${iso.slice(0, 16).replace("T", " ")} UTC`;
}

/** The first seven characters of a commit: the length `git log --oneline` shows. */
export function shortCommit(commit: string): string {
  return commit.slice(0, 7);
}

/**
 * A number in the reader's locale, at most two decimals (a measurement is not more precise than that), a fall's minus as U+2212 (as
 * the change column spells it); a missing one is a dash.
 */
export function formatNumber(value: number | null, locale: string): string {
  return value === null ? "—" : new Intl.NumberFormat(locale, { maximumFractionDigits: 2 }).format(value).replace("-", "−");
}

/** A formatted number and its unit, a space between; a unit-less measurement (a count) has no trailing space. */
export function withUnit(text: string, unit: string): string {
  return unit === "" ? text : `${text} ${unit}`;
}

/** A signed number: U+2212 for a fall, `+` for a rise (the sign rule of the 6.9 message), none for zero. */
export function formatSigned(value: number, locale: string): string {
  const magnitude = new Intl.NumberFormat(locale, { maximumFractionDigits: 2 }).format(Math.abs(value));
  if (value === 0) return magnitude;
  return `${value < 0 ? "−" : "+"}${magnitude}`;
}

/** The change since the last kept score of the repo and pack: null when there is no score or no earlier one. */
export function scoreDelta(score: number | null, previousScore: number | null): number | null {
  return score === null || previousScore === null ? null : score - previousScore;
}

/** The values of one measurement over a trend, oldest first; a point that did not take it is skipped. */
export function trendValues(history: History, measurement: Pick<Measurement, "check" | "name">): number[] {
  return history.items.flatMap((point) => {
    const found = point.measurements.find((m) => m.check === measurement.check && m.name === measurement.name);
    return found ? [found.value] : [];
  });
}

/** The newest value minus the one before it, to the two decimals a figure is shown at; null for a trend of fewer than two points. */
export function lastChange(values: readonly number[]): number | null {
  return values.length < 2 ? null : Math.round((values[values.length - 1] - values[values.length - 2]) * 100) / 100;
}

/** Whether a change moved the measurement the good way (null for no change). */
export function isImprovement(change: number, direction: Measurement["direction"]): boolean | null {
  if (change === 0) return null;
  return direction === "HIGHER_IS_BETTER" ? change > 0 : change < 0;
}

/**
 * The element id of a result's card, and so the fragment of its evidence link: `<repo name>/<pack>` (`hammurabi/buildtime.v0`). Two
 * results of one run with the same repo name and pack share it (names are unique in targets.yaml today): the first card owns it.
 */
export function cardId(result: { name: string; pack: string }): string {
  return `${result.name}/${result.pack}`;
}

/** The card a link's fragment names (`#hammurabi/buildtime.v0`), or null for none; a malformed escape is taken as written. */
export function cardIdFromHash(hash: string): string | null {
  const fragment = hash.startsWith("#") ? hash.slice(1) : hash;
  if (fragment === "") return null;
  try {
    return decodeURIComponent(fragment);
  } catch {
    return fragment;
  }
}

/**
 * Where a result's card is: its run's report, at the fragment `<repo name>/<pack>` (each part percent-encoded, the slash between them
 * not): the shape of the evidence links Toadie shows (`EvidenceLinks` in core), so the report opens the card exactly as such a link does.
 */
export function cardPath(runId: string, result: { name: string; pack: string }): string {
  return `/runs/${encodeURIComponent(runId)}#${encodeURIComponent(result.name)}/${encodeURIComponent(result.pack)}`;
}

/** A pair's trend page: the repo's address and the pack travel in the query (an address has slashes, and a repo name is not unique). */
export function trendPath(repo: string, pack: string): string {
  return `${TREND_PATH}?${new URLSearchParams({ repo, pack }).toString()}`;
}

/** The page the address asks for (`?page=2`): a positive whole number, else the first. */
export function pageOf(raw: string | null): number {
  const page = Number(raw);
  return Number.isInteger(page) && page >= 1 ? page : 1;
}

/** The units of a relative age, the largest first, in seconds (a month is 30 days and a year 365: an age, not a calendar). */
const AGE_UNITS: readonly (readonly [Intl.RelativeTimeFormatUnit, number])[] = [
  ["year", 365 * 24 * 3600],
  ["month", 30 * 24 * 3600],
  ["week", 7 * 24 * 3600],
  ["day", 24 * 3600],
  ["hour", 3600],
  ["minute", 60],
];

/**
 * How long before `now` (epoch millis) an instant was, in the reader's language and the largest unit that has a whole value
 * ("2 days ago"); under a minute it is the locale's phrase for the current minute. The caller supplies `now`, so a render never
 * reads the clock.
 */
export function formatAge(iso: string, locale: string, now: number): string {
  const formatter = new Intl.RelativeTimeFormat(locale, { numeric: "auto" });
  const seconds = Math.round((Date.parse(iso) - now) / 1000);
  const unit = AGE_UNITS.find(([, size]) => Math.abs(seconds) >= size);
  return unit ? formatter.format(Math.trunc(seconds / unit[1]), unit[0]) : formatter.format(0, "minute");
}

const SPAN_UNITS: readonly (readonly [Intl.NumberFormatOptions["unit"], number])[] = [
  ["day", 24 * 3600],
  ["hour", 3600],
  ["minute", 60],
];

/**
 * How long ago an instant was as a plain span ("5 hours", "2 days"), in whole units of the largest that fits; a span under a minute is
 * "0 minutes". The caller supplies `now`, so a render never reads the clock.
 */
export function formatSpan(iso: string, locale: string, now: number): string {
  const seconds = Math.max(0, Math.round((now - Date.parse(iso)) / 1000));
  const [unit, size] = SPAN_UNITS.find(([, length]) => seconds >= length) ?? SPAN_UNITS[SPAN_UNITS.length - 1];
  return new Intl.NumberFormat(locale, { style: "unit", unit, unitDisplay: "long" }).format(Math.floor(seconds / size));
}

/** How old a kept result may be and still count as current: past it the overview dims its cell. */
const STALE_AFTER_MS = 30 * 24 * 3600 * 1000;

/**
 * The whole days before `now` (epoch millis) that an instant was when it is STALE, that is more than 30 days before; null when it
 * is not (exactly 30 days is still current). The caller supplies `now`, so a render never reads the clock.
 */
export function staleDays(iso: string, now: number): number | null {
  const age = now - Date.parse(iso);
  return age > STALE_AFTER_MS ? Math.floor(age / (24 * 3600 * 1000)) : null;
}

/** An acceptance's move of a baseline as `540 → 600`: the words for "there was none" (`noBaseline`) stand for a missing old value. */
export function baselineMove(oldValue: number | null, newValue: number, locale: string, noBaseline: string): string {
  return `${oldValue === null ? noBaseline : formatNumber(oldValue, locale)} → ${formatNumber(newValue, locale)}`;
}
