/**
 * The Home folders editor's own calls: kept out of the shared `api` object,
 * which every page downloads at a cold start, since only the TV page's Home
 * folders section makes them.
 */

import { request } from "./client";
import type { CatalogList, Collection, CollectionsDocument } from "./types";

export const homeFoldersApi = {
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
};
