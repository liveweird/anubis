import { useSyncExternalStore } from "react";
import { APP_VERSION } from "../changelog/version";

// Device-level "what's new" state for the changelog (like anubis.lang, it survives a sign-out). A module-level listener set plus
// useSyncExternalStore lets the account menu's dot clear the moment the Changelog page marks the version seen: a plain localStorage read in
// the shell would only refresh on the next navigation. Hand-rolled guarded read and write on purpose: nothing else keeps view state.
// Two small safeguards: where storage refuses the write (private mode, a full quota) the version is remembered in memory, so the dot can
// still be dismissed in this tab; and a `storage` event (another tab marked it seen) refreshes the readers, so the dot clears there too.
const STORAGE_KEY = "anubis.changelog";

const listeners = new Set<() => void>();

/** The version marked seen when storage would not take it: this tab's memory only. */
let memorySeen: string | null = null;

function readSeenVersion(): string | null {
  if (memorySeen !== null) return memorySeen;
  try {
    const raw = localStorage.getItem(STORAGE_KEY);
    if (raw) {
      const parsed = JSON.parse(raw) as { seenVersion?: unknown };
      if (typeof parsed.seenVersion === "string") return parsed.seenVersion;
    }
  } catch {
    // Corrupt state: treat it as never seen.
  }
  return null;
}

/** Records the current app version as seen and refreshes any mounted indicators. */
export function markChangelogSeen() {
  try {
    localStorage.setItem(STORAGE_KEY, JSON.stringify({ seenVersion: APP_VERSION }));
  } catch {
    // Storage unavailable: this tab remembers it instead.
    memorySeen = APP_VERSION;
  }
  listeners.forEach((notify) => notify());
}

function onStorage(event: StorageEvent) {
  // The key, or null when the whole storage was cleared.
  if (event.key === STORAGE_KEY || event.key === null) listeners.forEach((notify) => notify());
}

function subscribe(listener: () => void) {
  listeners.add(listener);
  window.addEventListener("storage", onStorage);
  return () => {
    listeners.delete(listener);
    if (listeners.size === 0) window.removeEventListener("storage", onStorage);
  };
}

/** True while the newest changelog entry has not been viewed on this device. */
export function useChangelogUnseen(): boolean {
  return useSyncExternalStore(subscribe, () => readSeenVersion() !== APP_VERSION);
}
