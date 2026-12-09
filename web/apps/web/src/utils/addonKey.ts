/**
 * Whether an addon's address looks like it carries someone's own key: a debrid
 * or account key, a token, a password. Share my setup leaves those unticked
 * until the sharer chooses them, so a link sent to a relative doesn't hand over
 * a paid account by default.
 *
 * Deliberately suspicious: a plain address (`https://host/manifest.json`, or a
 * short path in front of it) is the only kind that passes. A query string, a
 * long path part, a part that names a key or a debrid service, or one that
 * reads like an encoded blob is flagged. Flagging a harmless one costs a tick;
 * missing a key costs the sharer their account.
 */

const KEY_WORDS =
  /debrid|premiumize|torbox|easynews|offcloud|apikey|api_key|api-key|token|key=|passw|secret|auth|session|login|user(?:name)?=/i;

/** A part that long is configuration at best, and a key often enough. */
const LONG_PART = 16;

/** Mixed letters and digits with nothing to read in them: a hash, an id, base64. */
const looksEncoded = (part: string): boolean =>
  (/^[0-9a-f]{8,}$/i.test(part) && /\d/.test(part)) ||
  (part.length >= 10 && /^[A-Za-z0-9+/=_-]+$/.test(part) && /\d/.test(part) && /[A-Za-z]/.test(part));

const decode = (part: string): string => {
  try {
    return decodeURIComponent(part);
  } catch {
    return part;
  }
};

export function looksLikePersonalKey(manifestUrl: string): boolean {
  let url: URL;
  try {
    url = new URL(manifestUrl);
  } catch {
    // Not an address this can read: say so, rather than vouch for it.
    return true;
  }
  if (url.search.length > 1 || url.hash.length > 1 || url.username || url.password) return true;
  const parts = url.pathname.split("/").filter(Boolean);
  if (parts.at(-1)?.toLowerCase() === "manifest.json") parts.pop();
  return parts.some((raw) => {
    const part = decode(raw);
    return part.length >= LONG_PART || KEY_WORDS.test(part) || looksEncoded(part);
  });
}
