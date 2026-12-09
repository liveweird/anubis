// The read API of the runner's health: a thin wrapper over `jsonRequest` (transport in ./http), types from ./schema.

import { jsonRequest } from "./http";
import type { components } from "./schema";

export type RunnerHealth = components["schemas"]["RunnerHealth"];
export type RunnerKind = components["schemas"]["RunnerKind"];
export type RunnerAttempt = components["schemas"]["RunnerAttempt"];
export type RunnerReason = components["schemas"]["RunnerReason"];

export function getRunner(signal?: AbortSignal): Promise<RunnerHealth> {
  return jsonRequest<RunnerHealth>("/api/v1/runner", { signal });
}
