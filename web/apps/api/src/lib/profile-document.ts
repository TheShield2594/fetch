import type { FastifyReply } from "fastify";
import { Prisma } from "@prisma/client";
import { prisma } from "./prisma.js";
import { isUniqueConstraintError } from "./prisma-tolerant.js";
import { DocumentUnreadableError, openDocument, sealDocument } from "./sealed-document.js";
import { SECRET_CONTEXT } from "./secret-box.js";

/**
 * Per-profile JSON documents that the website stores for the TV: its settings,
 * its Home row order, and the API keys its devices share (encrypted; see
 * lib/provider-keys.ts). The TV settings are encrypted here, whole, because
 * some of them are addresses with a key in them.
 *
 * Every write replaces the whole document and has to say which version it was
 * based on, through `If-Match`. A TV that pulled version 3, and a browser that
 * saved version 4 in the meantime, therefore can't push its stale copy over the
 * browser's: the TV gets a 412, pulls, merges and tries again. Version 0 means
 * "there is no document yet", so the first write sends `If-Match: "0"`.
 */

export type ProfileDocumentKind = "tv-settings" | "home-layout" | "addon-list" | "provider-keys";

export type StoredDocument = {
  document: Prisma.JsonValue;
  version: number;
  updatedAt: Date;
};

/**
 * Records that a profile's addon list changed, as an empty `addon-list`
 * document whose `updatedAt` moves. A TV pairing for the first time reads it
 * to tell a list nobody has set up (null: give the website the TV's addons)
 * from one emptied on purpose. The addons themselves are rows, not this
 * document; its `version` moves with every change, and is what a device's
 * whole-list replace names in `If-Match` so it can't drop what changed since
 * (#1522).
 */
export const touchAddonList = async (profileId: string): Promise<void> => {
  const updatedAt = new Date();
  await prisma.profileDocument.upsert({
    where: { profileId_kind: { profileId, kind: "addon-list" } },
    create: { profileId, kind: "addon-list", document: {}, version: 1, updatedAt },
    update: { version: { increment: 1 }, updatedAt },
  });
};

export const etagFor = (version: number): string => `"${version}"`;

/** The document as it is stored: sealed for the TV settings, as given for the rest. */
const toStored = (kind: ProfileDocumentKind, document: Prisma.InputJsonValue): Prisma.InputJsonValue =>
  kind === "tv-settings" ? sealDocument(SECRET_CONTEXT.profileTvSettings, document) : document;

/** Throws {@link DocumentUnreadableError} for TV settings the current key can't open. */
export const getProfileDocument = async (
  profileId: string,
  kind: ProfileDocumentKind
): Promise<StoredDocument | null> => {
  const row = await prisma.profileDocument.findUnique({
    where: { profileId_kind: { profileId, kind } },
    select: { document: true, version: true, updatedAt: true },
  });
  if (!row || kind !== "tv-settings") return row;
  const document = openDocument(SECRET_CONTEXT.profileTvSettings, row.document);
  if (document === undefined) throw new DocumentUnreadableError("These TV settings");
  return { ...row, document };
};

/**
 * {@link getProfileDocument} for something that only takes a hint from the
 * settings (a ratings key, a preferred language): null too when they can't be
 * read, so the page they were a detail of still loads.
 */
export const peekProfileDocument = async (
  profileId: string,
  kind: ProfileDocumentKind
): Promise<StoredDocument | null> => {
  try {
    return await getProfileDocument(profileId, kind);
  } catch (error) {
    if (error instanceof DocumentUnreadableError) return null;
    throw error;
  }
};

/**
 * The version an `If-Match` header names: `"3"`, `W/"3"` or a bare `3`.
 * `undefined` when the header is absent, `null` when it is there but isn't a
 * version this API issued. `*` is deliberately not accepted — "whatever is
 * there" is exactly the blind overwrite the header exists to prevent.
 */
/** Just the version of a stored document, for a caller that only asks whether it changed. */
export const getProfileDocumentVersion = async (profileId: string, kind: ProfileDocumentKind): Promise<number> => {
  const row = await prisma.profileDocument.findUnique({
    where: { profileId_kind: { profileId, kind } },
    select: { version: true },
  });
  return row?.version ?? 0;
};

export const parseIfMatch = (header: string | string[] | undefined): number | null | undefined => {
  const value = Array.isArray(header) ? header[0] : header;
  if (value === undefined) return undefined;
  const match = /^\s*(?:W\/)?"?(\d{1,9})"?\s*$/.exec(value);
  return match ? Number(match[1]) : null;
};

/**
 * Whether an `If-None-Match` header names `version`: any entity tag in its
 * comma-separated list that is exactly this version's ETag, weak or strong
 * (tags are opaque, so `"04"` is not `"4"`), or `*`, which always matches:
 * the route answers every read with a representation, `{}` at version 0
 * included. Undefined when the header is absent, so the caller reads as usual.
 */
