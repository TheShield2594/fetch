/**
 * What an error says to a person.
 *
 * API errors and the errors the app throws on purpose carry sentences written
 * for people (see api/client.ts), so those are shown. A programming error,
 * such as a TypeError from an answer shaped unlike the code expected, is not:
 * "Cannot read properties of null (reading 'rating')" under a row of stars
 * told someone nothing they could act on. That gets the caller's own
 * sentence, and the console gets the real error.
 */
const PROGRAMMING_ERRORS = [TypeError, ReferenceError, SyntaxError, RangeError] as const;

export function userMessage(err: unknown, fallback: string): string {
  if (!(err instanceof Error)) return fallback;
  if (PROGRAMMING_ERRORS.some((kind) => err instanceof kind)) {
    console.error(err);
    return fallback;
  }
  return err.message || fallback;
}
