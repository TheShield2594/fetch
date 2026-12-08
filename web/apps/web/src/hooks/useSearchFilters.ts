import { TITLE_PARAM } from "../components/media-detail/titlePanel";
import { useCallback, useMemo } from "react";
import { useLocation, useSearchParams } from "react-router";
import { GENRE_OPTIONS } from "../utils/genres";

export type FilterType = "all" | "movie" | "series";
export type SortOption = "relevance" | "rating" | "year_desc" | "year_asc" | "title";

export type SearchFilters = {
  query: string;
  filter: FilterType;
  genre: string;
  yearMin: string;
  yearMax: string;
  ratingMin: string;
  /** A `STREAMING_SERVICES` key; applies only with nothing typed. */
  provider: string;
  /** ISO 639-1 original language, one of `LANGUAGE_CODES`. */
  language: string;
  /** A `LENGTH_OPTIONS` value; applies only with nothing typed. */
  length: string;
  /**
   * A film age rating in the account's region (#1310), read as "up to". Applies
   * only to films with nothing typed; the API checks it against the region.
   */
  certification: string;
  sort: SortOption;
};

const DEFAULTS: SearchFilters = {
  query: "",
  filter: "all",
  genre: "",
  yearMin: "",
  yearMax: "",
  ratingMin: "",
  provider: "",
  language: "",
  length: "",
  certification: "",
  sort: "relevance",
};

const VALID_FILTERS: FilterType[] = ["all", "movie", "series"];
const VALID_SORTS: SortOption[] = ["relevance", "rating", "year_desc", "year_asc", "title"];

export const SORT_LABELS: Record<SortOption, string> = {
  relevance: "Relevance",
  rating: "Highest rated",
  year_desc: "Newest first",
  year_asc: "Oldest first",
  title: "Title A–Z",
};

/**
 * The services Search can filter by, keyed as the API's `STREAMING_PROVIDERS`
 * (web/apps/api/src/tmdb.ts) keys them. A static copy: the list changes about
 * as often as the API's does, and asking for it would cost a request every time
 * the filter panel opens.
 */
export const STREAMING_SERVICES: readonly { key: string; name: string }[] = [
  { key: "netflix", name: "Netflix" },
  { key: "amazon", name: "Amazon Prime Video" },
  { key: "disney", name: "Disney+" },
  { key: "apple", name: "Apple TV+" },
  { key: "hulu", name: "Hulu" },
  { key: "max", name: "Max" },
  { key: "paramount", name: "Paramount+" },
  { key: "peacock", name: "Peacock" },
  { key: "crunchyroll", name: "Crunchyroll" },
];

/** The original languages Search offers, labelled with `Intl.DisplayNames` where it is drawn. */
export const LANGUAGE_CODES: readonly string[] = ["en", "ja", "ko", "fr", "es", "de", "it", "hi", "zh", "pt", "sv", "da", "no"];

/** Runtime bands, in minutes, for the "Length" filter. */
export const LENGTH_OPTIONS: readonly { value: string; label: string; min?: number; max?: number }[] = [
  { value: "under30", label: "Under 30 min", max: 30 },
  { value: "under60", label: "Under 1 hour", max: 60 },
  { value: "60to120", label: "1-2 hours", min: 60, max: 120 },
  { value: "over120", label: "Over 2 hours", min: 120 },
];

/** Shown under a filter TMDB applies only to a browse with nothing typed. */
export const browseOnlyHint = (what: string) => `Clear the search to filter by ${what}`;

/** What "relevance" means with nothing typed: there is no query to be relevant to. */
export const BROWSE_RELEVANCE_LABEL = "Most popular";

// Kept in utils/genres, a module with no imports, rather than here: the Shelf
// needs the list on the cold-start path, and importing it from this hook
// brought the title panel, toasts and more onto the first load with it.
export { GENRE_OPTIONS };

const PARAM_MAP: Record<keyof SearchFilters, string> = {
  query: "q",
  filter: "filter",
  genre: "genre",
  yearMin: "yearMin",
  yearMax: "yearMax",
  ratingMin: "ratingMin",
  provider: "provider",
  language: "language",
  length: "length",
  certification: "cert",
  sort: "sort",
};

