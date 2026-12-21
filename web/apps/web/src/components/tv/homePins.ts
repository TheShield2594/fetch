import {
  readHeroCatalogKeys,
  readPinnedCatalogKeys,
  tvCatalogKey,
  withHeroCatalogKeys,
  withPinnedCatalogKeys,
  type TvSettingsDocument,
} from "@fetch/shared/tv-settings";
import type { HomeRow } from "../../api";

/**
 * The Home layout assistant names rows by their website key (`addon:…`,
 * `collection:…`); the TV settings keep pins and hero catalogs by the TV's
 * catalog key (`<addonId>_<type>_<catalogId>`, `collection_<id>`). These
 * translate between the two for the rows on the page.
 */

/** The page's pinned and hero rows as row keys, pins in pin order. Keys matching no row are left out. */
export function pinsAsRowKeys(rows: HomeRow[], document: TvSettingsDocument): { pinned: string[]; hero: string[] } {
  const rowKeyFor = new Map(rows.flatMap((row) => {
    const tvKey = tvCatalogKey(row);
    return tvKey ? [[tvKey, row.key] as const] : [];
  }));
  const asRowKeys = (keys: string[]) => keys.flatMap((key) => (rowKeyFor.has(key) ? [rowKeyFor.get(key)!] : []));
  return { pinned: asRowKeys(readPinnedCatalogKeys(document)), hero: asRowKeys(readHeroCatalogKeys(document)) };
}

/**
 * `document` with the pins and hero rows a suggestion set (row keys; a list
 * left out is no change). Keys stored for rows not on this page (an addon the
 * website can't read, a row made on the TV) stay, after the ones set.
 */
export function withAssistantPins(
  document: TvSettingsDocument,
  rows: HomeRow[],
  change: { pinned?: string[]; hero?: string[] }
): TvSettingsDocument {
  const onPage = new Set(rows.flatMap((row) => tvCatalogKey(row) ?? []));
  const byRowKey = new Map(rows.map((row) => [row.key, tvCatalogKey(row)]));
  const merge = (set: string[], stored: string[]) => [
    ...set.flatMap((key) => byRowKey.get(key) ?? []),
    ...stored.filter((key) => !onPage.has(key)),
  ];
  let next = document;
  if (change.pinned) next = withPinnedCatalogKeys(next, merge(change.pinned, readPinnedCatalogKeys(document)));
  if (change.hero) next = withHeroCatalogKeys(next, merge(change.hero, readHeroCatalogKeys(document)));
  return next;
}
