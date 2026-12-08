// The overview's pure shape: the kept pairs laid out as a matrix of repos by packs. No React here, so it is tested alone.

import type { OverviewCell } from "../api/overview";

interface OverviewRow {
  /** The repo's address: what tells two repos of one name apart. */
  repo: string;
  name: string;
  /** One entry per pack of the matrix, in its order: the pair's latest kept result, or null when the repo never kept one for that pack. */
  cells: (OverviewCell | null)[];
}

export interface OverviewMatrix {
  /** Every pack id that has a kept result, sorted. */
  packs: string[];
  /** One row per repo address, sorted by name and then by address. */
  rows: OverviewRow[];
}

/** Text order by code unit: the same in every environment, unlike a locale's collation. */
function compare(a: string, b: string): number {
  if (a < b) return -1;
  return a > b ? 1 : 0;
}

/** The pairs as a matrix: the packs across, a row per repo, an empty cell where a repo never kept a result for a pack. */
export function overviewMatrix(items: readonly OverviewCell[]): OverviewMatrix {
  const packs = [...new Set(items.map((cell) => cell.result.pack))].sort(compare);
  const byRepo = new Map<string, { name: string; cells: Map<string, OverviewCell> }>();
  for (const cell of items) {
    const row = byRepo.get(cell.result.repo) ?? { name: cell.result.name, cells: new Map<string, OverviewCell>() };
    row.cells.set(cell.result.pack, cell);
    byRepo.set(cell.result.repo, row);
  }
  const rows = [...byRepo]
    .map(([repo, row]) => ({ repo, name: row.name, cells: packs.map((pack) => row.cells.get(pack) ?? null) }))
    .sort((a, b) => compare(a.name, b.name) || compare(a.repo, b.repo));
  return { packs, rows };
}
