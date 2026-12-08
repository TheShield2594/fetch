/**
 * Finding something to watch: search, what is trending, and recommendations
 * built from what the profile has watched.
 */

import { request } from "./client";
import type {
  Certification,
  MediaType,
  PersonDetail,
  SearchPerson,
  SearchResult,
  TrendingMeta,
} from "./types";

export const discoverApi = {
  search(type: MediaType, query: string, signal?: AbortSignal) {
    return request<SearchResult[]>(`/search?type=${type}&query=${encodeURIComponent(query)}`, { signal, timeoutMs: 15000 });
  },
  /**
   * One page of Search with its filters applied by TMDB. One media type per
   * call; `page` is the `nextPage` the previous call returned.
   */
  browseSearch(
    type: "movie" | "series",
    params: {
      query?: string | undefined;
      genre?: string | undefined;
      yearMin?: string | undefined;
      yearMax?: string | undefined;
      ratingMin?: string | undefined;
      /** A streaming service key; the API applies it only with no `query`. */
      provider?: string | undefined;
      /** ISO 639-1 original language. */
      language?: string | undefined;
      /** Runtime bounds in minutes; the API applies them only with no `query`. */
      runtimeMin?: number | undefined;
      runtimeMax?: number | undefined;
      /** A film age rating, "up to"; the API applies it only to films with no `query`. */
      certification?: string | undefined;
      sort?: string | undefined;
      page?: number | undefined;
    },
    signal?: AbortSignal
  ) {
    const { query, sort, page, ...filters } = params;
    const qs = new URLSearchParams({ type });
    if (query) qs.set("q", query);
    // Every filter goes under its own name, and only when it is set.
    for (const [key, value] of Object.entries(filters)) if (value) qs.set(key, String(value));
    if (sort && sort !== "relevance") qs.set("sort", sort);
    if (page && page > 1) qs.set("page", String(page));
    // `matchedPeople` (#1302) is missing from an older server.
    return request<{ results: SearchResult[]; page: number; nextPage: number | null; matchedPeople?: SearchPerson[] }>(
      `/search/browse?${qs}`,
      { signal, timeoutMs: 20000 }
    );
  },
  /** The film age ratings of the account's region (#1310), least restrictive first. */
  getCertifications(signal?: AbortSignal) {
    return request<{ region: string; certifications: Certification[] }>("/search/certifications", { signal });
  },
  getTrending(type: MediaType, window: "day" | "week" = "week") {
    return request<{ metas: TrendingMeta[] }>(`/trending?type=${type}&window=${window}`);
  },
  /** TMDB's anime catalog — Discover's "Anime" rail. */
  getAnime(type: MediaType = "series") {
    return request<{ metas: TrendingMeta[] }>(`/anime?type=${type}`);
  },
  /** What one streaming service carries in the account's region — Discover's "On <service>" rails. */
  getStreaming(provider: string, type: MediaType) {
    return request<{ metas: TrendingMeta[]; provider: string }>(`/streaming?provider=${encodeURIComponent(provider)}&type=${type}`);
  },
  /** TMDB's "if you liked this" for one title — Discover's "Because you watched". */
  getRecommendationsFor(type: MediaType, imdbId: string, signal?: AbortSignal) {
    return request<{ metas: TrendingMeta[] }>(
      `/recommendations?type=${type}&imdbId=${encodeURIComponent(imdbId)}`,
      { signal }
    );
  },
  /** A person and their filmography, newest first (#1300). `tmdbId` is a cast member's `id`. */
  getPerson(tmdbId: number, signal?: AbortSignal) {
    return request<{ person: PersonDetail }>(`/person/${tmdbId}`, { signal, timeoutMs: 20000 });
  },
};
