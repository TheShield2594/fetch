import { userMessage } from "../utils/userMessage";
import { type ReactNode, useEffect, useId, useMemo, useState } from "react";
import { ChevronRight, Search, X } from "lucide-react";
import { Link, useInRouterContext } from "react-router";
import { api, type TmdbCollectionFilters } from "../api";
import type { RegionWatchProvider, TmdbEntity, TmdbEntityKind } from "../api/collections";
import { SelectField } from "./SelectField";
import { TMDB_GENRES, TMDB_NETWORKS } from "../utils/collections";
import { languageLabel, regionOptions } from "../utils/locales";
import { inputClass, inputStyle, labelClass, labelStyle, rowStyle } from "./tv/reorder";

/*
 * The TMDB Discover filters, shared by Home folders' Discover source and by
 * smart lists (#1277): genres, year, rating, sort and the "More filters" set.
 * Extracted from the Home folders source builder, which uses it unchanged.
 */

export const ENTITY_NOUN: Record<TmdbEntityKind, string> = { person: "person", company: "studio", collection: "film collection", keyword: "keyword" };

const iconButton = "rounded-lg p-1.5 hover:bg-[var(--surface-strong)] focus:outline-none focus-visible:ring-2 focus-visible:ring-focus";

export function Field({ label, children, className = "" }: { label: string; children: ReactNode; className?: string }) {
  return (
    <label className={`block min-w-0 ${className}`}>
      <span className={labelClass} style={labelStyle}>{label}</span>
      {children}
    </label>
  );
}

// ─── Picking a TMDB person, studio or collection ───

/**
 * Search in place of a typed TMDB id. A listbox of results under a search
 * field; picking one sets both the id and the row's title, which is what the
 * two typed fields used to ask for separately.
 */
export function EntityPicker({
  kind,
  value,
  onPick,
  label,
}: {
  kind: TmdbEntityKind;
  value: { id: number; name: string } | null;
  onPick: (entity: { id: number; name: string } | null) => void;
  /** The search field's name, where more than one picker is on screen. */
  label?: string;
}) {
  const [query, setQuery] = useState("");
  const [results, setResults] = useState<TmdbEntity[]>([]);
  const [searching, setSearching] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const listId = useId();
  const noun = ENTITY_NOUN[kind];

  useEffect(() => {
    const q = query.trim();
    if (q.length < 2) {
      setResults([]);
      setSearching(false);
      return;
    }
    const controller = new AbortController();
    setSearching(true);
    const timer = window.setTimeout(() => {
      api.searchTmdbEntities(kind, q, controller.signal).then(
        ({ results: found }) => { setResults(found); setError(null); setSearching(false); },
        (err: unknown) => {
          if (controller.signal.aborted) return;
          setError(userMessage(err, "Search failed."));
          setSearching(false);
        }
      );
    }, 250);
    return () => { window.clearTimeout(timer); controller.abort(); };
  }, [kind, query]);

  if (value) {
    return (
      <div className="flex items-center gap-2 rounded-xl border px-3 py-2" style={rowStyle}>
        <span className="min-w-0 flex-1 truncate text-sm" style={{ color: "var(--text)" }}>{value.name}</span>
        <button type="button" onClick={() => onPick(null)} className="btn-secondary btn-sm">Change</button>
      </div>
    );
  }

  return (
    <div>
      <div className="relative">
        <Search size={14} className="pointer-events-none absolute left-3 top-1/2 -translate-y-1/2" style={{ color: "var(--text-mute)" }} />
        <input
          value={query}
          onChange={(e) => setQuery(e.target.value)}
          // Enter is for the search, never for the form around it: in the smart
          // list dialog it would save before a result is picked.
          onKeyDown={(e) => {
            if (e.key === "Enter") e.preventDefault();
          }}
          placeholder={`Search for a ${noun}…`}
          aria-label={label ?? `Search TMDB for a ${noun}`}
          aria-controls={listId}
          className={`${inputClass} pl-9`}
          style={inputStyle}
        />
      </div>
      {error && <p role="alert" className="mt-1.5 text-xs text-danger">{error}</p>}
      {searching && results.length === 0 && <p className="mt-1.5 text-xs" style={{ color: "var(--text-mute)" }}>Searching…</p>}
      {!searching && query.trim().length >= 2 && results.length === 0 && !error && (
        <p className="mt-1.5 text-xs" style={{ color: "var(--text-mute)" }}>No {noun} by that name.</p>
      )}
      {results.length > 0 && (
        <ul id={listId} aria-label={`${noun} results`} className="mt-1.5 max-h-56 space-y-0.5 overflow-y-auto">
          {results.map((entity) => (
            <li key={entity.id}>
              <button
                type="button"
                onClick={() => onPick({ id: entity.id, name: entity.name })}
                className="flex w-full items-center gap-2.5 rounded-lg px-2 py-1.5 text-left transition-colors duration-fast hover:bg-[var(--surface-strong)] focus:outline-none focus-visible:ring-2 focus-visible:ring-focus"
              >
                <span className="h-8 w-8 flex-none overflow-hidden rounded-md" style={{ background: "var(--surface-strong)" }}>
                  {entity.image && <img src={entity.image} alt="" loading="lazy" className="h-full w-full object-cover" />}
                </span>
                <span className="min-w-0 flex-1">
                  <span className="block truncate text-sm" style={{ color: "var(--text)" }}>{entity.name}</span>
                  {entity.detail && <span className="block truncate text-2xs" style={{ color: "var(--text-mute)" }}>{entity.detail}</span>}
                </span>
              </button>
            </li>
          ))}
        </ul>
      )}
    </div>
  );
}

