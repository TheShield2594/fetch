/**
 * Signing in: the first-run admin, username and password, invites, and the
 * admin's list of accounts.
 *
 * Every call that signs someone in gets the session back as an HttpOnly cookie
 * and records the session's id, so a caller only has to move on to the next
 * screen.
 */

import { request, WEB_CLIENT_HEADERS } from "./client";
import { LEGACY_PROFILE_TOKEN_KEY, LEGACY_TOKEN_KEY, runtimeConfig, SESSION_TOKEN_PREFIX } from "./runtime";

export type Account = {
  id: string;
  username: string;
  isAdmin: boolean;
  /** Set when someone else chose the password (the admin, or the server's `fetch` command). */
  mustChangePassword?: boolean;
  /** Whether signing in asks for a code from an authenticator app. */
  totpEnabled?: boolean;
};

/**
 * What `login` answers with a right password on an account with two-factor
 * sign-in on: no session yet, but a challenge to send back with a code.
 */
export type TotpChallenge = { totpRequired: true; challenge: string };

export const isTotpChallenge = (value: Account | TotpChallenge): value is TotpChallenge =>
  "totpRequired" in value && value.totpRequired === true;

export type TotpStatus = { enabled: boolean; enabledAt: string | null; recoveryCodesLeft: number };

/** The second factor as typed: a code from the app, or one of the recovery codes. */
export type SecondFactor = { code: string } | { recoveryCode: string };

/** What the admin types again to act on someone else's account: their own password, and a code when they have two-factor on. */
export type AdminProof = { adminPassword: string } & Partial<Record<"code" | "recoveryCode", string>>;

/** One place the account is signed in: a browser session or a paired TV. */
export type SignIn =
  | {
      kind: "browser";
      id: string;
      /** This browser. */
      current: boolean;
      userAgent: string | null;
      ipAddress: string | null;
      createdAt: string;
      lastUsedAt: string;
      expiresAt: string;
    }
  | {
      kind: "tv";
      id: string;
      current: false;
      name: string;
      appVersion: string | null;
      createdAt: string;
      lastUsedAt: string | null;
    };

/** A personal access token as Settings lists it. The token itself is only in the response that made it. */
export type AccessToken = {
  id: string;
  name: string;
  readOnly: boolean;
  createdAt: string;
  lastUsedAt: string | null;
  expiresAt: string | null;
};

export type AccountEvent = {
  id: string;
  kind: string;
  detail: string | null;
  ipAddress: string | null;
  userAgent: string | null;
  createdAt: string;
};

export type Invite = {
  id: string;
  createdAt: string;
  expiresAt: string;
  usedAt: string | null;
  usedBy: string | null;
};

export type AccountSummary = Account & { createdAt: string; profileCount: number };

/**
 * What a sign-in answers the website with. The session itself arrived as an
 * HttpOnly cookie on the same response; `sessionId` is its non-secret row id.
 */
type SignedIn = { account: Account; sessionId: string };

/**
 * Records the session the API just set a cookie for. The profile picked on
 * this device belonged to whoever was signed in before, so it goes — unless
 * the same person is coming straight back after their session expired, when
 * the profile they had comes with them (#1142).
 */
const signIn = (result: SignedIn) => {
  // The session's expiry may have left a note (#1142): the same person
  // signing straight back in gets the profile they had picked back, anyone
  // else starts at the picker as before.
  const ended = runtimeConfig.takeSessionEnded();
  if (ended?.accountId === result.account.id && ended.profileId)
    runtimeConfig.setProfileId(ended.profileId);
  else runtimeConfig.clearProfileId();
  runtimeConfig.noteAccount(result.account.id);
  runtimeConfig.setSessionId(result.sessionId);
  return result.account;
};

/** How long the one-off move into a cookie may hold up the first render. */
const MIGRATION_TIMEOUT_MS = 8000;

/**
 * Moves a sign-in from before session cookies into one, so upgrading doesn't
 * sign anybody out. Runs once, before the app renders.
 *
 * The session token (and a PIN profile's access token) used to sit in
 * localStorage. If one is there, it is sent once to `POST /auth/session`,
 * which answers with the same session as an HttpOnly cookie; both copies are
 * then deleted. A token the API turns down is deleted too, and the app opens
 * on the sign-in screen as it would have anyway. If the API can't be reached,
 * the token stays where it was for the next load to try again, and this load
 * uses it as a bearer header so the app still works.
 *
 * A token without the session prefix is the server's `API_TOKEN`, stored by a
 * browser from before accounts existed. It is taken out of storage and kept in
 * memory, for the first-run form to offer.
 */
