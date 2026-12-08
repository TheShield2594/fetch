import { useId } from "react";
import { ChevronDown, SlidersHorizontal, X } from "lucide-react";
import type { ListItemWithMeta, MediaType } from "../api";
import { DotSpinner } from "./DotSpinner";
import { SegmentedControl, type SegmentedOption } from "./SegmentedControl";
import { SelectField } from "./SelectField";
import { MICRO_LABEL } from "./typography";

/*
 * Narrowing one list by what its titles are (#1267): films or shows, a genre,
 * a span of years, a TMDB score. Built from the metadata the list view has
 * already loaded, so filtering asks the server nothing, and kept in the view:
 * it changes how the list is looked at, never what is saved on it.
 */

export type ListTypeFilter = "all" | MediaType;

export type ListFilterState = {
  type: ListTypeFilter;
  /** Match any of these. */
  genres: readonly string[];
  /** As typed; a bound applies once it is a four-digit year. */
  yearFrom: string;
  yearTo: string;
  /** "" for any score, else the lowest TMDB score shown. */
  minRating: string;
  /** Against the profile's watched titles (#1269), which the view loads only once this is set. */
  watched: ListWatchedFilter;
};

export type ListWatchedFilter = "all" | "watched" | "unwatched";

export const NO_LIST_FILTERS: ListFilterState = {
  type: "all",
  genres: [],
  yearFrom: "",
  yearTo: "",
  minRating: "",
  watched: "all",
};

const parseYear = (value: string): number | null => (/^\d{4}$/.test(value.trim()) ? Number(value.trim()) : null);

const hasYearBound = (filters: ListFilterState) => parseYear(filters.yearFrom) !== null || parseYear(filters.yearTo) !== null;

/** Filters that read a title's metadata row; a title still waiting on one passes only when none is set. */
const hasMetadataFilter = (filters: ListFilterState) =>
  filters.genres.length > 0 || hasYearBound(filters) || filters.minRating !== "";

/** How many filters are narrowing the list: the type, the genres, the years, the score and watched count one each. */
export function countActiveFilters(filters: ListFilterState): number {
  return (
    Number(filters.type !== "all") +
    Number(filters.genres.length > 0) +
    Number(hasYearBound(filters)) +
    Number(filters.minRating !== "") +
    Number(filters.watched !== "all")
  );
}

/**
 * True when `item` passes every filter set (they AND together; genres match
 * any). `watchedIds` is every film and show the profile has watched, a show
 * once any of its episodes is (`/watch/titles`); null while it isn't known,
 * which leaves the watched filter unapplied.
 */
export function matchesListFilters(
  item: ListItemWithMeta,
  filters: ListFilterState,
  watchedIds: ReadonlySet<string> | null = null
): boolean {
  if (filters.type !== "all" && item.type !== filters.type) return false;
  if (filters.watched !== "all" && watchedIds && watchedIds.has(item.imdbId) !== (filters.watched === "watched")) {
    return false;
  }
  if (!hasMetadataFilter(filters)) return true;
  const meta = item.metadata;
  if (!meta) return false;
  if (filters.genres.length > 0 && !filters.genres.some((genre) => meta.genres.includes(genre))) return false;
  const from = parseYear(filters.yearFrom);
  const to = parseYear(filters.yearTo);
  if ((from !== null || to !== null) && meta.year == null) return false;
  if (from !== null && meta.year! < from) return false;
  if (to !== null && meta.year! > to) return false;
  if (filters.minRating !== "" && (meta.rating == null || meta.rating < Number(filters.minRating))) return false;
  return true;
}

/** Every genre the loaded titles carry, for the panel's chips. */
export function genresOf(items: readonly ListItemWithMeta[]): string[] {
  const genres = new Set<string>();
  for (const item of items) for (const genre of item.metadata?.genres ?? []) genres.add(genre);
  return [...genres].sort((a, b) => a.localeCompare(b));
}

const TYPE_OPTIONS: SegmentedOption<ListTypeFilter>[] = [
  { value: "all", label: "All" },
  { value: "movie", label: "Films" },
  { value: "series", label: "Shows" },
];

const WATCHED_OPTIONS: SegmentedOption<ListWatchedFilter>[] = [
  { value: "all", label: "All" },
  { value: "watched", label: "Watched" },
  { value: "unwatched", label: "Unwatched" },
];

const RATING_OPTIONS = [
  { value: "", label: "Any rating" },
  { value: "8", label: "8 and up" },
  { value: "7", label: "7 and up" },
  { value: "6", label: "6 and up" },
  { value: "5", label: "5 and up" },
];

/** The button beside the list's search box that opens the panel, with the active count on it. */
export function ListFiltersButton({
  count,
  open,
  onToggle,
  controls,
}: {
  count: number;
  open: boolean;
  onToggle: () => void;
  /** The panel's id. */
  controls: string;
}) {
  return (
    // The word is hidden below `sm`, as on Search, so the name comes from
    // `aria-label`, which also carries the count. One chevron, turned when
    // open, rather than Search's pair: an icon two pages share moves into the
    // cold-start icons chunk, and ChevronUp would have tipped it over budget.
    <button
      type="button"
      onClick={onToggle}
      aria-expanded={open}
      aria-controls={controls}
      aria-label={count > 0 ? `Filters (${count} active)` : "Filters"}
      className={`flex h-9 flex-none items-center gap-1.5 rounded-full border px-3 text-sm font-medium transition-[color,background-color,border-color] duration-base ${
        count > 0
          ? "border-accent-500/50 bg-accent-500/10 text-accent-text"
          : "border-[var(--border-strong)] text-[var(--text-dim)] hover:text-[var(--text)]"
      }`}
    >
      <SlidersHorizontal aria-hidden="true" className="h-3.5 w-3.5" />
      <span className="hidden sm:inline">Filters</span>
      {count > 0 && (
        <span aria-hidden="true" className="flex h-5 w-5 items-center justify-center rounded-full bg-accent-500 text-2xs font-bold text-accent-on">
          {count}
        </span>
      )}
      <ChevronDown aria-hidden="true" className={`h-3.5 w-3.5 transition-transform duration-base ${open ? "rotate-180" : ""}`} />
    </button>
  );
}

