import type { Prisma } from "@prisma/client";
import {
  decryptSecret,
  encryptSecret,
  encryptSecretUnder,
  decryptSecretUnder,
  isEncryptedSecret,
  isSecretEncryptionAvailable,
  secretKeyRootName,
} from "./secret-box.js";

/**
 * A whole JSON document kept encrypted in a Json column, as `{ sealed }`.
 *
 * A profile's TV settings and Home folders are mostly preferences, but among
 * them are guide links, poster links and addon addresses that carry keys. Which
 * settings do is the TV app's business and changes with it, so the document is
 * sealed as one rather than by picking fields out of it.
 *
 * A row from before this is still a plain document and reads as one; the
 * startup pass (`secret-migration.ts`) seals it.
 */

/** The ciphertext in a stored value, or null when the value isn't sealed. */
const sealedText = (stored: unknown): string | null => {
  if (typeof stored !== "object" || stored === null || Array.isArray(stored)) return null;
  const entries = Object.entries(stored);
  const [key, value] = entries[0] ?? [];
  return entries.length === 1 && key === "sealed" && typeof value === "string" && isEncryptedSecret(value) ? value : null;
};

export const isSealedDocument = (stored: unknown): boolean => sealedText(stored) !== null;

/** What to store for `document`: sealed, or as it is where this process has no key (development). */
export const sealDocument = (context: string, document: unknown): Prisma.InputJsonValue =>
  isSecretEncryptionAvailable()
    ? { sealed: encryptSecret(context, JSON.stringify(document)) }
    : (document as Prisma.InputJsonValue);

const parse = (plain: string | null): Prisma.JsonValue | undefined => {
  if (plain === null) return undefined;
  try {
    return JSON.parse(plain) as Prisma.JsonValue;
  } catch {
    return undefined;
  }
};

/** The document in a stored value, or undefined when the current key can't open it. */
export const openDocument = (context: string, stored: Prisma.JsonValue): Prisma.JsonValue | undefined => {
  const sealed = sealedText(stored);
  return sealed === null ? stored : parse(decryptSecret(context, sealed));
};

/** {@link sealDocument} from one key to another, for `fetch rotate-key`. Undefined when `oldRoot` can't open it. */
export const resealDocument = (
  oldRoot: string,
  newRoot: string,
  context: string,
  stored: Prisma.JsonValue
): Prisma.InputJsonValue | undefined => {
  const sealed = sealedText(stored);
  const plain = sealed === null ? JSON.stringify(stored) : decryptSecretUnder(oldRoot, context, sealed);
  return plain === null ? undefined : { sealed: encryptSecretUnder(newRoot, context, plain) };
};

/**
 * Stored settings this server can't open, because its encryption key changed.
 * Thrown where the document is what was asked for: answering "none" would have
 * a TV take them all as removed, and a save replace what the old key could
 * still bring back. Fastify answers with `statusCode`.
 */
export class DocumentUnreadableError extends Error {
  readonly statusCode = 503;
  readonly code = "document_unreadable";

  constructor(what: string) {
    super(
      `${what} can't be read since the server's encryption key changed. Put the previous ${secretKeyRootName()} back, ` +
        `or run "fetch forget-unreadable" on the server to start over.`
    );
    this.name = "DocumentUnreadableError";
  }
}