export const ifNoneMatchHits = (header: string | string[] | undefined, version: number): boolean | undefined => {
  if (header === undefined) return undefined;
  const value = Array.isArray(header) ? header.join(",") : header;
  if (value.trim() === "*") return true;
  const etag = etagFor(version);
  // Tags are quoted, so a comma inside one is not a separator.
  const tags = value.match(/(?:W\/)?"[^"]*"/g) ?? [];
  return tags.some((tag) => tag.replace(/^W\//, "") === etag);
};

/**
 * Answers the request for a missing or malformed `If-Match`, and returns the
 * version otherwise. A caller replies with whatever this sent when it is null.
 */
export const requireIfMatch = (header: string | string[] | undefined, reply: FastifyReply): number | null => {
  const version = parseIfMatch(header);
  if (version === undefined) {
    void reply.code(428).send({
      error: "If-Match is required: send the version you last read, or \"0\" if there was none",
      code: "if_match_required",
    });
    return null;
  }
  if (version === null) {
    void reply.code(400).send({ error: "If-Match must be a version, like \"3\"" });
    return null;
  }
  return version;
};

export type WriteResult =
  | { ok: true; stored: StoredDocument }
  | { ok: false; current: { version: number } };

/**
 * Stores `document` as the next version, but only if `expectedVersion` is still
 * the current one. The check and the write are one statement — a conditional
 * update, or an insert the primary key refuses a second time — so two writers
 * racing on the same version can't both succeed.
 */
export const writeProfileDocument = async (
  profileId: string,
  kind: ProfileDocumentKind,
  document: Prisma.InputJsonValue,
  expectedVersion: number
): Promise<WriteResult> => {
  const updatedAt = new Date();

  if (expectedVersion === 0) {
    try {
      const created = await prisma.profileDocument.create({
        data: { profileId, kind, document: toStored(kind, document), version: 1, updatedAt },
        select: { version: true, updatedAt: true },
      });
      return { ok: true, stored: { document: document as Prisma.JsonValue, ...created } };
    } catch (error) {
      if (isUniqueConstraintError(error)) {
        return { ok: false, current: { version: await getProfileDocumentVersion(profileId, kind) } };
      }
      throw error;
    }
  }

  const nextVersion = expectedVersion + 1;
  const { count } = await prisma.profileDocument.updateMany({
    where: { profileId, kind, version: expectedVersion },
    data: { document: toStored(kind, document), version: nextVersion, updatedAt },
  });
  if (count === 0) return { ok: false, current: { version: await getProfileDocumentVersion(profileId, kind) } };
  return { ok: true, stored: { document: document as Prisma.JsonValue, version: nextVersion, updatedAt } };
};

/** The 412 a stale write gets, carrying the version to re-read. */
export const sendVersionConflict = (reply: FastifyReply, current: { version: number } | null) => {
  const version = current?.version ?? 0;
  reply.header("ETag", etagFor(version));
  return reply.code(412).send({
    error: "This was changed somewhere else since you loaded it. Reload to see the latest version.",
    code: "version_conflict",
    version,
  });
};

// ─── Shape checks for documents the API doesn't interpret ───

/**
 * The TV's settings are a few KB, but the document also carries up to three
 * imported stream badge packs, each of which the TV caps at 160 KB stored
 * (`STREAM_BADGE_IMPORT_MAX_STORED_BYTES`) and which grow a little more when
 * escaped into a string value (#1030). This leaves room for all three and the
 * settings, below the smallest body limit `MAX_BODY_SIZE_MB` allows (1 MB),
 * without letting a document the size of a database dump through.
 */
export const MAX_TV_SETTINGS_BYTES = 768 * 1024;

/** How deep an opaque document may nest; the TV's own settings blob is three. */
const MAX_DEPTH = 12;

const depthOf = (value: unknown, depth = 0): number => {
  if (depth > MAX_DEPTH) return depth;
  if (Array.isArray(value)) return value.reduce<number>((max, entry) => Math.max(max, depthOf(entry, depth + 1)), depth);
  if (typeof value === "object" && value !== null) {
    return Object.values(value).reduce<number>((max, entry) => Math.max(max, depthOf(entry, depth + 1)), depth);
  }
  return depth;
};

/**
 * Why `value` can't be stored as an opaque document, or null when it can: it
 * has to be a JSON object, no larger than `maxBytes` serialized, and nested no
 * deeper than a settings document plausibly would be.
 */
export const opaqueDocumentProblem = (value: unknown, maxBytes: number): string | null => {
  if (typeof value !== "object" || value === null || Array.isArray(value)) {
    return "must be a JSON object";
  }
  if (Buffer.byteLength(JSON.stringify(value), "utf8") > maxBytes) {
    return `must be at most ${Math.round(maxBytes / 1024)} KB`;
  }
  if (depthOf(value) > MAX_DEPTH) {
    return `must not nest deeper than ${MAX_DEPTH} levels`;
  }
  return null;
};
