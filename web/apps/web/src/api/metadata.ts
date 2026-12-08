/**
 * What a title is: the detail bundle behind the panel, where it streams,
 * and the tags the user has put on it.
 */

import { request } from "./client";
import type {
  DetailBundle,
  MediaType,
  TitleCollection,
  TitleVideo,
  WatchProviders,
} from "./types";

export const metadataApi = {
  /**
   * Everything the detail panel opens with, in one request.
   *
   * The panel used to fire six in parallel — meta, cast, providers,
   * recommendations, and for a series seasons and dropped-state. Parallel isn't
   * free on a phone: they queue behind the connection limit, and the panel could
   * only finish filling in when the slowest of the six landed.
   */
  getDetailBundle(type: MediaType, imdbId: string, signal?: AbortSignal) {
    return request<DetailBundle>(`/meta/${type}/${encodeURIComponent(imdbId)}/bundle`, { signal });
  },
  /**
   * Where one title streams, on its own: Discover's lead asks for the slide on
   * show only (#1084), where the panel's whole bundle would be far more than
   * three provider names need.
   */
  getWatchProviders(type: MediaType, imdbId: string, signal?: AbortSignal) {
    return request<{ providers: WatchProviders }>(
      `/meta/${type}/${encodeURIComponent(imdbId)}/providers`, { signal }
    );
  },
  /** A title's YouTube trailers, best first (#1093). */
  getVideos(type: MediaType, imdbId: string, signal?: AbortSignal) {
    return request<{ videos: TitleVideo[] }>(`/meta/${type}/${encodeURIComponent(imdbId)}/videos`, { signal });
  },
  /** A film's franchise (#1015), when the bundle answered without it. */
  getCollectionFor(imdbId: string, signal?: AbortSignal) {
    return request<{ collection: TitleCollection | null }>(`/meta/movie/${encodeURIComponent(imdbId)}/collection`, { signal });
  },
  refreshAllMetadata() {
    return request<{ refreshed: number; processed?: number; total: number }>("/metadata/refresh-all", { method: "POST", timeoutMs: 120000 });
  },
  // Tags
  getItemTags(type: "movie" | "series" | "episode", imdbId: string) {
    return request<{ tags: { id: string; name: string; createdAt: string }[] }>(
      `/tags?type=${type}&imdbId=${encodeURIComponent(imdbId)}`
    );
  },
  assignTag(tagName: string, type: "movie" | "series" | "episode", imdbId: string) {
    return request<{ tag: { id: string; name: string; createdAt: string } }>("/tags/assign", {
      method: "POST",
      body: JSON.stringify({ tagName, type, imdbId }),
    });
  },
  removeTag(tagId: string, type: "movie" | "series" | "episode", imdbId: string) {
    return request<void>("/tags/assign", {
      method: "DELETE",
      body: JSON.stringify({ tagId, type, imdbId }),
    });
  },
  /** Every tag on the profile, with how many titles carry it (#1117). */
  getTags() {
    return request<{ tags: { id: string; name: string; createdAt: string; itemCount: number }[] }>("/tags");
  },
  /** `409` when another of the profile's tags already has the name. */
  renameTag(tagId: string, name: string) {
    return request<{ tag: { id: string; name: string; createdAt: string } }>(`/tags/${tagId}`, {
      method: "PATCH",
      body: JSON.stringify({ name }),
    });
  },
  deleteTag(tagId: string) {
    return request<void>(`/tags/${tagId}`, { method: "DELETE" });
  },
  /** The titles carrying a tag, episodes included. `404` for a tag that isn't the profile's. */
  getTagItems(tagId: string) {
    return request<{ items: { type: "movie" | "series" | "episode"; imdbId: string }[] }>(
      `/tags/${encodeURIComponent(tagId)}/items`
    );
  },
};