export async function migrateLegacySession(): Promise<void> {
  let legacy: string;
  let legacyProfileToken: string;
  try {
    legacy = window.localStorage.getItem(LEGACY_TOKEN_KEY)?.trim() ?? "";
    legacyProfileToken = window.localStorage.getItem(LEGACY_PROFILE_TOKEN_KEY)?.trim() ?? "";
  } catch {
    // Storage unavailable (private mode, blocked site data): nothing to move.
    return;
  }

  const forgetLegacy = () => {
    window.localStorage.removeItem(LEGACY_TOKEN_KEY);
    window.localStorage.removeItem(LEGACY_PROFILE_TOKEN_KEY);
  };

  if (!legacy) {
    if (legacyProfileToken) forgetLegacy();
    return;
  }

  if (!legacy.startsWith(SESSION_TOKEN_PREFIX)) {
    runtimeConfig.setLegacyApiToken(legacy);
    forgetLegacy();
    return;
  }

  const headers: Record<string, string> = { ...WEB_CLIENT_HEADERS, Authorization: `Bearer ${legacy}` };
  const profileId = runtimeConfig.getProfileId();
  // The PIN capability moves too, so a locked profile doesn't ask for its PIN
  // again just because Fetch was upgraded.
  if (profileId && legacyProfileToken) {
    headers["x-profile-id"] = profileId;
    headers["x-profile-token"] = legacyProfileToken;
  }

  const controller = new AbortController();
  const timeout = setTimeout(() => controller.abort(), MIGRATION_TIMEOUT_MS);
  let response: Response;
  try {
    response = await fetch(`${runtimeConfig.getApiBase()}/auth/session`, {
      method: "POST",
      credentials: "include",
      headers,
      signal: controller.signal,
    });
  } catch {
    runtimeConfig.setLegacyBearer(legacy);
    return;
  } finally {
    clearTimeout(timeout);
  }

  if (response.ok) {
    const body = (await response.json().catch(() => null)) as { sessionId?: unknown } | null;
    forgetLegacy();
    if (typeof body?.sessionId === "string" && body.sessionId) {
      runtimeConfig.setSessionId(body.sessionId);
    } else {
      // An API too old to know the route can't have set a cookie either.
      runtimeConfig.setLegacyBearer(legacy);
    }
    return;
  }

  if (response.status === 401 || response.status === 403 || response.status === 400) {
    // The token was already dead: signed out elsewhere, expired, or revoked.
    forgetLegacy();
    runtimeConfig.clearSession();
    return;
  }

  // Anything else (a 5xx, a proxy error page) says nothing about the token.
  runtimeConfig.setLegacyBearer(legacy);
}

