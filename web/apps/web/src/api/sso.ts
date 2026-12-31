/**
 * Single sign-on with the server's OpenID Connect provider, from the website's
 * side. Kept out of api/auth.ts, which every page load pulls in: this is
 * loaded only by the sign-in screen, Settings, and a page load that comes back
 * from the provider.
 */

// Through the barrel, which the page has already loaded, rather than from
// ./client and ./runtime directly: importing those from a lazy chunk splits
// them out of the API chunk into requests of their own on every cold start.
import { api, runtimeConfig } from "../api";
import { resumeSharedCopyAddress } from "../utils/sharedCopy";

/** Single sign-on as Settings shows it: whether the server has it, and what this account linked. */
export type SsoStatus = {
  enabled: boolean;
  providerName: string | null;
  linked: { label: string | null; createdAt: string; lastUsedAt: string | null } | null;
};

/**
 * What the API's single sign-on callback said, in this page's address
 * fragment (`#sso=…`, `#sso-error=…` or `#sso-totp=…`). The fragment never
 * reaches a server, which is why the callback uses it.
 */
export type SsoOutcome =
  | { kind: "signed-in" }
  | { kind: "linked" }
  | { kind: "totp"; challenge: string }
  | { kind: "error"; code: string };

/** The outcome in a fragment such as `#sso-error=not_linked`, or null when it holds none. */
export function parseSsoFragment(hash: string): SsoOutcome | null {
  const params = new URLSearchParams(hash.replace(/^#/, ""));
  const result = params.get("sso");
  if (result === "signed-in" || result === "linked") return { kind: result };
  const challenge = params.get("sso-totp");
  if (challenge) return { kind: "totp", challenge };
  const code = params.get("sso-error");
  if (code && /^[a-z_]{1,32}$/.test(code)) return { kind: "error", code };
  return null;
}

/**
 * Reads the callback's outcome from this page's address and takes it out of
 * the address, so a reload or a shared link doesn't repeat it and a two-factor
 * challenge doesn't sit in the history. Only the kinds asked for are taken.
 */
export function takeSsoOutcome(kinds: SsoOutcome["kind"][]): SsoOutcome | null {
  const outcome = parseSsoFragment(window.location.hash);
  if (!outcome || !kinds.includes(outcome.kind)) return null;
  window.history.replaceState(window.history.state, "", window.location.pathname + window.location.search);
  return outcome;
}

/**
 * What a failed single sign-on means, for the person who tried. `provider` is
 * the name the server gave it ("Authentik"), or a generic one.
 */
export function ssoErrorMessage(code: string, provider: string | null): string {
  const name = provider ?? "single sign-on";
  switch (code) {
    case "not_linked":
      return `That ${name} account isn't linked to a Fetch account. Sign in with your password, then link it in Settings → Single sign-on.`;
    case "taken":
      return `That ${name} account is already linked to another Fetch account.`;
    case "denied":
      return `${name} didn't sign you in.`;
    case "expired":
      return "That sign-in took too long, or was started in another browser. Try again.";
    case "password_reset":
      return "This account has a temporary password. Sign in with it and choose your own first.";
    case "account_gone":
      return "The account that started this no longer exists.";
    default:
      return `Signing in with ${name} didn't work. Try again, or use your password.`;
  }
}

/**
 * After the single sign-on callback set this browser's session cookie: asks
 * the API which session that is (the cookie itself is out of reach), the same
 * way a pre-cookie sign-in moves over. Runs before the app renders, so it
 * opens signed in.
 */
export async function finishSsoSignIn(): Promise<void> {
  if (!takeSsoOutcome(["signed-in"])) return;
  try {
    const response = await fetch(`${runtimeConfig.getApiBase()}/auth/session`, {
      method: "POST",
      credentials: "include",
      headers: { "X-Fetch-Client": "web" },
    });
    if (!response.ok) return;
    const body = (await response.json().catch(() => null)) as { sessionId?: unknown } | null;
    if (typeof body?.sessionId === "string" && body.sessionId) {
      runtimeConfig.clearProfileId();
      runtimeConfig.setSessionId(body.sessionId);
      // A shared list's "Copy to my Fetch" that sent them to sign in (#1258):
      // the app opens on its Lists page, once a profile is picked.
      resumeSharedCopyAddress();
    }
  } catch {
    // Unreachable: the sign-in screen shows, and signing in again works.
  }
}

/** The single sign-on calls, which live with the rest of sign-in in api/auth.ts. */
export const ssoApi = {
  startSsoSignIn: () => api.startSsoSignIn(),
  getSso: () => api.getSso(),
  startSsoLink: (currentPassword: string) => api.startSsoLink(currentPassword),
  unlinkSso: (currentPassword: string) => api.unlinkSso(currentPassword),
};
