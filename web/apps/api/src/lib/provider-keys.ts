import type { Prisma } from "@prisma/client";
import { SECRET_CONTEXT, decryptSecret, encryptSecret } from "./secret-box.js";

/**
 * The API keys someone typed into a TV or the desktop app for one profile (a
 * TMDB key, an MDBList key, an Anime-Skip client id), kept here so the next
 * device signed in to that profile has them without their being typed again.
 *
 * The website never uses them: it stores what a device sends and hands it back
 * to the profile's other devices, and to nothing else (no browser session reads
 * them). Sign-ins that renew themselves (Trakt, Simkl) are deliberately not
 * here: two devices sharing one refresh token sign each other out.
 *
 * The document holds one sealed string, the JSON of the name-to-key map
 * encrypted like every other stored credential (lib/secret-box.ts), so a copy
 * of the database shows which profiles have keys and nothing about them.
 */

export type ProviderKeys = Record<string, string>;

export const MAX_PROVIDER_KEYS = 32;
export const MAX_PROVIDER_KEY_LENGTH = 4096;

/** A device's own name for a key: `tmdb_api_key`, `mdblist_api_key`, … The website doesn't interpret it. */
const NAME_PATTERN = /^[a-z0-9][a-z0-9_.-]{0,63}$/;

/** Why `value` can't be stored as a profile's keys, or null when it can. */
export const providerKeysProblem = (value: unknown): string | null => {
  if (typeof value !== "object" || value === null || Array.isArray(value)) return "must be an object of key names to keys";
  const entries = Object.entries(value);
  if (entries.length > MAX_PROVIDER_KEYS) return `must hold at most ${MAX_PROVIDER_KEYS} keys`;
  for (const [name, key] of entries) {
    if (!NAME_PATTERN.test(name)) return `has a name that isn't lowercase letters, digits, "_", "." or "-": ${JSON.stringify(name.slice(0, 80))}`;
    if (typeof key !== "string" || key.trim().length === 0) return `.${name} must be a non-empty string (leave a key out to remove it)`;
    if (key.length > MAX_PROVIDER_KEY_LENGTH) return `.${name} must be at most ${MAX_PROVIDER_KEY_LENGTH} characters`;
  }
  return null;
};

/** The document to store for `keys`. */
export const sealProviderKeys = (keys: ProviderKeys): Prisma.InputJsonValue => ({
  sealed: encryptSecret(SECRET_CONTEXT.profileProviderKeys, JSON.stringify(keys)),
});

/** The sealed string in a stored document, or null when it isn't one. */
export const sealedProviderKeys = (document: unknown): string | null => {
  if (typeof document !== "object" || document === null || Array.isArray(document)) return null;
  const sealed = (document as { sealed?: unknown }).sealed;
  return typeof sealed === "string" ? sealed : null;
};

/**
 * The keys in a stored document. Null when they can't be read: the encryption
 * key changed since they were saved, or the row isn't one this wrote.
 */
export const openProviderKeys = (document: unknown): ProviderKeys | null => {
  const sealed = sealedProviderKeys(document);
  if (sealed === null) return null;
  const plain = decryptSecret(SECRET_CONTEXT.profileProviderKeys, sealed);
  if (plain === null) return null;
  try {
    const parsed: unknown = JSON.parse(plain);
    return providerKeysProblem(parsed) === null ? (parsed as ProviderKeys) : null;
  } catch {
    return null;
  }
};
