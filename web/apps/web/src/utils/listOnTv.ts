/**
 * The pure half of a list's "Show on TV" control: whether a list is on the
 * TV's Home or in Stremio, and the documents that put it there or take it off.
 * The writes go through the same stores as the Home folders editor and the
 * Stremio addon settings, so either page shows what this one did.
 */

import type { Collection, CollectionSource } from "../api";
import { newCollection } from "./collections";

/** The Stremio catalog entry a list is enabled by, as the addon settings write it. */
export const stremioCatalogId = (listId: string): string => `list:${listId}`;

// The TV writes `provider` in lower case, but the server reads it case-blind, so this does too.
const fillsFrom = (source: CollectionSource, listId: string): boolean =>
  String(source.provider).toLowerCase() === "fetch" && source.listId === listId;

/** A folder somewhere on Home is filled from the list. */
export const isListOnHome = (collections: readonly Collection[], listId: string): boolean =>
  collections.some((collection) => collection.folders.some((folder) => (folder.sources ?? []).some((s) => fillsFrom(s, listId))));

/**
 * Home with the list on it: a new folder row named after the list, holding one
 * folder filled from it — what the Home folders editor makes from "New folder
 * row" and "Your list", so it can be rearranged there like any other. Home as
 * it was when the list is already on it, so a second click adds nothing.
 */
export function withListOnHome(collections: Collection[], list: { id: string; name: string }): Collection[] {
  if (isListOnHome(collections, list.id)) return collections;
  const row = newCollection(list.name);
  const source: CollectionSource = { provider: "fetch", listId: list.id, title: list.name };
  return [...collections, { ...row, folders: row.folders.map((folder) => ({ ...folder, title: list.name, sources: [source] })) }];
}

/**
 * Home without the list: its sources come out of every folder. A folder left
 * with nothing goes, and so does a row left with no folders, so the row this
 * control added leaves no empty shell; anything else in a folder or row
 * someone built around the list stays.
 */
export function withoutListOnHome(collections: Collection[], listId: string): Collection[] {
  return collections.flatMap((collection) => {
    let touched = false;
    const folders = collection.folders.flatMap((folder) => {
      const sources = folder.sources ?? [];
      const kept = sources.filter((source) => !fillsFrom(source, listId));
      if (kept.length === sources.length) return [folder];
      touched = true;
      return kept.length > 0 ? [{ ...folder, sources: kept }] : [];
    });
    if (!touched) return [collection];
    return folders.length > 0 ? [{ ...collection, folders }] : [];
  });
}

/** The addon's enabled catalogs with the list's switched on or off, everything else as it was. */
export function withStremioCatalog(enabledCatalogs: readonly string[], listId: string, on: boolean): string[] {
  const id = stremioCatalogId(listId);
  const without = enabledCatalogs.filter((catalog) => catalog !== id);
  return on ? [...without, id] : without;
}
