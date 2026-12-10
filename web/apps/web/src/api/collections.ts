/**
 * A profile's Home folders: custom rows on the TV's Home screen ("folder
 * rows"), each a set of folders filled from addon catalogs, TMDB, Trakt or this
 * website's own lists. The API and the stored document still call them
 * collections, as the TV's storage does; only the words on screen changed.
 */

import { request } from "./client";
import type { CatalogList, CatalogMeta, Collection, CollectionSource, CollectionsDocument } from "./types";

/** An addon's manifest as the server read it: what the builder's catalog picker needs. */
export type AddonManifestSummary = {
  id: string;
  name: string;
  /** The addon's base address, with no `/manifest.json`. */
  transportUrl: string;
  catalogs: { type: string; id: string; name: string }[];
};

/** A person, studio, film collection or keyword on TMDB, as the builder's search picker lists it. */
export type TmdbEntityKind = "person" | "company" | "collection" | "keyword";
export type TmdbEntity = { id: number; name: string; image: string | null; detail: string | null };
/** A streaming service TMDB lists for the account's region. */
export type RegionWatchProvider = { id: number; name: string; logo: string | null };

export const collectionsApi = {
  /** Find a TMDB person, studio, film collection or keyword by name, for a folder's source. */
  searchTmdbEntities(kind: TmdbEntityKind, q: string, signal?: AbortSignal) {
    return request<{ results: TmdbEntity[] }>(
      `/collections/tmdb-search?${new URLSearchParams({ kind, q })}`,
      { signal }
    );
  },
  /** Every streaming service TMDB lists for the account's region, for a Discover source's provider filters. */
  getRegionWatchProviders(type: "movie" | "tv", signal?: AbortSignal) {
    return request<{ region: string; providers: RegionWatchProvider[] }>(
      `/collections/watch-providers?${new URLSearchParams({ type })}`,
      { signal }
    );
  },
  getCollections() {
    return request<CollectionsDocument>("/collections");
  },
  /**
   * Another profile's Home folders, a kids profile's above all, named in the
   * path rather than switched to, with that profile's own lists for its
   * folders to show.
   */
  getProfileCollections(profileId: string) {
    return request<CollectionsDocument & { lists: CatalogList[] }>(`/profiles/${encodeURIComponent(profileId)}/collections`);
  },
  saveProfileCollections(profileId: string, collections: Collection[], version: number) {
    return request<CollectionsDocument>(`/profiles/${encodeURIComponent(profileId)}/collections`, {
      method: "PUT",
      headers: { "If-Match": `"${version}"` },
      body: JSON.stringify({ collections }),
    });
  },
  // `version` is the one last read, sent as `If-Match`: the server answers 412
  // rather than overwrite a save made on the TV in the meantime, as it does for
  // the TV's own saves.
  saveCollections(collections: Collection[], version: number) {
    return request<CollectionsDocument>("/collections", {
      method: "PUT",
      headers: { "If-Match": `"${version}"` },
      body: JSON.stringify({ collections }),
    });
  },
  // Both go through the server: the site's Content-Security-Policy only lets
  // the browser reach this deployment's own origins, and an addon can be anywhere.
  readAddonManifest(manifestUrl: string) {
    return request<{ manifest: AddonManifestSummary }>("/collections/addon-manifest", {
      method: "POST",
      body: JSON.stringify({ manifestUrl }),
    });
  },
  /** A stream badge pack file's text, fetched by the server; parsed with `@fetch/shared/stream-badges`. */
  readBadgePack(url: string) {
    return request<{ url: string; body: string }>("/collections/badge-pack", {
      method: "POST",
      body: JSON.stringify({ url }),
    });
  },
  /**
   * A Home folders file at a web address, fetched by the server (the page may
   * only reach its own API): its text, for `readHomeFoldersText`.
   */
  readHomeFoldersUrl(url: string) {
    return request<{ url: string; body: string }>("/collections/import-url", {
      method: "POST",
      body: JSON.stringify({ url }),
    });
  },
  previewCollectionSource(source: CollectionSource) {
    return request<{ metas: CatalogMeta[] }>("/collections/preview", {
      method: "POST",
      body: JSON.stringify({ source }),
    });
  },
};
