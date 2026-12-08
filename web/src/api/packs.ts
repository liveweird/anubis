// The read API of the catalogue pages: thin wrappers over `jsonRequest` (transport in ./http), types from ./schema.

import { jsonRequest } from "./http";
import type { components } from "./schema";

export type PackList = components["schemas"]["PackList"];
export type PackSummary = components["schemas"]["PackSummary"];
export type PackDetail = components["schemas"]["PackDetail"];
export type PackCheck = components["schemas"]["PackCheck"];
export type PackThreshold = components["schemas"]["PackThreshold"];
export type PackVersion = components["schemas"]["PackVersion"];
export type PackStatus = components["schemas"]["PackStatus"];

export function getPacks(signal?: AbortSignal): Promise<PackList> {
  return jsonRequest<PackList>("/api/v1/packs", { signal });
}

export function getPack(id: string, signal?: AbortSignal): Promise<PackDetail> {
  return jsonRequest<PackDetail>(`/api/v1/packs/${encodeURIComponent(id)}`, { signal });
}