// ─── Discover filters ───

/**
 * The Discover filters this page has controls for; the rest (anything newer)
 * are kept as given. `watchRegion` is kept too, and replaced only when the
 * services are changed here.
 */
const EDITED_FILTERS = [
  "withGenres", "withoutGenres", "releaseDateGte", "releaseDateLte", "voteAverageGte", "voteAverageLte",
  "voteCountGte", "withOriginalLanguage", "withOriginCountry", "withCompanies", "withoutCompanies", "withNetworks", "year",
  "withKeywords", "withoutKeywords", "withWatchProviders", "withoutWatchProviders",
] as const satisfies readonly (keyof TmdbCollectionFilters)[];

/** Original languages people build rows from, as ISO 639-1 codes. */
const COMMON_LANGUAGES = ["en", "es", "fr", "de", "it", "pt", "ja", "ko", "zh", "hi", "ta", "te", "ru", "sv", "da", "no", "fi", "nl", "pl", "tr", "th", "id", "ar", "he"];

export const NO_FILTERS: TmdbCollectionFilters = {};

/** TMDB ids from the TV's `"12,34"` (all of) or `"12|34"` (any of). */
const splitIds = (value: string | null | undefined): number[] =>
  (value ?? "").split(/[,|]/).map((id) => Number(id.trim())).filter((id) => Number.isInteger(id) && id > 0);

/** Joined the way the value being replaced was, so an "any of" set on the TV stays one. */
const joinIds = (ids: number[], was: string | null | undefined) => ids.join(was?.includes("|") ? "|" : ",");

/** Watch providers: any of them (`|`), as the TV joins them, unless the value being replaced asked for all. */
const joinAnyOf = (ids: number[], was: string | null | undefined) => ids.join(was?.includes(",") ? "," : "|");

const numberOrNull = (value: unknown) => (typeof value === "number" && Number.isFinite(value) ? value : null);

/** A select's options with the saved value kept, so a value set on the TV shows as itself. */
const withSaved = (options: { value: string; label: string }[], saved: string, label = saved) =>
  saved === "" || options.some((o) => o.value === saved) ? options : [...options, { value: saved, label }];

const chipClass = (on: boolean) =>
  `rounded-full border px-2.5 py-1 text-xs transition-colors duration-fast focus:outline-none focus-visible:ring-2 focus-visible:ring-focus ${on ? "bg-accent-500/15 text-accent-text" : "hover:bg-[var(--surface-strong)]"}`;
const chipStyle = (on: boolean) => ({ borderColor: on ? "rgb(var(--accent-rgb) / 0.4)" : "var(--border)", ...(on ? {} : { color: "var(--text-dim)" }) });

type Picked = { id: number; name: string; logo?: string | null };

