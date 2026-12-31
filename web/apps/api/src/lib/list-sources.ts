import type { Prisma } from "@prisma/client";
import { prisma } from "./prisma.js";
import { peekProfileCollections, sealCollections } from "./profile-collections.js";

/**
 * Home-folder sources that name one of this website's lists (`provider:
 * "fetch"`, see lib/collections.ts), kept in step with the list (#997).
 *
 * A source stores the list's name as it was when it was added, because that
 * is what a TV shows as the row's title. Renaming the list later left the old
 * name on the TV, and deleting it left a row that could only say the list was
 * missing. So the name is filled in from the list when the collections are
 * read, and a deleted list's sources go with it.
 */

type Json = Record<string, unknown>;

const isRecord = (value: unknown): value is Json => typeof value === "object" && value !== null && !Array.isArray(value);

const isListSource = (source: unknown): source is Json & { listId: string } =>
  isRecord(source) &&
  typeof source.provider === "string" &&
  source.provider.toLowerCase() === "fetch" &&
  typeof source.listId === "string";

/** Every `sources` array in `collections`, with the collection and folder it is in. */
function* eachFolder(collections: unknown): Generator<{ collection: Json; folder: Json; sources: unknown[] }> {
  if (!Array.isArray(collections)) return;
  for (const collection of collections) {
    if (!isRecord(collection) || !Array.isArray(collection.folders)) continue;
    for (const folder of collection.folders) {
      if (isRecord(folder) && Array.isArray(folder.sources)) yield { collection, folder, sources: folder.sources };
    }
  }
}

/** The website lists the collections name, by id. */
export const listIdsIn = (collections: unknown): Set<string> => {
  const ids = new Set<string>();
  for (const { sources } of eachFolder(collections)) {
    for (const source of sources) if (isListSource(source)) ids.add(source.listId);
  }
  return ids;
};

/** The folders a list is a source in, as "Collection › Folder", for saying so before it is deleted. */
export const foldersUsingList = (collections: unknown, listId: string): string[] => {
  const names: string[] = [];
  for (const { collection, folder, sources } of eachFolder(collections)) {
    if (!sources.some((source) => isListSource(source) && source.listId === listId)) continue;
    const parts = [collection.title, folder.title].filter((part): part is string => typeof part === "string" && part.trim() !== "");
    names.push(parts.join(" › "));
  }
  return names;
};

/**
 * `collections` with each list source's `title` set to its list's name now.
 * The stored field stays, so a TV from before this reads the same shape. A
 * source whose list isn't in `names` (gone, or another profile's) keeps the
 * name it was stored with. Unchanged input is returned as is.
 */
export const withListNames = <T>(collections: T, names: ReadonlyMap<string, string>): T => {
  if (!Array.isArray(collections) || names.size === 0) return collections;
  let changed = false;
  const next = collections.map((collection: unknown) => {
    if (!isRecord(collection) || !Array.isArray(collection.folders)) return collection;
    return {
      ...collection,
      folders: collection.folders.map((folder: unknown) => {
        if (!isRecord(folder) || !Array.isArray(folder.sources)) return folder;
        return {
          ...folder,
          sources: folder.sources.map((source: unknown) => {
            if (!isListSource(source)) return source;
            const name = names.get(source.listId);
            if (name === undefined || source.title === name) return source;
            changed = true;
            return { ...source, title: name };
          }),
        };
      }),
    };
  });
  return (changed ? next : collections) as T;
};

/** `collections` without the sources that name `listId`, and how many there were. */
export const withoutListSources = <T>(collections: T, listId: string): { collections: T; removed: number } => {
  if (!Array.isArray(collections)) return { collections, removed: 0 };
  let removed = 0;
  const next = collections.map((collection: unknown) => {
    if (!isRecord(collection) || !Array.isArray(collection.folders)) return collection;
    return {
      ...collection,
      folders: collection.folders.map((folder: unknown) => {
        if (!isRecord(folder) || !Array.isArray(folder.sources)) return folder;
        const kept = folder.sources.filter((source: unknown) => !(isListSource(source) && source.listId === listId));
        removed += folder.sources.length - kept.length;
        return kept.length === folder.sources.length ? folder : { ...folder, sources: kept };
      }),
    };
  });
  return { collections: (removed > 0 ? next : collections) as T, removed };
};

/** `withListNames`, with the names of the profile's own lists the collections name. */
export const fillListNames = async <T>(profileId: string, collections: T): Promise<T> => {
  const ids = [...listIdsIn(collections)];
  if (ids.length === 0) return collections;
  const lists = await prisma.list.findMany({ where: { id: { in: ids }, profileId }, select: { id: true, name: true } });
  return withListNames(collections, new Map(lists.map((list) => [list.id, list.name])));
};

/**
 * Takes `listId`'s sources out of the profile's stored collections, as the
 * next version, inside the caller's transaction (the list's delete), so the
 * list and the rows built on it go together. The version moves, so a TV or
 * an editor holding the older one merges the removal in on its next save
 * rather than writing the source back blind. Returns how many were removed.
 * Folders the current key can't open are left as they are.
 */
export const removeListSources = async (tx: Prisma.TransactionClient, profileId: string, listId: string): Promise<number> => {
  // Re-read on a lost race: each pass is one conditional write on the version read.
  for (let attempt = 0; attempt < 3; attempt += 1) {
    const row = await peekProfileCollections(profileId, tx);
    if (!row) return 0;
    const { collections, removed } = withoutListSources(row.collections, listId);
    if (removed === 0) return 0;
    const { count } = await tx.profileCollections.updateMany({
      where: { profileId, version: row.version },
      data: { collections: sealCollections(collections), updatedAt: new Date(), version: row.version + 1 },
    });
    if (count === 1) return removed;
  }
  throw new Error("The Home folders kept changing while the list was being deleted");
};