export const authApi = {
  getAuthStatus() {
    /** `sso`: the single sign-on provider's name when the server has one; absent from an older server. */
    return request<{ setupRequired: boolean; sso?: { providerName: string } | null }>("/auth/status");
  },
  /** Where to send the browser to sign in with the single sign-on provider (see api/sso.ts). */
  startSsoSignIn() {
    return request<{ url: string }>("/auth/oidc/login", { method: "POST" });
  },
  getSso() {
    return request<{
      enabled: boolean;
      providerName: string | null;
      linked: { label: string | null; createdAt: string; lastUsedAt: string | null } | null;
    }>("/auth/oidc");
  },
  /** Where to send the browser to link a provider account; the password is asked first. */
  startSsoLink(currentPassword: string) {
    return request<{ url: string }>("/auth/oidc/link", { method: "POST", body: JSON.stringify({ currentPassword }) });
  },
  /** Also signs out the other browsers that signed in with it. */
  unlinkSso(currentPassword: string) {
    return request<void>("/auth/oidc/link", { method: "DELETE", body: JSON.stringify({ currentPassword }) });
  },
  /** The first account, which becomes the admin. Needs the server's API token. */
  async bootstrapAdmin(apiToken: string, username: string, password: string) {
    return signIn(
      await request<SignedIn>("/auth/bootstrap", {
        method: "POST",
        headers: { Authorization: `Bearer ${apiToken}`, "Content-Type": "application/json" },
        body: JSON.stringify({ username, password }),
      })
    );
  },
  /**
   * Signs in, or, for an account with two-factor sign-in on, answers with the
   * challenge `loginWithSecondFactor` finishes it with.
   */
  async login(username: string, password: string): Promise<Account | TotpChallenge> {
    const result = await request<SignedIn | TotpChallenge>("/auth/login", {
      method: "POST",
      body: JSON.stringify({ username, password }),
    });
    if ("totpRequired" in result && result.totpRequired) return result;
    return signIn(result as SignedIn);
  },
  async loginWithSecondFactor(challenge: string, factor: SecondFactor) {
    return signIn(
      await request<SignedIn>("/auth/login/totp", { method: "POST", body: JSON.stringify({ challenge, ...factor }) })
    );
  },
  getTotpStatus() {
    return request<TotpStatus>("/auth/totp");
  },
  /** A new secret to add to an authenticator app. Two-factor stays off until `enableTotp`. */
  startTotpSetup(currentPassword: string) {
    return request<{ secret: string; uri: string }>("/auth/totp/setup", {
      method: "POST",
      body: JSON.stringify({ currentPassword }),
    });
  },
  /** Turns two-factor on with a code from the new secret. The recovery codes are shown this once. */
  enableTotp(code: string) {
    return request<{ recoveryCodes: string[] }>("/auth/totp/enable", { method: "POST", body: JSON.stringify({ code }) });
  },
  disableTotp(currentPassword: string, factor: SecondFactor) {
    return request<void>("/auth/totp/disable", { method: "POST", body: JSON.stringify({ currentPassword, ...factor }) });
  },
  /** New recovery codes in place of the old ones, shown this once. */
  regenerateRecoveryCodes(currentPassword: string, factor: SecondFactor) {
    return request<{ recoveryCodes: string[] }>("/auth/totp/recovery-codes", {
      method: "POST",
      body: JSON.stringify({ currentPassword, ...factor }),
    });
  },
  /**
   * Whether an invite link can still be used: asked when its page opens, so a
   * dead link says so before the form is filled in (#1140).
   */
  checkInvite(inviteCode: string) {
    return request<InviteCheck>("/auth/invite/check", {
      method: "POST",
      body: JSON.stringify({ inviteCode }),
    });
  },
  async register(inviteCode: string, username: string, password: string) {
    return signIn(
      await request<SignedIn>("/auth/register", {
        method: "POST",
        body: JSON.stringify({ inviteCode, username, password }),
      })
    );
  },
  /**
   * Ends this device's session: the API deletes it and expires both cookies.
   * Signs out locally even if the server can't be reached — the cookie is then
   * left behind, but its session is still one a password change or another
   * sign-out can end, and the next request that reaches the API with it after
   * it expires takes it away.
   */
  async logout() {
    try {
      await request<void>("/auth/logout", { method: "POST" });
    } finally {
      runtimeConfig.clearProfileId();
      runtimeConfig.clearSession();
    }
  },
  async getMe() {
    const me = await request<{ account: Account | null; isAdmin: boolean; sessionId?: string | null | undefined }>("/auth/me");
    // The tab now knows whose session this is; a 401 later will want the name
    // for its note (#1142).
    runtimeConfig.noteAccount(me.account?.id ?? null);
    return me;
  },
  /**
   * Signs every other browser out; with `signOutTvs`, every TV too. Deletes
   * the account's access tokens unless `revokeAccessTokens` is false, and with
   * `replaceLinks` stops every address that works without signing in.
   */
  changePassword(
    currentPassword: string,
    newPassword: string,
    options: { signOutTvs?: boolean; revokeAccessTokens?: boolean; replaceLinks?: boolean } = {}
  ) {
    return request<void>("/auth/password", {
      method: "POST",
      body: JSON.stringify({ currentPassword, newPassword, ...options }),
    });
  },
  changeUsername(username: string, currentPassword: string) {
    return request<{ account: Account }>("/auth/me", {
      method: "PATCH",
      body: JSON.stringify({ username, currentPassword }),
    });
  },
  /** Deletes the signed-in account and everything in it, then signs out here. */
  async deleteMyAccount(currentPassword: string, factor?: SecondFactor) {
    await request<void>("/auth/me", { method: "DELETE", body: JSON.stringify({ currentPassword, ...factor }) });
    runtimeConfig.clearProfileId();
    runtimeConfig.clearSession();
  },
  getSignIns() {
    return request<{ sessions: SignIn[] }>("/auth/sessions");
  },
  /** Ends one browser's sign-in. A TV is ended with `revokeDevice`. */
  revokeSession(id: string) {
    return request<void>(`/auth/sessions/${encodeURIComponent(id)}`, { method: "DELETE" });
  },
  /** Ends every other browser's sign-in, and if asked every TV's and every access token. */
  revokeOtherSessions(also: { includeTvs: boolean; revokeAccessTokens: boolean; replaceLinks: boolean }) {
    return request<{ browsers: number; tvs: number; accessTokens: number }>("/auth/sessions/revoke-others", {
      method: "POST",
      body: JSON.stringify(also),
    });
  },
  /** A page of events, newest first; `before`, an event's id, asks for the ones older than it. */
  getActivity(before?: string) {
    return request<{ events: AccountEvent[]; more?: boolean }>(
      `/auth/activity${before ? `?before=${encodeURIComponent(before)}` : ""}`
    );
  },
  createInvite(expiresInDays?: number) {
    return request<{ invite: { id: string; code: string; expiresAt: string }; url: string | null }>(
      "/auth/invites",
      { method: "POST", body: JSON.stringify(expiresInDays ? { expiresInDays } : {}) }
    );
  },
  getInvites() {
    return request<{ invites: Invite[] }>("/auth/invites");
  },
  revokeInvite(id: string) {
    return request<void>(`/auth/invites/${encodeURIComponent(id)}`, { method: "DELETE" });
  },
  /** This account's personal access tokens. Never the tokens themselves. */
  getAccessTokens() {
    return request<{ tokens: AccessToken[] }>("/auth/tokens");
  },
  /** Makes an access token. `token` is shown this once. */
  createAccessToken(input: { currentPassword: string; name: string; readOnly: boolean; expiresInDays: number | null }) {
    return request<{ token: string; accessToken: AccessToken }>("/auth/tokens", {
      method: "POST",
      body: JSON.stringify(input),
    });
  },
  revokeAccessToken(id: string) {
    return request<void>(`/auth/tokens/${encodeURIComponent(id)}`, { method: "DELETE" });
  },
  getWebhookKey() {
    /** `lastUsedAt`: when a media server last reached a webhook with this key, to the minute; null if none has. */
    return request<{ configured: boolean; createdAt: string | null; lastUsedAt?: string | null }>("/auth/webhook-key");
  },
  /** Makes this account's webhook key, replacing any it had. The key is shown this once. */
  createWebhookKey(currentPassword: string) {
    return request<{ key: string; createdAt: string }>("/auth/webhook-key", {
      method: "POST",
      body: JSON.stringify({ currentPassword }),
    });
  },
  removeWebhookKey() {
    return request<void>("/auth/webhook-key", { method: "DELETE" });
  },
  getAccounts() {
    return request<{ accounts: AccountSummary[] }>("/auth/accounts");
  },
  deleteAccount(id: string, proof: AdminProof) {
    return request<void>(`/auth/accounts/${encodeURIComponent(id)}`, { method: "DELETE", body: JSON.stringify(proof) });
  },
  /** A temporary password for a member; they choose their own at their next sign-in. */
  setMemberPassword(id: string, newPassword: string, proof: AdminProof) {
    return request<void>(`/auth/accounts/${encodeURIComponent(id)}/password`, {
      method: "POST",
      body: JSON.stringify({ newPassword, ...proof }),
    });
  },
  /** Turns off a member's two-factor sign-in, for a lost authenticator. */
  removeMemberTotp(id: string, proof: AdminProof) {
    return request<void>(`/auth/accounts/${encodeURIComponent(id)}/totp/remove`, {
      method: "POST",
      body: JSON.stringify(proof),
    });
  },
  /** Hands the admin role to another account. The caller stops being the admin. */
  makeAdmin(id: string, proof: AdminProof) {
    return request<void>(`/auth/accounts/${encodeURIComponent(id)}/make-admin`, {
      method: "POST",
      body: JSON.stringify(proof),
    });
  },
};

/** `POST /auth/invite/check`: whether an invite link is still good, and if not, why. */
export type InviteCheck =
  | { valid: true; expiresAt: string }
  | { valid: false; reason: "unknown" | "used" | "expired" };

/** The invite code in an `/invite/<code>` link, if this page was opened from one. */
export const inviteCodeFromPath = (pathname: string): string | null => {
  const match = /^\/invite\/([A-Za-z0-9_-]+)\/?$/.exec(pathname);
  return match?.[1] ?? null;
};