/** What is picked, each removable by its own button. */
function PickedChips({ label, value, onChange }: { label: string; value: Picked[]; onChange: (value: Picked[]) => void }) {
  if (value.length === 0) return null;
  return (
    <ul aria-label={label} className="mb-1.5 flex flex-wrap gap-1.5">
      {value.map((item) => (
        <li key={item.id} className="flex items-center gap-1 rounded-full border py-0.5 pl-2.5 pr-1 text-xs" style={{ borderColor: "var(--border)", color: "var(--text)" }}>
          {item.logo && <img src={item.logo} alt="" loading="lazy" className="-ml-1.5 h-4 w-4 rounded-full object-cover" />}
          {item.name}
          <button
            type="button"
            onClick={() => onChange(value.filter((c) => c.id !== item.id))}
            aria-label={`Remove ${item.name} from ${label.toLowerCase()}`}
            className={`${iconButton} p-0.5`}
            style={{ color: "var(--text-mute)" }}
          >
            <X size={12} />
          </button>
        </li>
      ))}
    </ul>
  );
}

/** Studios or keywords picked by search: Discover's "from"/"not from" companies and "with"/"without" keywords. */
function EntityChipsPicker({
  kind,
  label,
  value,
  onChange,
}: {
  kind: "company" | "keyword";
  label: string;
  value: Picked[];
  onChange: (value: Picked[]) => void;
}) {
  return (
    <fieldset className="min-w-0">
      <legend className={labelClass} style={labelStyle}>{label}</legend>
      <PickedChips label={label} value={value} onChange={onChange} />
      {/* Keyed on what is picked, so a pick clears the search for the next one. */}
      <EntityPicker
        key={value.map((c) => c.id).join(",")}
        kind={kind}
        value={null}
        label={`Search for a ${ENTITY_NOUN[kind]}: ${label.toLowerCase()}`}
        onPick={(picked) => {
          if (picked && !value.some((c) => c.id === picked.id)) onChange([...value, picked]);
        }}
      />
    </fieldset>
  );
}

/**
 * Streaming services from the list TMDB has for the account's region: the
 * picked ones as chips with their logos, the rest in a select. `taken` are the
 * other list's picks, left out so one service isn't both wanted and not.
 */
function ProviderPicker({
  label,
  providers,
  value,
  taken,
  onChange,
}: {
  label: string;
  providers: RegionWatchProvider[] | null;
  value: number[];
  taken: number[];
  onChange: (value: number[]) => void;
}) {
  const picked = value.map((id) => providers?.find((p) => p.id === id) ?? { id, name: `Service ${id}`, logo: null });
  return (
    <fieldset className="min-w-0">
      <legend className={labelClass} style={labelStyle}>{label}</legend>
      <PickedChips label={label} value={picked} onChange={(next) => onChange(next.map((p) => p.id))} />
      <SelectField
        value=""
        onChange={(e) => { if (e.target.value) onChange([...value, Number(e.target.value)]); }}
        disabled={!providers}
        aria-label={`Add a service: ${label.toLowerCase()}`}
        className={inputClass}
        style={inputStyle}
        chevronSize={16}
      >
        <option value="">{providers ? "Add a service…" : "Loading services…"}</option>
        {providers?.filter((p) => !value.includes(p.id) && !taken.includes(p.id)).map((p) => (
          <option key={p.id} value={p.id}>{p.name}</option>
        ))}
      </SelectField>
    </fieldset>
  );
}

/**
 * Which region's services the folder asks for. A source saved for another
 * region keeps it until its services are changed here, which uses the
 * account's.
 */
function RegionNote({ region, accountRegion }: { region: string | null | undefined; accountRegion: string | undefined }) {
  const inRouter = useInRouterContext();
  if (!region) return null;
  const settings = inRouter
    ? <Link to="/settings?section=preferences" className="underline underline-offset-2">change in Settings</Link>
    : "change in Settings";
  return (
    <p className="text-xs" style={{ color: "var(--text-mute)" }}>
      {accountRegion && accountRegion !== region
        ? <>Region: {region}, as saved. Changing a service here uses yours, {accountRegion} ({settings}).</>
        : <>Region: {region} ({settings})</>}
    </p>
  );
}

/**
 * What the editor edits: a Discover source's sort and filters. Its media type
 * is the caller's. `filters` are for that type (no networks on films, no genre
 * only the other type has); `draft` keeps everything picked, so a caller that
 * mounts the editor again (another source type and back) can hand it back as
 * `initial` and nothing set for the other media type is lost.
 */
