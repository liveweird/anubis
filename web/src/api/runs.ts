// The read API of the kept runs: thin wrappers over `jsonRequest` (transport in ./http), types from ./schema.

import { jsonRequest } from "./http";
import type { components } from "./schema";

export type RunPage = components["schemas"]["RunPage"];
export type RunSummary = components["schemas"]["RunSummary"];
export type Run = components["schemas"]["Run"];
export type ResultSummary = components["schemas"]["ResultSummary"];
export type ResultDetail = components["schemas"]["ResultDetail"];
export type History = components["schemas"]["History"];
export type Acceptance = components["schemas"]["Acceptance"];
export type Measurement = components["schemas"]["Measurement"];
export type Verdict = ResultSummary["verdict"];

/** How many runs a page of the list holds. */
export const RUNS_PAGE_SIZE = 20;

/** How many trend points a result's sparkline reads (the server's own maximum). */
const TREND_LIMIT = 100;

export function getRuns(page: number, pageSize: number, signal?: AbortSignal): Promise<RunPage> {
  return jsonRequest<RunPage>(`/api/v1/runs?page=${page}&pageSize=${pageSize}`, { signal });
}

export function getRun(runId: string, signal?: AbortSignal): Promise<Run> {
  return jsonRequest<Run>(`/api/v1/runs/${encodeURIComponent(runId)}`, { signal });
}

export function getResult(id: number, signal?: AbortSignal): Promise<ResultDetail> {
  return jsonRequest<ResultDetail>(`/api/v1/results/${id}`, { signal });
}

export function getResultHistory(id: number, signal?: AbortSignal): Promise<History> {
  return jsonRequest<History>(`/api/v1/results/${id}/history?limit=${TREND_LIMIT}`, { signal });
}
