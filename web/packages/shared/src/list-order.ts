/**
 * A fingerprint of a stretch of a list's manual order (#1394): the titles in
 * the order a client read them. A reorder carries the fingerprint of the
 * order it was based on as `expected`, and the API computes the same over the
 * order it holds now; when they differ, someone else arranged the list in
 * between, and the reorder is refused (409) rather than overwriting it.
 *
 * Synchronous and dependency-free so the website and the API compute it the
 * same way. It isn't a security measure, only a cheap way to compare two
 * orders without sending one of them: cyrb53, a 53-bit hash, over
 * "type:imdbId" lines, with the count in front so a stretch and its prefix
 * never share a value.
 */
export function listOrderFingerprint(refs: readonly { type: string; imdbId: string }[]): string {
  let h1 = 0xdeadbeef;
  let h2 = 0x41c6ce57;
  const mix = (text: string) => {
    for (let i = 0; i < text.length; i += 1) {
      const code = text.charCodeAt(i);
      h1 = Math.imul(h1 ^ code, 2654435761);
      h2 = Math.imul(h2 ^ code, 1597334677);
    }
  };
  mix(`${refs.length}\n`);
  for (const ref of refs) mix(`${ref.type}:${ref.imdbId}\n`);
  h1 = Math.imul(h1 ^ (h1 >>> 16), 2246822507);
  h1 ^= Math.imul(h2 ^ (h2 >>> 13), 3266489909);
  h2 = Math.imul(h2 ^ (h2 >>> 16), 2246822507);
  h2 ^= Math.imul(h1 ^ (h1 >>> 13), 3266489909);
  const value = 4294967296 * (2097151 & h2) + (h1 >>> 0);
  return value.toString(36);
}
