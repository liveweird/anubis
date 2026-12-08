// Auth flows: login and logout (transport in ./http, session state in ./session).

import { API_BASE, ApiError, refreshPairDetached, safeJson, timeoutSignal } from "./http";
import type { paths } from "./schema";
import { clearSession, getSessionSnapshot, isSessionCurrent, persistSession } from "./session";

type LoginBody = paths["/api/v1/login"]["post"]["requestBody"]["content"]["application/json"];
type LoginOk = paths["/api/v1/login"]["post"]["responses"]["200"]["content"]["application/json"];

/** Signs in and keeps the session. Throws ApiError on 401 (wrong email or password) and 429 (locked out for a while). */
export async function login(credentials: LoginBody): Promise<LoginOk> {
  const requestSession = getSessionSnapshot();
  const res = await fetch(`${API_BASE}/api/v1/login`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify(credentials),
    signal: timeoutSignal(),
  });
  if (!res.ok) throw new ApiError(res.status, await safeJson(res));
  const data = (await res.json()) as LoginOk;
  if (isSessionCurrent(requestSession)) persistSession(data);
  return data;
}

export async function logout(): Promise<void> {
  const { token, refreshToken } = getSessionSnapshot();
  // Invalidate the captured session before waiting for the best-effort server revocation. A
  // subsequent login owns a new generation and cannot be erased when this delayed call settles.
  clearSession();
  if (!token) return;
  const sendLogout = (accessToken: string, refreshBody: string | null) =>
    fetch(`${API_BASE}/api/v1/logout`, {
      method: "POST",
      headers: { Authorization: `Bearer ${accessToken}`, "Content-Type": "application/json" },
      // Include the refresh token so an explicit logout revokes it too, not just the access token.
      body: JSON.stringify({ refreshToken: refreshBody }),
      signal: timeoutSignal(),
    });
  try {
    const res = await sendLogout(token, refreshToken);
    // /logout needs a valid access token, and after idle (or a lost refresh response) the stored one has
    // expired: without this the 401 would leave the refresh token alive. Renew the pair, detached from the
    // already-cleared session, and revoke the NEW pair, whose refresh token is the live one.
    if (res.status === 401 && refreshToken) {
      const renewed = await refreshPairDetached(refreshToken);
      if (renewed) await sendLogout(renewed.token, renewed.refreshToken);
    }
  } catch {
    // Best-effort revoke: offline/timeout must not block the LOCAL sign-out. A rejected
    // fetch skipping clearSession would leave the user apparently signed in.
  }
}
