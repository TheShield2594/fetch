/** The most titles one bulk add or remove may name: the server's cap. */
export const BULK_CHUNK = 500;

/**
 * `run` over `items` in chunks the server accepts, one after another. Select
 * all can pick a whole list, which can be thousands of titles. Stops at the
 * first chunk that fails (a 429 says to slow down, not to try the rest), and
 * says which titles went through and which didn't.
 *
 * Shared by the Lists page's select mode and the Shelf's.
 */
export async function inBulkChunks<T>(
  items: readonly T[],
  run: (chunk: T[]) => Promise<unknown>
): Promise<{ done: T[]; failed: T[]; error: unknown }> {
  const done: T[] = [];
  for (let start = 0; start < items.length; start += BULK_CHUNK) {
    const chunk = items.slice(start, start + BULK_CHUNK);
    try {
      await run(chunk);
    } catch (error) {
      return { done, failed: items.slice(start), error };
    }
    done.push(...chunk);
  }
  return { done, failed: [], error: null };
}
