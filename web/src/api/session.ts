// Session state: the token pair's storage and the render-time accessors (transport lives in ./http).
// The server has ONE account and keeps its sessions in memory, so there is nothing else to remember about the user: the
// pair, and an identity that tells one sign-in from the next.

import type { components } from "./schema";

type LoginSuccess = components["schemas"]["LoginResponse"];

export type SessionSnapshot = Readonly<{
  generation: number;
  identity: string | null;
  token: string | null;
  refreshToken: string | null;
}>;

/** Every key of the session starts with this prefix (the cross-tab listeners match on it). */
export const AUTH_STORAGE_PREFIX = "anubis.auth.";

export const TOKEN_KEY = `${AUTH_STORAGE_PREFIX}token`;
const REFRESH_TOKEN_KEY = `${AUTH_STORAGE_PREFIX}refreshToken`;
const REFRESH_EXPIRES_KEY = `${AUTH_STORAGE_PREFIX}refreshExpiresAt`;
const SESSION_IDENTITY_KEY = `${AUTH_STORAGE_PREFIX}sessionIdentity`;

type SessionIdentityListener = () => void;
const sessionIdentityListeners = new Set<SessionIdentityListener>();

// Changes made through this module advance the generation. The persisted identity additionally
// catches another tab replacing localStorage, while the token-pair comparison protects refresh
// publication within one logical session.
let sessionGeneration = 0;

/** Subscribe to same-tab logical session replacements (login, logout, or definitive expiry). */
export function subscribeSessionIdentityChange(listener: SessionIdentityListener): () => void {
  sessionIdentityListeners.add(listener);
  return () => sessionIdentityListeners.delete(listener);
}

function notifySessionIdentityChange(): void {
  sessionIdentityListeners.forEach((listener) => listener());
}

function newSessionIdentity(): string {
  return crypto.randomUUID();
}

function getSessionIdentity(): string | null {
  const stored = localStorage.getItem(SESSION_IDENTITY_KEY);
  if (stored || !getToken()) return stored;
  // A token without an identity (written by something else) receives one on first use. If another tab
  // races this, the different stored value makes pending work fail closed as stale.
  const identity = newSessionIdentity();
  localStorage.setItem(SESSION_IDENTITY_KEY, identity);
  return identity;
}

export function getToken(): string | null {
  return localStorage.getItem(TOKEN_KEY);
}

export function getRefreshToken(): string | null {
  return localStorage.getItem(REFRESH_TOKEN_KEY);
}

export function getSessionSnapshot(): SessionSnapshot {
  return {
    generation: sessionGeneration,
    identity: getSessionIdentity(),
    token: getToken(),
    refreshToken: getRefreshToken(),
  };
}

export function isSameSessionIdentity(left: SessionSnapshot, right: SessionSnapshot): boolean {
  return left.generation === right.generation && left.identity === right.identity;
}

export function isSameSession(left: SessionSnapshot, right: SessionSnapshot): boolean {
  return isSameSessionIdentity(left, right)
    && left.token === right.token
    && left.refreshToken === right.refreshToken;
}

export function isSessionCurrent(snapshot: SessionSnapshot): boolean {
  return isSameSession(snapshot, getSessionSnapshot());
}

export function clearSession(): void {
  localStorage.removeItem(TOKEN_KEY);
  localStorage.removeItem(REFRESH_TOKEN_KEY);
  localStorage.removeItem(REFRESH_EXPIRES_KEY);
  localStorage.removeItem(SESSION_IDENTITY_KEY);
  sessionGeneration += 1;
  notifySessionIdentityChange();
}

function storeSession(data: LoginSuccess): void {
  localStorage.setItem(TOKEN_KEY, data.token);
  localStorage.setItem(REFRESH_TOKEN_KEY, data.refreshToken);
  localStorage.setItem(REFRESH_EXPIRES_KEY, String(data.refreshExpiresAt));
}

/** When the stored refresh token expires (epoch ms), or 0 when none is stored: a later or equal one is a newer rotation. */
function storedRefreshExpiry(): number {
  return Number(localStorage.getItem(REFRESH_EXPIRES_KEY)) || 0;
}

/** Persist the access + refresh pair returned by /login: a new logical session, with an identity of its own. */
export function persistSession(data: LoginSuccess): void {
  storeSession(data);
  localStorage.setItem(SESSION_IDENTITY_KEY, newSessionIdentity());
  sessionGeneration += 1;
  notifySessionIdentityChange();
}

/**
 * Publish a rotated token pair if the exact credentials sent to /refresh still own storage. The server keeps ONE live pair per session:
 * every refresh retires the previous refresh token and deletes the previous access token. So when storage moved on meanwhile (two
 * tabs refreshed at once, the second inside the server's replay grace) the answer is still the newest pair when it belongs to the SAME
 * logical session and its refresh token does not expire before the stored one (a later rotation expires later or, within the clock's resolution, at the same instant): it is kept, and the older pair
 * the other tab stored is dropped. An answer for a session that was replaced or ended is never published.
 */
export function persistRefreshedSession(
  data: LoginSuccess,
  expected: SessionSnapshot,
): SessionSnapshot | null {
  const stored = getSessionSnapshot();
  const current = isSameSession(expected, stored);
  const newerOfSameSession = isSameSessionIdentity(expected, stored) && stored.token !== null && data.refreshExpiresAt >= storedRefreshExpiry();
  if (!current && !newerOfSameSession) return null;
  storeSession(data);
  return getSessionSnapshot();
}
