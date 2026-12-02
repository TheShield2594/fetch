import { guardedFetch, type GuardedRequest, type OutboundScope, readBodyText, ResponseTooLargeError } from "./ssrf.js";

/**
 * Fetching a stream badge pack someone gave the website by address (#1036).
 *
 * The browser can't fetch it itself: the site's Content-Security-Policy only
 * lets it reach this deployment's origins. So the server fetches it, under the
 * same rules as every other user-configured target (`ssrf.ts`): the profile's
 * outbound scope, redirects refused, the connection pinned to checked
 * addresses. The body goes back as text; the website parses it with the TV's
 * rules (`@fetch/shared/stream-badges`). As for addon manifests, a failure is a
 * verdict, never the status code or body, and the address is not logged whole.
 */

/** `RegexGuard.MAX_BADGE_IMPORT_BYTES` on the TV: the largest pack file it downloads. */
export const MAX_BADGE_PACK_BYTES = 2 * 1024 * 1024;
const BADGE_PACK_TIMEOUT_MS = 10_000;

export const BADGE_PACK_BLOCKED_REASON = "That address isn't one this server may fetch.";
export const BADGE_PACK_UNREACHABLE_REASON = "The address didn't answer. Check it and try again.";
export const BADGE_PACK_REJECTED_REASON = "The address answered, but not with a badge pack (a JSON file of filters).";

export type BadgePackResult = { ok: true; body: string } | { ok: false; reason: string; detail?: string };

export type BadgePackFetcher = (url: string, scope: OutboundScope, init: GuardedRequest) => Promise<Response | null>;

/** The address as an `http(s)` URL without its fragment, or null when it isn't one. */
export const normalizeBadgePackUrl = (raw: string): string | null => {
  let url: URL;
  try {
    url = new URL(raw.trim());
  } catch {
    return null;
  }
  if (url.protocol !== "http:" && url.protocol !== "https:") return null;
  url.hash = "";
  return url.toString();
};

/** Scheme, host and the file's name: enough to tell packs apart in a log, without a query that may hold a token. */
export const badgePackUrlForLog = (packUrl: string): string => {
  try {
    const url = new URL(packUrl);
    return `${url.protocol}//${url.host}/…/${url.pathname.split("/").pop() ?? ""}`;
  } catch {
    return "(invalid URL)";
  }
};

export const fetchBadgePack = async (
  packUrl: string,
  scope: OutboundScope,
  { fetcher = guardedFetch }: { fetcher?: BadgePackFetcher } = {}
): Promise<BadgePackResult> => {
  let response: Response | null;
  try {
    response = await fetcher(packUrl, scope, {
      headers: { Accept: "application/json" },
      signal: AbortSignal.timeout(BADGE_PACK_TIMEOUT_MS),
    });
  } catch (error) {
    return {
      ok: false,
      reason: BADGE_PACK_UNREACHABLE_REASON,
      detail: error instanceof Error ? (error.cause instanceof Error ? error.cause.message : error.message) : "fetch failed",
    };
  }
  if (!response) return { ok: false, reason: BADGE_PACK_BLOCKED_REASON };
  const rejected = (detail: string): BadgePackResult => ({ ok: false, reason: BADGE_PACK_REJECTED_REASON, detail });
  if (!response.ok) {
    await response.body?.cancel().catch(() => undefined);
    return rejected(`HTTP ${response.status}`);
  }
  let body: string;
  try {
    body = await readBodyText(response, MAX_BADGE_PACK_BYTES);
  } catch (error) {
    // Too large is the pack's fault; a stream cut off or timed out is the network's, and worth a retry.
    if (error instanceof ResponseTooLargeError) {
      return { ok: false, reason: "That badge pack is too large (the most is 2 MB).", detail: "body too large" };
    }
    return { ok: false, reason: BADGE_PACK_UNREACHABLE_REASON, detail: error instanceof Error ? error.message : "body cut off" };
  }
  try {
    const parsed: unknown = JSON.parse(body);
    if (typeof parsed !== "object" || parsed === null || Array.isArray(parsed)) return rejected("not a JSON object");
  } catch {
    return rejected("the body isn't JSON");
  }
  return { ok: true, body };
};