function parseParams(params: URLSearchParams): SearchFilters {
  const f = params.get("filter") as FilterType;
  const s = params.get("sort") as SortOption;
  return {
    query: params.get("q") ?? DEFAULTS.query,
    filter: VALID_FILTERS.includes(f) ? f : DEFAULTS.filter,
    // A genre Search can't browse (a link from an older page, a show's
    // "Soap") is dropped rather than sent, where it would only fail (#1101).
    genre: GENRE_OPTIONS.includes(params.get("genre") ?? "") ? params.get("genre")! : DEFAULTS.genre,
    yearMin: numericParam(params.get("yearMin"), DEFAULTS.yearMin),
    yearMax: numericParam(params.get("yearMax"), DEFAULTS.yearMax),
    ratingMin: numericParam(params.get("ratingMin"), DEFAULTS.ratingMin),
    provider: STREAMING_SERVICES.some((p) => p.key === params.get("provider")) ? params.get("provider")! : DEFAULTS.provider,
    language: LANGUAGE_CODES.includes(params.get("language") ?? "") ? params.get("language")! : DEFAULTS.language,
    length: LENGTH_OPTIONS.some((o) => o.value === params.get("length")) ? params.get("length")! : DEFAULTS.length,
    certification: certificationParam(params.get("cert")),
    sort: VALID_SORTS.includes(s) ? s : DEFAULTS.sort,
  };
}

/**
 * An age rating from the URL. Which ones exist depends on the account's region,
 * known only to the API, so this keeps anything shaped like one ("PG-13", "12A",
 * "R18", "18+", Portugal's "M/6" and "Públicos", India's "U/A 7+") and leaves
 * the rest to the API's check.
 */
function certificationParam(raw: string | null): string {
  const value = raw?.trim() ?? "";
  return /^[\p{L}\p{N}_.+\-/ ]{1,24}$/u.test(value) ? value : DEFAULTS.certification;
}

/** Return the string if it parses as a finite number, otherwise fallback. */
function numericParam(raw: string | null, fallback: string): string {
  if (raw == null) return fallback;
  const n = Number(raw);
  return Number.isFinite(n) ? raw : fallback;
}

export function useSearchFilters() {
  const [searchParams, setSearchParams] = useSearchParams();
  // Handed back on every replace below: an open title keeps its history depth
  // in the entry's state, and a replace without it would drop that.
  const locationState: unknown = useLocation().state;

  const filters: SearchFilters = useMemo(() => parseParams(searchParams), [searchParams]);

  const setFilters = useCallback(
    (updates: Partial<SearchFilters>) => {
      setSearchParams((prev) => {
        // Derive base state from prev (not the captured filters closure)
        // so back-to-back calls within the same render cycle don't lose updates.
        const base = parseParams(prev);
        const merged = { ...base, ...updates };

        // Rebuilt from empty so a parameter that was never a filter is dropped
        // — with one exception. An open title lives in `?title=`, and a
        // debounced query landing after a result was clicked used to rebuild
        // the string without it, closing the panel the click had just opened.
        const next = new URLSearchParams();
        const openTitle = prev.get(TITLE_PARAM);
        if (openTitle) next.set(TITLE_PARAM, openTitle);

        for (const [key, paramName] of Object.entries(PARAM_MAP)) {
          const val = merged[key as keyof SearchFilters];
          const def = DEFAULTS[key as keyof SearchFilters];
          if (val && val !== def) {
            next.set(paramName, val);
          } else {
            next.delete(paramName);
          }
        }

        return next;
      }, { replace: true, state: locationState });
    },
    [setSearchParams, locationState]
  );

  const clearFilters = useCallback(() => {
    setSearchParams((prev) => {
      const next = new URLSearchParams(prev);
      // Keep the query, the media type, the sort and an open title: clearing
      // filters narrows nothing further, it does not start over.
      for (const key of [...next.keys()]) {
        if (key !== "q" && key !== "filter" && key !== "sort" && key !== TITLE_PARAM) next.delete(key);
      }
      return next;
    }, { replace: true, state: locationState });
  }, [setSearchParams, locationState]);

  // The sort is not a filter: it orders what is there and narrows nothing, so
  // it neither lights the Filters button nor counts towards its badge.
  const hasActiveFilters = useMemo(() => {
    return (
      filters.genre !== DEFAULTS.genre ||
      filters.yearMin !== DEFAULTS.yearMin ||
      filters.yearMax !== DEFAULTS.yearMax ||
      filters.ratingMin !== DEFAULTS.ratingMin ||
      filters.provider !== DEFAULTS.provider ||
      filters.language !== DEFAULTS.language ||
      filters.length !== DEFAULTS.length ||
      filters.certification !== DEFAULTS.certification
    );
  }, [filters]);

  const activeFilterCount = useMemo(() => {
    let count = 0;
    if (filters.genre) count++;
    if (filters.yearMin || filters.yearMax) count++;
    if (filters.ratingMin) count++;
    if (filters.provider) count++;
    if (filters.language) count++;
    if (filters.length) count++;
    if (filters.certification) count++;
    return count;
  }, [filters]);

  return { filters, setFilters, clearFilters, hasActiveFilters, activeFilterCount };
}