const yearInputClass =
  "w-full min-w-0 rounded-full px-1.5 py-2 text-center text-sm placeholder:text-[var(--text-mute)] field-control";
const yearInputStyle = { borderWidth: 1, borderStyle: "solid", borderColor: "var(--border-field)", background: "var(--bg-0)", color: "var(--text)" } as const;

export function ListFiltersPanel({
  id,
  filters,
  onChange,
  onClear,
  genres,
  watchedLoading = false,
}: {
  id: string;
  filters: ListFilterState;
  onChange: (next: Partial<ListFilterState>) => void;
  onClear: () => void;
  /** The genres to offer, from the loaded titles. */
  genres: readonly string[];
  /** The watched titles are on their way: a spinner beside that control. */
  watchedLoading?: boolean;
}) {
  const ratingId = useId();
  const active = countActiveFilters(filters) > 0;
  const toggleGenre = (genre: string) =>
    onChange({
      genres: filters.genres.includes(genre) ? filters.genres.filter((g) => g !== genre) : [...filters.genres, genre],
    });

  return (
    <div
      id={id}
      className="mb-4 flex flex-col gap-3 rounded-2xl p-3"
      style={{ borderWidth: 1, borderStyle: "solid", borderColor: "var(--border)", background: "var(--surface)" }}
    >
      <div className="flex flex-wrap items-end gap-3">
        <div className="flex flex-col gap-1">
          <span className={MICRO_LABEL} style={{ color: "var(--text-mute)" }}>Type</span>
          <SegmentedControl label="Filter by type" options={TYPE_OPTIONS} value={filters.type} onChange={(type) => onChange({ type })} className="w-56" />
        </div>
        <div className="flex w-40 flex-col gap-1">
          <span className={MICRO_LABEL} style={{ color: "var(--text-mute)" }}>Year</span>
          <div className="flex gap-1.5">
            <input
              type="number"
              inputMode="numeric"
              placeholder="From"
              aria-label="Earliest year"
              min="1900"
              max="2100"
              value={filters.yearFrom}
              onChange={(e) => onChange({ yearFrom: e.target.value })}
              className={yearInputClass}
              style={yearInputStyle}
            />
            <input
              type="number"
              inputMode="numeric"
              placeholder="To"
              aria-label="Latest year"
              min="1900"
              max="2100"
              value={filters.yearTo}
              onChange={(e) => onChange({ yearTo: e.target.value })}
              className={yearInputClass}
              style={yearInputStyle}
            />
          </div>
        </div>
        <div className="flex w-36 flex-col gap-1">
          <label htmlFor={ratingId} className={MICRO_LABEL} style={{ color: "var(--text-mute)" }}>TMDB rating</label>
          <SelectField
            id={ratingId}
            value={filters.minRating}
            onChange={(e) => onChange({ minRating: e.target.value })}
            className="w-full rounded-full px-3 py-2 text-sm"
            style={{ color: "var(--text-dim)" }}
          >
            {RATING_OPTIONS.map((option) => (
              <option key={option.value} value={option.value}>{option.label}</option>
            ))}
          </SelectField>
        </div>
        <div className="flex flex-col gap-1">
          <span className={`flex items-center gap-1.5 ${MICRO_LABEL}`} style={{ color: "var(--text-mute)" }}>
            Watched
            {watchedLoading && (
              <span role="status" aria-label="Loading what you've watched" className="flex">
                <DotSpinner size={12} />
              </span>
            )}
          </span>
          <SegmentedControl
            label="Filter by watched"
            options={WATCHED_OPTIONS}
            value={filters.watched}
            onChange={(watched) => onChange({ watched })}
            className="w-72"
          />
        </div>
        {active && (
          <button
            type="button"
            onClick={onClear}
            className="ml-auto flex items-center gap-1 rounded-full px-3 py-1.5 text-sm text-[var(--text-mute)] transition-colors hover:text-[var(--text)]"
          >
            <X aria-hidden="true" className="h-3 w-3" />
            Clear filters
          </button>
        )}
      </div>
      {genres.length > 0 && (
        <div role="group" aria-label="Genres" className="flex flex-wrap gap-1.5">
          {genres.map((genre) => {
            const on = filters.genres.includes(genre);
            return (
              <button
                key={genre}
                type="button"
                aria-pressed={on}
                onClick={() => toggleGenre(genre)}
                className={`rounded-full border px-2.5 py-1 text-xs font-medium transition-colors ${
                  on
                    ? "border-accent-500/50 bg-accent-500/15 text-accent-text"
                    : "border-[var(--border-strong)] text-[var(--text-dim)] hover:text-[var(--text)]"
                }`}
              >
                {genre}
              </button>
            );
          })}
        </div>
      )}
    </div>
  );
}
