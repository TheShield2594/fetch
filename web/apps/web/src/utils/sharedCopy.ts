import { storageKeys } from "./cacheKeys";

/**
 * "Copy to my Fetch" on a shared list's page (#1258). The page itself makes no
 * credentialed request, so its button is a plain link into the signed-in app:
 * `/lists?copyShared=<listId>/<key>`, which the Lists page acts on once.
 *
 * Signing in on the way can leave that address (a single sign-on round trip
 * comes back to `/`), so the shared page also notes the copy for this tab, and
 * the sign-in screens go back to it (`afterSignIn`).
 */

export const COPY_SHARED_PARAM = "copyShared";

const VALUE = /^([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})\/([A-Za-z0-9_-]{43})$/i;
const STORAGE_KEY = storageKeys.pendingSharedCopy;

/** The list and key a `copyShared` value names, or null for anything else. */
export function parseCopyShared(value: string | null | undefined): { listId: string; key: string } | null {
  const match = value ? VALUE.exec(value) : null;
  return match ? { listId: match[1]!, key: match[2]! } : null;
}

/** The Lists page address that copies this shared list. */
export const copySharedHref = (listId: string, key: string) =>
  `/lists?${COPY_SHARED_PARAM}=${encodeURIComponent(listId)}/${encodeURIComponent(key)}`;

export function rememberSharedCopy(value: string): void {
  try {
    window.sessionStorage.setItem(STORAGE_KEY, value);
  } catch {
    // Storage unavailable: the address itself still carries it.
  }
}

export function pendingSharedCopy(): string | null {
  try {
    const value = window.sessionStorage.getItem(STORAGE_KEY);
    return parseCopyShared(value) ? value : null;
  } catch {
    return null;
  }
}

export function forgetSharedCopy(): void {
  try {
    window.sessionStorage.removeItem(STORAGE_KEY);
  } catch {
    // Nothing was kept.
  }
}

/**
 * Where signing in should go next for a noted copy: the Lists page that makes
 * it, or undefined when there is none. The sign-in screens (the setup card and
 * the front page) hand it to App, which goes there; they are loaded only to
 * sign in, so none of this is in the app's first download.
 */
export function afterSignIn(): string | undefined {
  const pending = parseCopyShared(pendingSharedCopy());
  return pending ? copySharedHref(pending.listId, pending.key) : undefined;
}

/**
 * Notes a copy the address asks for (`/lists?copyShared=…`) before signing in,
 * in the tab that will sign in: a link opened in a new tab, or one whose
 * sign-in goes through single sign-on and comes back to `/`.
 */
export function rememberSharedCopyFromAddress(): void {
  const here = new URL(window.location.href);
  const value = here.pathname === "/lists" ? here.searchParams.get(COPY_SHARED_PARAM) : null;
  if (parseCopyShared(value)) rememberSharedCopy(value!);
}

/**
 * Back from single sign-on with a session: the address the app opens at is
 * the noted copy's, so the profile picker hands over to the Lists page.
 */
export function resumeSharedCopyAddress(): void {
  const next = afterSignIn();
  if (next) window.history.replaceState(window.history.state, "", next);
}
