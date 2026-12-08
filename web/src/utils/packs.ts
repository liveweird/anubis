// The catalogue's pure shapes: the pack versions grouped by name, and a description split into paragraphs. No React here.

import type { PackDetail, PackSummary, PackVersion } from "../api/packs";

interface PackGroup {
  name: string;
  /** The versions of the name, in the order the server sent them (newest first). */
  versions: PackSummary[];
}

/** The pack versions grouped by name, the groups and the versions in the order the server sent them (by name, newest version first). */
export function groupByName(items: readonly PackSummary[]): PackGroup[] {
  const groups = new Map<string, PackGroup>();
  for (const item of items) {
    const group = groups.get(item.name) ?? { name: item.name, versions: [] };
    group.versions.push(item);
    groups.set(item.name, group);
  }
  return [...groups.values()];
}

/**
 * A pack's description as paragraphs: the manifest's comment is hard-wrapped, so a single newline is a space and a blank line ends
 * a paragraph. An empty description has none.
 */
export function descriptionParagraphs(description: string): string[] {
  const paragraphs: string[][] = [[]];
  for (const line of description.split("\n").map((text) => text.trim())) {
    if (line === "") paragraphs.push([]);
    else paragraphs[paragraphs.length - 1].push(line);
  }
  return paragraphs.filter((lines) => lines.length > 0).map((lines) => lines.join(" "));
}

/** A version label's number: `v12` is 12. */
function versionNumber(version: string): number {
  return Number(version.slice(1));
}

/**
 * The version a reader of an older page should move to: the highest version above this one that is not incubating (an incubating one
 * may change freely and cannot be adopted, so it is no successor). The server sends the other versions newest first. None when no such
 * version exists.
 */
export function newerVersion(pack: PackDetail): PackVersion | undefined {
  return pack.versions.find((other) => other.status !== "INCUBATING" && versionNumber(other.version) > versionNumber(pack.version));
}