export type DiscoverRules = { sortBy: string; filters: TmdbCollectionFilters; draft?: TmdbCollectionFilters };

const GENRE_IDS = {
  MOVIE: new Set(TMDB_GENRES.MOVIE.map((genre) => genre.id)),
  TV: new Set(TMDB_GENRES.TV.map((genre) => genre.id)),
};

/** Genre ids without the ones only the other media type has; ids neither knows are kept. */
const genresFor = (value: string, mediaType: "MOVIE" | "TV"): string => {
  const other = GENRE_IDS[mediaType === "TV" ? "MOVIE" : "TV"];
  const mine = GENRE_IDS[mediaType];
  const separator = value.includes("|") ? "|" : ",";
  return value
    .split(/[,|]/)
    .map((id) => id.trim())
    .filter((id) => {
      const n = Number(id);
      return id !== "" && (mine.has(n) || !other.has(n));
    })
    .join(separator);
};

/** The draft as a source of `mediaType` takes it: TV-only and film-only filters dropped. */
const filtersFor =(draft: TmdbCollectionFilters, mediaType: "MOVIE" | "TV"): TmdbCollectionFilters => {
  const { withNetworks, withGenres, withoutGenres, ...rest } = draft;
  const genres = withGenres ? genresFor(withGenres, mediaType) : "";
  const notGenres = withoutGenres ? genresFor(withoutGenres, mediaType) : "";
  return {
    ...rest,
    ...(genres ? { withGenres: genres } : {}),
    ...(notGenres ? { withoutGenres: notGenres } : {}),
    ...(mediaType === "TV" && withNetworks ? { withNetworks } : {}),
  };
};

/**
 * The Discover controls. `initial` fills them once (later changes to it are
 * not read); every change after that reaches `onChange` as the whole set,
 * once on mount too. Filters it has no control for, and `watchRegion` until
 * the services are changed here, are handed back as they came.
 */
