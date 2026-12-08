import { useCallback, useEffect, useState } from "react";
import { api, type DetailBundle, type SearchResult, type TitleCollection, type WatchEvent } from "../../api";
import { getCacheScope } from "../../utils/dataCache";
import { createScopedMemoCache } from "../../utils/scopedMemoCache";

/* ─── Hook: open panel with history + detail loading ───────── */

/** Everything the panel shows about a title, other than the user's watch history. */
export type PanelDetail = {
  cast: DetailBundle["cast"];
  director: string | null;
  providers: DetailBundle["providers"] | null;
  recommendations: DetailBundle["recommendations"];
  /** The rail is still on its way, as opposed to empty. */
  recommendationsPending: boolean;
  /** A film's franchise (#1015), null when it is in none or not yet known. */
  collection: TitleCollection | null;
  /**
   * The bundle answered before the franchise was ready: the section asks for
   * it itself. The API caches it, so a reopen is quick either way.
   */
  collectionPending: boolean;
  seasons: DetailBundle["seasons"];
  /** Season 0, apart from `seasons` (#1308); null when there are none. */
  specials?: { episodeCount: number } | null | undefined;
  dropped: boolean;
};

// Reopening a title you just closed — which is most of what following a
// recommendation and coming back is — should cost nothing. A minute is long
// enough to cover that and short enough that a rating or a dropped-state change
// made elsewhere in the app shows up promptly.
const BUNDLE_CACHE_TTL_MS = 60_000;
// Enough to cover a browsing run through a carousel and back without letting a
// long session hold a bundle — cast, recommendations and all — for every title
// it ever opened.
const BUNDLE_CACHE_LIMIT = 60;
// Scoped, because `DetailBundle.dropped` is per-profile state: a plain map of
// title to bundle let profile B open a title within the TTL of profile A's
// fetch and be shown A's "Dropped" badge, with an Undrop button that then
// wrote to B's data. The scope makes A's entries unreachable from B, and
// drops them, the moment the active profile changes.
const bundleCache = createScopedMemoCache<DetailBundle>({
  limit: BUNDLE_CACHE_LIMIT,
  ttlMs: BUNDLE_CACHE_TTL_MS,
});

// The id leads so that invalidating a title is a prefix match over both of its
// possible types — see `invalidateDetailBundle`.
const bundleCacheKey = (type: string, imdbId: string) => `${imdbId}:${type}`;

/**
 * How many of a title's plays the panel asks for at a time (#1305). Here
 * rather than beside the paging in `panelHistory.ts` because this hook is in
 * the entry chunk and that module is not.
 */
export const PANEL_HISTORY_PAGE_SIZE = 50;

/** Called after a mutation that changes what the bundle would return. */
export function invalidateDetailBundle(imdbId: string): void {
  // Trailing separator: without it `tt123` would also drop `tt1234`.
  bundleCache.invalidate(`${imdbId}:`);
}

/*
 * What the bundle replaces on the open item whenever it carries the field,
 * null included: a null from the API means "none", which outranks whatever a
 * list row or card guessed. Absent (an older API) keeps the item's own.
 */
const BUNDLE_FIELDS = [
  "imdbRating", "rtScore", "mcScore", "runtime", "certification", "status", "network",
  "releaseDate", "tmdbId", "background", "logo", "nextEpisode",
] as const satisfies readonly (keyof DetailBundle["meta"] & keyof SearchResult)[];

