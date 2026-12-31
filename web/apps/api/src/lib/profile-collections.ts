import type { Prisma } from "@prisma/client";
import { prisma } from "./prisma.js";
import { SECRET_CONTEXT } from "./secret-box.js";
import { DocumentUnreadableError, openDocument, sealDocument } from "./sealed-document.js";

/**
 * A profile's Home folders as stored: encrypted whole (`sealed-document.ts`),
 * since an addon source keeps its addon's address, which can hold a key.
 * Everything that reads or writes `profileCollections.collections` goes
 * through here.
 */

export type StoredCollections = { collections: Prisma.JsonValue; version: number; updatedAt: Date };

type Client = Pick<Prisma.TransactionClient, "profileCollections">;

/** What to write in the `collections` column. */
export const sealCollections = (collections: unknown): Prisma.InputJsonValue =>
  sealDocument(SECRET_CONTEXT.profileCollections, collections);

/** The stored folders, or null when there are none. Throws {@link DocumentUnreadableError}. */
export const getProfileCollections = async (profileId: string, client: Client = prisma): Promise<StoredCollections | null> => {
  const row = await client.profileCollections.findUnique({
    where: { profileId },
    select: { collections: true, version: true, updatedAt: true },
  });
  if (!row) return null;
  const collections = openDocument(SECRET_CONTEXT.profileCollections, row.collections);
  if (collections === undefined) throw new DocumentUnreadableError("These Home folders");
  return { ...row, collections };
};

/**
 * {@link getProfileCollections} for a page that only mentions the folders (a
 * badge, a count): null too when they can't be read, so the rest still loads.
 */
export const peekProfileCollections = async (profileId: string, client: Client = prisma): Promise<StoredCollections | null> => {
  try {
    return await getProfileCollections(profileId, client);
  } catch (error) {
    if (error instanceof DocumentUnreadableError) return null;
    throw error;
  }
};