export function DiscoverFilterEditor({
  mediaType,
  initial,
  onChange,
}: {
  mediaType: "MOVIE" | "TV";
  initial?: { sortBy?: string | null | undefined; filters?: TmdbCollectionFilters | null | undefined } | undefined;
  onChange: (rules: DiscoverRules) => void;
}) {
  const [was] = useState<TmdbCollectionFilters>(() => initial?.filters ?? NO_FILTERS);
  const [genres, setGenres] = useState<number[]>(() => splitIds(was.withGenres));
  const [withoutGenres, setWithoutGenres] = useState<number[]>(() => splitIds(was.withoutGenres));
  const [year, setYear] = useState(was.year ? String(was.year) : "");
  const [minRating, setMinRating] = useState(numberOrNull(was.voteAverageGte)?.toString() ?? "");
  const [maxRating, setMaxRating] = useState(numberOrNull(was.voteAverageLte)?.toString() ?? "");
  const [minVotes, setMinVotes] = useState(numberOrNull(was.voteCountGte)?.toString() ?? "");
  const [releasedFrom, setReleasedFrom] = useState(was.releaseDateGte ?? "");
  const [releasedTo, setReleasedTo] = useState(was.releaseDateLte ?? "");
  const [language, setLanguage] = useState(was.withOriginalLanguage ?? "");
  const [country, setCountry] = useState(was.withOriginCountry ?? "");
  const [companies, setCompanies] = useState(() => splitIds(was.withCompanies).map((id) => ({ id, name: `Studio ${id}` })));
  const [withoutCompanies, setWithoutCompanies] = useState(() => splitIds(was.withoutCompanies).map((id) => ({ id, name: `Studio ${id}` })));
  const [networks, setNetworks] = useState<number[]>(() => splitIds(was.withNetworks));
  const [keywords, setKeywords] = useState<Picked[]>(() => splitIds(was.withKeywords).map((id) => ({ id, name: `Keyword ${id}` })));
  const [withoutKeywords, setWithoutKeywords] = useState<Picked[]>(() => splitIds(was.withoutKeywords).map((id) => ({ id, name: `Keyword ${id}` })));
  const [watchProviders, setWatchProviders] = useState<number[]>(() => splitIds(was.withWatchProviders));
  const [withoutWatchProviders, setWithoutWatchProviders] = useState<number[]>(() => splitIds(was.withoutWatchProviders));
  // Until one is picked or dropped here, a source keeps the region it was saved with.
  const [providersTouched, setProvidersTouched] = useState(false);
  const [providerList, setProviderList] = useState<{ type: "movie" | "tv"; region: string; providers: RegionWatchProvider[] } | null>(null);
  const [providerError, setProviderError] = useState<string | null>(null);
  const [sortBy, setSortBy] = useState(initial?.sortBy ?? "popularity.desc");
  const languageChoices = useMemo(
    () => withSaved(
      COMMON_LANGUAGES.map((code) => ({ value: code, label: languageLabel(code) })).sort((a, b) => a.label.localeCompare(b.label)),
      language,
      languageLabel(language)
    ),
    [language]
  );
  const countryChoices = useMemo(() => withSaved(regionOptions().map((o) => ({ value: o.code, label: o.label })), country), [country]);

  // The services for the account's region, for "Streaming on" and "Not on".
  const providerType = mediaType === "TV" ? "tv" : "movie";
  useEffect(() => {
    const controller = new AbortController();
    api.getRegionWatchProviders(providerType, controller.signal).then(
      ({ region, providers }) => {
        // The body can finish after this effect was cleaned up (the type changed).
        if (controller.signal.aborted) return;
        setProviderList({ type: providerType, region, providers });
        setProviderError(null);
      },
      (err: unknown) => { if (!controller.signal.aborted) setProviderError(userMessage(err, "Could not load the streaming services.")); }
    );
    return () => controller.abort();
  }, [providerType]);
  const providersForType = providerList?.type === providerType ? providerList.providers : null;
  const pickProviders = (set: (ids: number[]) => void) => (ids: number[]) => { setProvidersTouched(true); set(ids); };

  const draft = useMemo((): TmdbCollectionFilters => {
    // What this editor doesn't edit (watchRegion until the services change, anything newer) goes back as it came.
    const kept = Object.fromEntries(Object.entries(was).filter(([key]) => !(EDITED_FILTERS as readonly string[]).includes(key)));
    const votes = /^\d+$/.test(minVotes) ? Number(minVotes) : minRating ? 50 : null;
    return {
      ...kept,
      ...(genres.length ? { withGenres: joinIds(genres, was.withGenres) } : {}),
      ...(withoutGenres.length ? { withoutGenres: joinIds(withoutGenres, was.withoutGenres) } : {}),
      ...(/^\d{4}$/.test(year) ? { year: Number(year) } : {}),
      ...(releasedFrom ? { releaseDateGte: releasedFrom } : {}),
      ...(releasedTo ? { releaseDateLte: releasedTo } : {}),
      ...(minRating ? { voteAverageGte: Number(minRating) } : {}),
      ...(maxRating ? { voteAverageLte: Number(maxRating) } : {}),
      ...(votes !== null ? { voteCountGte: votes } : {}),
      ...(language ? { withOriginalLanguage: language } : {}),
      ...(country ? { withOriginCountry: country } : {}),
      ...(companies.length ? { withCompanies: joinIds(companies.map((c) => c.id), was.withCompanies) } : {}),
      ...(withoutCompanies.length ? { withoutCompanies: joinIds(withoutCompanies.map((c) => c.id), was.withoutCompanies) } : {}),
      ...(networks.length ? { withNetworks: joinIds(networks, was.withNetworks) } : {}),
      ...(keywords.length ? { withKeywords: joinIds(keywords.map((k) => k.id), was.withKeywords) } : {}),
      ...(withoutKeywords.length ? { withoutKeywords: joinIds(withoutKeywords.map((k) => k.id), was.withoutKeywords) } : {}),
      // Any of the services, as the TV joins them; ids only mean something with a region.
      ...(watchProviders.length ? { withWatchProviders: joinAnyOf(watchProviders, was.withWatchProviders) } : {}),
      ...(withoutWatchProviders.length ? { withoutWatchProviders: joinAnyOf(withoutWatchProviders, was.withoutWatchProviders) } : {}),
      ...(providersTouched && providerList && (watchProviders.length || withoutWatchProviders.length) ? { watchRegion: providerList.region } : {}),
    };
  }, [
    was, genres, withoutGenres, year, releasedFrom, releasedTo, minRating, maxRating, minVotes, language, country, companies,
    withoutCompanies, networks, keywords, withoutKeywords, watchProviders, withoutWatchProviders, providersTouched, providerList,
  ]);
  const filters = useMemo(() => filtersFor(draft, mediaType), [draft, mediaType]);

  // Handed up whenever the rules change. `rulesKey` stands for `sortBy` and
  // `filters`, rebuilt whenever anything above changes; a new `onChange` each
  // render is not a change.
  const rulesKey = JSON.stringify([sortBy, filters, draft]);
  useEffect(() => {
    onChange({ sortBy, filters, draft });
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [rulesKey]);

  // Open on a source whose filters are already in there, so nothing set on the TV is out of sight.
  const [moreFiltersSet] = useState(() =>
    (["withoutGenres", "releaseDateGte", "releaseDateLte", "voteAverageLte", "voteCountGte", "withOriginalLanguage", "withOriginCountry", "withCompanies", "withoutCompanies", "withNetworks",
      "withKeywords", "withoutKeywords", "withWatchProviders", "withoutWatchProviders"] as const)
      .some((key) => was[key] !== null && was[key] !== undefined && was[key] !== "")
  );

  return (
    <>
      <fieldset>
        <legend className={labelClass} style={labelStyle}>Genres</legend>
        <p className="mb-1.5 text-xs" style={{ color: "var(--text-mute)" }}>Select a genre once to include it, again to leave it out.</p>
        <div className="flex flex-wrap gap-1.5">
          {TMDB_GENRES[mediaType].map((genre) => {
            const included = genres.includes(genre.id);
            const excluded = withoutGenres.includes(genre.id);
            return (
              <button
                key={genre.id}
                type="button"
                onClick={() => {
                  // Off, then included, then left out, then off again.
                  setGenres((g) => (included ? g.filter((id) => id !== genre.id) : excluded ? g : [...g, genre.id]));
                  setWithoutGenres((g) => (excluded ? g.filter((id) => id !== genre.id) : included ? [...g, genre.id] : g));
                }}
                className={`${chipClass(included)} ${excluded ? "line-through" : ""}`}
                style={excluded ? { borderColor: "var(--border-strong)", color: "var(--text-mute)" } : chipStyle(included)}
              >
                {genre.name}
                {included && <span className="sr-only">, included</span>}
                {excluded && <span className="sr-only">, left out</span>}
              </button>
            );
          })}
        </div>
      </fieldset>
      <div className="grid gap-3 sm:grid-cols-3">
        <Field label="Year">
          <input value={year} onChange={(e) => setYear(e.target.value.replace(/\D/g, "").slice(0, 4))} inputMode="numeric" placeholder="Any" className={inputClass} style={inputStyle} />
        </Field>
        <Field label="Rated at least">
          <SelectField value={minRating} onChange={(e) => setMinRating(e.target.value)} className={inputClass} style={inputStyle} chevronSize={16}>
            <option value="">Any rating</option>
            {withSaved([5, 6, 7, 8].map((r) => ({ value: String(r), label: `${r}+` })), minRating, `${minRating}+`).map((o) => (
              <option key={o.value} value={o.value}>{o.label}</option>
            ))}
          </SelectField>
        </Field>
        <Field label="Sort">
          <SelectField value={sortBy} onChange={(e) => setSortBy(e.target.value)} className={inputClass} style={inputStyle} chevronSize={16}>
            {withSaved(
              [
                { value: "popularity.desc", label: "Most popular" },
                { value: "vote_average.desc", label: "Highest rated" },
                { value: "vote_count.desc", label: "Most voted" },
                { value: mediaType === "TV" ? "first_air_date.desc" : "primary_release_date.desc", label: "Newest" },
              ],
              sortBy
            ).map((o) => <option key={o.value} value={o.value}>{o.label}</option>)}
          </SelectField>
        </Field>
      </div>
      <details className="group" open={moreFiltersSet || undefined}>
        <summary
          className="inline-flex cursor-pointer list-none items-center gap-1.5 rounded text-sm font-medium focus:outline-none focus-visible:ring-2 focus-visible:ring-focus [@media(pointer:coarse)]:min-h-11 [&::-webkit-details-marker]:hidden"
          style={{ color: "var(--text-dim)" }}
        >
          <ChevronRight aria-hidden="true" size={14} className="transition-transform duration-fast group-open:rotate-90" />
          More filters
        </summary>
        <div className="mt-2 space-y-3">
          <div className="grid gap-3 sm:grid-cols-2">
            <Field label="Released from">
              <input type="date" value={releasedFrom} onChange={(e) => setReleasedFrom(e.target.value)} className={inputClass} style={inputStyle} />
            </Field>
            <Field label="Released to">
              <input type="date" value={releasedTo} onChange={(e) => setReleasedTo(e.target.value)} className={inputClass} style={inputStyle} />
            </Field>
            <Field label="Rated at most">
              <SelectField value={maxRating} onChange={(e) => setMaxRating(e.target.value)} className={inputClass} style={inputStyle} chevronSize={16}>
                <option value="">Any rating</option>
                {withSaved([5, 6, 7, 8, 9].map((r) => ({ value: String(r), label: `Up to ${r}` })), maxRating, `Up to ${maxRating}`).map((o) => (
                  <option key={o.value} value={o.value}>{o.label}</option>
                ))}
              </SelectField>
            </Field>
            <Field label="At least this many votes">
              <input
                value={minVotes}
                onChange={(e) => setMinVotes(e.target.value.replace(/\D/g, "").slice(0, 7))}
                inputMode="numeric"
                placeholder={minRating ? "50" : "Any"}
                className={inputClass}
                style={inputStyle}
              />
            </Field>
            <Field label="Original language">
              <SelectField value={language} onChange={(e) => setLanguage(e.target.value)} className={inputClass} style={inputStyle} chevronSize={16}>
                <option value="">Any language</option>
                {languageChoices.map((o) => <option key={o.value} value={o.value}>{o.label}</option>)}
              </SelectField>
            </Field>
            <Field label="Country of origin">
              <SelectField value={country} onChange={(e) => setCountry(e.target.value)} className={inputClass} style={inputStyle} chevronSize={16}>
                <option value="">Any country</option>
                {countryChoices.map((o) => <option key={o.value} value={o.value}>{o.label}</option>)}
              </SelectField>
            </Field>
          </div>
          <div className="grid gap-3 sm:grid-cols-2">
            <EntityChipsPicker kind="company" label="From studios" value={companies} onChange={setCompanies} />
            <EntityChipsPicker kind="company" label="Not from studios" value={withoutCompanies} onChange={setWithoutCompanies} />
            <EntityChipsPicker kind="keyword" label="With keywords" value={keywords} onChange={setKeywords} />
            <EntityChipsPicker kind="keyword" label="Without keywords" value={withoutKeywords} onChange={setWithoutKeywords} />
          </div>
          <div className="space-y-1.5">
            <div className="grid gap-3 sm:grid-cols-2">
              <ProviderPicker
                label="Streaming on"
                providers={providersForType}
                value={watchProviders}
                taken={withoutWatchProviders}
                onChange={pickProviders(setWatchProviders)}
              />
              <ProviderPicker
                label="Not on"
                providers={providersForType}
                value={withoutWatchProviders}
                taken={watchProviders}
                onChange={pickProviders(setWithoutWatchProviders)}
              />
            </div>
            {providerError ? (
              <p role="alert" className="text-xs text-danger">{providerError}</p>
            ) : (
              <RegionNote
                region={
                  providersTouched
                    ? providerList?.region
                    : was.watchRegion ??
                      // The TV resolves saved services without a region as US.
                      (was.withWatchProviders || was.withoutWatchProviders ? "US" : providerList?.region)
                }
                accountRegion={providerList?.region}
              />
            )}
          </div>
          {mediaType === "TV" && (
            <fieldset>
              <legend className={labelClass} style={labelStyle}>Networks</legend>
              <div className="flex flex-wrap gap-1.5">
                {[
                  ...TMDB_NETWORKS,
                  ...networks.filter((id) => !TMDB_NETWORKS.some((n) => n.id === id)).map((id) => ({ id, name: `Network ${id}` })),
                ].map((network) => {
                  const on = networks.includes(network.id);
                  return (
                    <button
                      key={network.id}
                      type="button"
                      aria-pressed={on}
                      onClick={() => setNetworks((n) => (on ? n.filter((id) => id !== network.id) : [...n, network.id]))}
                      className={chipClass(on)}
                      style={chipStyle(on)}
                    >
                      {network.name}
                    </button>
                  );
                })}
              </div>
            </fieldset>
          )}
        </div>
      </details>
    </>
  );
}