export function useDetailPanel() {
  const [selectedItem, setSelectedItem] = useState<SearchResult | null>(null);
  const [panelHistory, setPanelHistory] = useState<WatchEvent[]>([]);
  const [panelHistoryLoading, setPanelHistoryLoading] = useState(false);
  const [detail, setDetail] = useState<PanelDetail | null>(null);
  const [detailLoading, setDetailLoading] = useState(false);
  // The bundle request failed, as opposed to answering with nothing: the panel
  // says so and offers a Retry, rather than drawing a hero over a page whose
  // missing sections could equally mean "TMDB has no cast for this".
  const [detailFailed, setDetailFailed] = useState(false);
  // Bumped by `retryDetail`, which is what re-runs the effect below for the
  // same title.
  const [attempt, setAttempt] = useState(0);
  const retryDetail = useCallback(() => setAttempt((n) => n + 1), []);

  // Keyed on the identity of the title rather than on the `selectedItem` object.
  // Applying the fetched metadata replaces that object, so depending on it meant
  // every open re-ran this effect and refetched the watch history a second time.
  const imdbId = selectedItem?.imdbId;
  const type = selectedItem?.type;

  useEffect(() => {
    if (!imdbId || !type) {
      setDetail(null);
      setDetailFailed(false);
      setPanelHistory([]);
      return;
    }
    let cancelled = false;
    const controller = new AbortController();

    // The API returns the IMDb ID as the name when TMDB has no title for it, and
    // callers building a SearchResult from a list row use the same fallback — so
    // a name equal to the ID is a placeholder, never a real title to keep.
    const applyBundle = (bundle: DetailBundle) => {
      const meta = bundle.meta;
      setSelectedItem((prev) => {
        if (!prev || prev.imdbId !== imdbId) return prev;
        const hasRealName = !!meta.name && meta.name !== prev.imdbId;
        const next: SearchResult = {
          ...prev,
          name: hasRealName ? meta.name : prev.name,
          year: meta.year ?? prev.year,
          description: meta.description ?? prev.description,
          genres: meta.genres.length > 0 ? meta.genres : prev.genres,
          rating: meta.rating ?? prev.rating,
          poster: meta.poster ?? prev.poster,
        };
        for (const key of BUNDLE_FIELDS) {
          if (meta[key] !== undefined) (next as Record<string, unknown>)[key] = meta[key];
        }
        return next;
      });
      setDetail({
        cast: bundle.cast,
        director: bundle.director,
        providers: bundle.providers,
        recommendations: bundle.recommendations,
        recommendationsPending: bundle.recommendationsPending === true,
        collection: bundle.collection ?? null,
        collectionPending: bundle.collectionPending === true,
        seasons: bundle.seasons,
        specials: bundle.specials ?? null,
        dropped: bundle.dropped,
      });
    };

    // The bundle doesn't wait for "More like this" when the API has to build
    // it from scratch — it is the slowest section by far and the last one on
    // the page. When it was left out, it is fetched here and folded into both
    // the panel and the cached bundle, so reopening the title has the rail.
    const loadPendingRecommendations = async (bundle: DetailBundle, scope: string) => {
      let metas: DetailBundle["recommendations"] = [];
      try {
        metas = (await api.getRecommendationsFor(type, imdbId, controller.signal)).metas;
      } catch {
        // An empty rail renders as no rail, which is what a failure should be.
        // An abort lands here too, and must not cache "none" for the title.
        if (controller.signal.aborted) return;
      }
      bundleCache.setForScope(scope, cacheKey, { ...bundle, recommendations: metas, recommendationsPending: false });
      if (cancelled) return;
      setDetail((prev) => (prev ? { ...prev, recommendations: metas, recommendationsPending: false } : prev));
    };

    const cacheKey = bundleCacheKey(type, imdbId);
    const cached = bundleCache.get(cacheKey);
    setDetailFailed(false);
    if (cached) {
      // Synchronously, in the same commit that opened the panel: no spinner, no
      // empty cast row that fills in a moment later.
      applyBundle(cached);
      setDetailLoading(false);
      // Closed and reopened before the rail arrived.
      if (cached.recommendationsPending) void loadPendingRecommendations(cached, getCacheScope());
    } else {
      setDetail(null);
      setDetailLoading(true);
      // Captured before the await: a profile switch while the request is in
      // flight means this answer belongs to the profile that is no longer
      // active, and must not be cached under the one that is.
      const scope = getCacheScope();
      void (async () => {
        try {
          const bundle = await api.getDetailBundle(type, imdbId, controller.signal);
          bundleCache.setForScope(scope, cacheKey, bundle);
          if (!cancelled) {
            applyBundle(bundle);
            if (bundle.recommendationsPending) void loadPendingRecommendations(bundle, scope);
          }
        } catch {
          // The title it already had stays on screen; the sections the bundle
          // would have filled are replaced by one error with a Retry. An abort
          // is this effect being cleaned up, which is not a failure.
          if (!cancelled) setDetailFailed(true);
        } finally {
          if (!cancelled) setDetailLoading(false);
        }
      })();
    }

    setPanelHistoryLoading(true);
    void (async () => {
      try {
        const history = await api.getWatchHistory(PANEL_HISTORY_PAGE_SIZE, 0, { imdbId, signal: controller.signal });
        if (!cancelled) setPanelHistory(history);
      } catch {
        if (!cancelled) setPanelHistory([]);
      } finally {
        if (!cancelled) setPanelHistoryLoading(false);
      }
    })();

    return () => { cancelled = true; controller.abort(); };
    // `attempt` is read by nothing inside: it is here so a Retry re-runs this.
  }, [imdbId, type, attempt]);

  return {
    selectedItem, setSelectedItem,
    panelHistory, setPanelHistory, panelHistoryLoading,
    detail, detailLoading, detailFailed, retryDetail,
  };
}
