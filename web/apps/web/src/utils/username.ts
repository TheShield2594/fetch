/**
 * The username rule, shared by the setup wizard and the account settings so
 * the copy never drifts from what the server accepts. Matches
 * `USERNAME_PATTERN` in `apps/api/src/routes/auth.ts`; names are stored in
 * lower case, which is why the pattern has no upper-case letters.
 */
export const USERNAME_PATTERN = /^[a-z0-9_.-]{3,32}$/;

/** One sentence: what a username may be. Shown under fields that ask for one, and reused as their error. */
export const USERNAME_RULE = "3–32 characters: letters, numbers, dots, dashes or underscores.";
