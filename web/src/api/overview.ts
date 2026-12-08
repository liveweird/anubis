// The read API of the cross-repo overview and a pair's trend: thin wrappers over `jsonRequest` (transport in ./http), types from ./schema.

import { jsonRequest } from "./http";
import type { components } from "./schema";

export type Overview = components["schemas"]["Overview"];
export type OverviewCell = components["schemas"]["OverviewCell"];
export type PairTrend = components["schemas"]["PairTrend"];
export type ScorePoint = components["schemas"]["ScorePoint"];

/** How many results a page of a pair's trend holds (the server's own maximum). */
export const TREND_PAGE_SIZE = 100;

export function getOverview(signal?: AbortSignal): Promise<Overview> {
  return jsonRequest<Overview>("/api/v1/overview", { signal });
}

export function getTrend(repo: string, pack: string, page: number, pageSize: number, signal?: AbortSignal): Promise<PairTrend> {
  const query = new URLSearchParams({ repo, pack, page: String(page), pageSize: String(pageSize) });
  return jsonRequest<PairTrend>(`/api/v1/trend?${query.toString()}`, { signal });
}
