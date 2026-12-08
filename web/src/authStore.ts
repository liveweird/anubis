// The signed-in state outside React: who is listening, why the sign-in page opens with a notice, and where a sign-in goes next.
// Kept apart from the route guards (auth.tsx) so that file exports components only (fast refresh).

import { TOKEN_KEY } from "./api/session";

/** The cross-repo overview, the root: where a sign-in lands when no deep link was saved. */
export const OVERVIEW_PATH = "/";

/** A repo and pack pair's trend page (the pair travels in the query). */
export const TREND_PATH = "/trend";

/** The kept runs. */
export const RUNS_PATH = "/runs";

/** The catalogue: every pack version, grouped by name. */
export const PACKS_PATH = "/packs";

/** One pack version's catalogue page, the address an ADR links (`/packs/docs.v1`). */
export function packPath(id: string): string {
  return `${PACKS_PATH}/${encodeURIComponent(id)}`;
}

/** The release notes, where the version stamp and the account menu lead. */
export const CHANGELOG_PATH = "/changelog";

const listeners = new Set<() => void>();

/** Subscribe to the session changing in this tab (notifyAuthChange) or another (a `storage` event on the token key, or a cleared storage). */
export function subscribeAuth(cb: () => void): () => void {
  const onStorage = (e: StorageEvent) => {
    if (e.key === TOKEN_KEY || e.key === null) cb();
  };
  window.addEventListener("storage", onStorage);
  listeners.add(cb);
  return () => {
    window.removeEventListener("storage", onStorage);
    listeners.delete(cb);
  };
}

export function notifyAuthChange(): void {
  listeners.forEach((cb) => cb());
}

let signedOutPending = false;

/** The session ended on its own (a rejected refresh) or by sign-out: the sign-in page opens with a notice. */
export function flagSignedOut(): void {
  signedOutPending = true;
}

/** Whether a notice is pending, without consuming it (the sign-in page reads it during render). */
export function pendingSignedOut(): boolean {
  return signedOutPending;
}

export function consumeSignedOut(): boolean {
  const pending = signedOutPending;
  signedOutPending = false;
  return pending;
}

export type SignInLocationState = { from?: { pathname?: string; search?: string; hash?: string } } | null;

/** Where a sign-in goes: the saved deep link with its query AND fragment (a run report's card is addressed by the fragment), else the overview. */
export function signInDestination(state: SignInLocationState): string {
  const from = state?.from;
  if (!from?.pathname) return OVERVIEW_PATH;
  return `${from.pathname}${from.search ?? ""}${from.hash ?? ""}`;
}
