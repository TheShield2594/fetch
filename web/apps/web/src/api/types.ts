/**
 * Every shape the API answers with, and the shapes it takes.
 *
 * One module rather than one per domain: these are the vocabulary the whole
 * app speaks, several of them appear in more than one domain's calls, and a
 * type has no behaviour to split along. What was worth splitting is the 102
 * methods that used to sit under them in the same file — those are now
 * `api/lists.ts`, `api/watch.ts` and the rest.
 */

import type { ListMemberRole } from "@fetch/shared/contracts";
import type { RATING_LEVELS } from "./ratingLevels";

/**
 * The three response shapes this client validates rather than asserts, defined
 * once in `@fetch/shared` and annotated onto the API's own handlers — see
 * the "web client's boundary" section of `packages/shared/src/api-contracts.ts`
 * for why these three and not the other ~87.
 */
export type { CalendarEntry, SeriesProgress, WatchEvent } from "@fetch/shared/contracts";
export type { ListMember, ListMemberRole, ListMembersResponse } from "@fetch/shared/contracts";

export type MediaType = "movie" | "series";

/*
 * Optional properties in this file are spelled `?: T | undefined`.
 *
 * These types describe what the API sends after parsing, and the parsers set
 * the key either way — `{ poster: undefined }`, not `{}` — so under
 * `exactOptionalPropertyTypes` the annotation has to say that undefined is one
 * of the values, not only that the key may be missing. `SearchResult` below has
 * always said as much in prose: "undefined = not yet fetched".
 */

export type SearchResult = {
  imdbId: string;
  type: MediaType;
  name: string;
  year: number | null;
  poster: string | null;
  description: string | null;
  genres: string[];
  rating: number | null;
  inWatchlist: boolean;
  lists: string[];
  // OMDB ratings — undefined = not yet fetched, null = fetched but unavailable
  imdbRating?: number | null | undefined;
  rtScore?: number | null | undefined;
  mcScore?: number | null | undefined;
  // Detail fields — undefined = not yet fetched
  runtime?: number | null | undefined;
  certification?: string | null | undefined;
  status?: string | null | undefined;
  network?: string | null | undefined;
  releaseDate?: string | null | undefined;
  tmdbId?: number | null | undefined;
  background?: string | null | undefined;
  /** The title's logo art, from the detail bundle (#1115). */
  logo?: string | null | undefined;
  /** A series' next scheduled episode, from the detail bundle (#1115). */
  nextEpisode?: NextEpisode | null | undefined;
};

/** A series' next scheduled episode; `airDate` is `YYYY-MM-DD`. */
export type NextEpisode = { season: number; episode: number; name: string; airDate: string };

export type ListItem = {
  listId: string;
  type: MediaType;
  imdbId: string;
  addedAt: string;
  /** Place in the list's manual order, 0-based; null until the list is arranged. */
  position?: number | null;
};

/** One title in a list, as the bulk and reorder endpoints name it. */
export type ListItemRef = { type: MediaType; imdbId: string };

export type ListItemWithMeta = ListItem & {
  // Title captured when the item was added — stands in until the metadata row lands.
  title?: string | null | undefined;
  metadata: { name: string; poster: string | null; year: number | null; genres: string[]; rating: number | null } | null;
};

/**
 * What every list has, whatever its kind. `CatalogList` adds what only one
 * kind has, so code reading a smart list's rules or a custom list's link has
 * to have checked `kind` first.
 */
type CatalogListBase = {
  id: string;
  name: string;
  itemCount: number;
  /**
   * A list another profile in the account shared with this one (#1016): what
   * this profile may do to it. Absent on the profile's own lists, which only
   * `GET /lists` returns; `GET /lists/shared` returns these.
   */
  role?: ListMemberRole;
  /** Whose a shared list is (#1016). Only alongside `role`. */
  owner?: { profileId: string; name: string };
  /** A line or two the user wrote about the list; null or absent when there is none. */
  description?: string | null;
  /** Up to four poster URLs from the top of the list's manual order, for its cover. */
  covers?: string[];
  /** The API path of this list's read-only link while it is shared; null or absent otherwise. */
  sharePath?: string | null;
  /** A Home folder on the TV is filled from this list. Only on the lists index's response (with covers). */
  onTvHome?: boolean;
  /** This list is one of the profile's Stremio catalogs. Only on the lists index's response (with covers). */
  stremioCatalog?: boolean;
  /**
   * How the list is sorted wherever it is read: the list view, the TV row, its
   * Stremio catalog (#1190). Absent from a server older than that.
   */
  sortMode?: ListSortMode;
  /** Numbered 1, 2, 3… in My order (#1268). Absent from a server older than that. */
  ranked?: boolean;
  /**
   * The list's place among the profile's lists (#1005), 0-based; null until
   * arranged. The server already returns lists in this order.
   */
  position?: number | null;
  /** The poster chosen as the list's cover (#1006); null or absent for the automatic 2×2. */
  coverUrl?: string | null;
  /** The background chosen for the list's header (#1006); null or absent for none. */
  backdropUrl?: string | null;
};

/** The profile's watchlist: one per profile. */
export type WatchlistCatalogList = CatalogListBase & {
  kind: "watchlist";
  /**
   * Kept in step with the profile's Trakt watchlist, because Trakt is
   * connected (#1280). Absent from a server older than that.
   */
  traktMirror?: boolean;
};

/** A list the user made, which may be kept in step with a Trakt, MDBList or TMDB list. */
export type CustomCatalogList = CatalogListBase & {
  kind: "custom";
  /** The Trakt, MDBList or TMDB list this one is kept in step with, if any. */
  link?: ListLink | null;
};

/** The profile's collection (what it owns). */
export type CollectionCatalogList = CatalogListBase & { kind: "collection" };

/** A list that fills itself from TMDB Discover with its rules (#1277). */
export type SmartCatalogList = CatalogListBase & {
  kind: "smart";
  /** Its rules; null for a smart list saved without any. */
  rules?: SmartListRules | null;
  /** When its titles were last filled from its rules; null until the first time. */
  rulesResolvedAt?: string | null;
};

/**
 * A list, told apart by `kind` (#1439). The server sends `link: null` on every
 * kind, but only a custom list can be linked, so only that kind reads it.
 */
export type CatalogList = WatchlistCatalogList | CustomCatalogList | CollectionCatalogList | SmartCatalogList;
export type CatalogListKind = CatalogList["kind"];

/** What a list's cover and backdrop can be (`GET /lists/:id/art`): its titles' art, each with the title's name. */
export type ListArtChoices = {
  posters: { url: string; name: string }[];
  backdrops: { url: string; name: string }[];
};

/** A list's sort; "manual" is the order it was arranged in ("My order"). */
export type ListSortMode = "manual" | "added" | "name" | "year" | "rating";

/** What deleting a list takes with it beyond its titles (`GET /lists/:id/uses`). */
export type ListUses = {
  /** The Home folders it fills on the TV, as "Collection › Folder". */
  homeFolders: string[];
  /** Whether it is a row on the TV's Home (every list is, unless hidden there). */
  homeRow: boolean;
  /** Whether it is one of the catalogs this profile's Stremio addon shows. */
  stremioCatalog: boolean;
  /** Whether a read-only link to it is out. */
  shared: boolean;
};

/** `tmdb` (#1279): a public TMDB list, pulled one way and never written to. */
export type ListLinkProvider = "trakt" | "mdblist" | "tmdb";

export type ListLink = {
  provider: ListLinkProvider;
  remoteId: string;
  remoteName: string;
  lastSyncedAt: string | null;
  lastError: string | null;
};

/** One of the profile's own lists on a service, to link a Fetch list to. */
export type ListLinkTarget = { id: string; name: string; itemCount: number | null };

export type ListLinkSyncResult = {
  status: "ok" | "partial" | "missing" | "disconnected";
  addedLocally: number;
  removedLocally: number;
  pushedAdds: number;
  pushedRemovals: number;
  kept: number;
  error: string | null;
};

export type CatalogMeta = {
  id: string;
  type: MediaType;
  name: string;
  poster?: string | undefined;
  year?: number | undefined;
  description?: string | undefined;
};

export type WatchStats = {
  totalMovies: number;
  totalEpisodes: number;
  totalPlays: number;
  playsThisWeek: number;
  /**
   * Minutes of watching over all history — each event's runtime times its
   * plays, summed. Absent from an API older than the field.
   */
  totalRuntimeMinutes?: number | undefined;
};

/** When the profile watches: plays by weekday and by hour, in `timeZone`. */
export type WatchPattern = {
  /** Seven counts, Monday first. */
  weekdays: number[];
  /** Twenty-four counts, midnight first. */
  hours: number[];
  /** The zone the server cut days and hours in: the one asked for, or UTC. */
  timeZone: string;
};

export type DetailedWatchStats = {
  monthly: { month: string; movies: number; episodes: number }[];
  genreDistribution: { genre: string; count: number }[];
  currentStreak: number;
  longestStreak: number;
  topRated: { imdbId: string; name: string; type: string; rating: number | null; poster: string | null }[];
  /**
   * The networks of the shows watched, most episode plays first, at most ten.
   * Absent from an API older than the field.
   */
  topNetworks?: { network: string; shows: number; episodes: number }[] | undefined;
  /**
   * How many watched shows have a known network (`known`) out of all of them
   * (`total`): a network is only filled in once a show's details are fetched.
   */
  networkCoverage?: { known: number; total: number } | undefined;
};

export type YearInReviewStats = {
  year: number;
  totalMovies: number;
  totalEpisodes: number;
  totalRuntimeMinutes: number;
  topGenres: { genre: string; count: number }[];
  topRated: { imdbId: string; name: string | null; type: string; rating: number; poster: string | null }[];
  /**
   * The titles the year was spent on, most plays first — episodes counted
   * under their show. Absent from an API older than the field.
   */
  mostWatched?: { imdbId: string; type: "movie" | "series"; name: string; poster: string | null; plays: number }[] | undefined;
  busiestMonth: number | null;
  busiestMonthCount: number;
};

export type AddonConfig = {
  enabledCatalogs: string[];
};

// Labelled by the API from the shared catalog registry, so the picker can't
// name a catalog differently from the manifest that serves it — or offer one no
// manifest has heard of.
export type AddonCatalogOption = {
  id: string;
  label: string;
  requiresAi: boolean;
};

export type NotificationChannelKind = "ntfy" | "gotify" | "discord" | "webhook" | "apprise";

export type NotificationChannel = {
  id: string;
  kind: NotificationChannelKind;
  name: string;
  /**
   * Masked for display (`https://ntfy.sh/…`): the full URL is write-only,
   * since for a webhook it is the secret. Empty when `urlReadable` is false.
   */
  url: string;
  /** False when the stored URL was encrypted under an API_TOKEN the server no longer has. */
  urlReadable: boolean;
  /** The token itself is write-only — the API never sends it back. */
  hasToken: boolean;
  enabled: boolean;
  /** Also gets the server's own alerts (a job that keeps failing, a TV that can't sync). Admin only. */
  adminAlerts?: boolean | undefined;
  createdAt: string;
};

/**
 * How a "test this target" call failed. Both endpoints are allowed to point at
 * the LAN, so they answer with one of these verdicts rather than a status code
 * or a socket error, which would let a token holder scan the network by
 * reading the replies. `error` carries the wording for the user; the detail is
 * in the server log.
 */
export type OutboundFailure = "blocked" | "misconfigured" | "unreachable" | "rejected" | "failed";

export type TrendingMeta = {
  id: string;
  type: MediaType;
  name: string;
  poster?: string | undefined;
  year?: number | undefined;
  description?: string | undefined;
  genres?: string[] | undefined;
  rating?: number | undefined;
  /** A 16:9 backdrop, where the feed carries one — trending does. */
  background?: string | undefined;
};

/**
 * What a rating can be about. Wider than `MediaType` because a series can be
 * rated as a whole, season by season, or episode by episode — `season` and
 * `episode` ratings carry the numbers that locate them, keyed by the series'
 * IMDb id.
 */
export type RatingType = MediaType | "season" | "episode";

/** Locates a season or episode rating; omitted entirely for movies and series. */
export type RatingTarget = { season?: number | undefined; episode?: number | undefined };

export type UserRating = {
  imdbId: string;
  type: RatingType;
  season?: number | undefined;
  episode?: number | undefined;
  rating: number;
  ratedAt: string;
};

export type UserPreferences = {
  language: string;
  region: string;
  spoilerProtection: boolean;
  /**
   * The streaming services, by `availableProviders` key, Discover gives an
   * "On <service>" rail (#1298): at most three, none until chosen. Absent from
   * an API older than the field.
   */
  streamingProviders?: string[] | undefined;
  /** Every service there is to choose from. Only `GET` answers with it. */
  availableProviders?: { key: string; id: number; name: string }[] | undefined;
};

export type CheckIn = {
  type: "movie" | "episode";
  imdbId: string;
  seriesImdbId?: string | undefined;
  name: string;
  poster?: string | undefined;
  background?: string | undefined;
  season?: number | undefined;
  episode?: number | undefined;
  startedAt: string;
  expiresAt?: string | undefined;
};

export type WatchProvider = {
  id: number;
  name: string;
  logo: string | null;
};

/** The metadata row behind a title, as `/meta/:type/:imdbId` returns it. */
export type ItemMeta = {
  imdbId: string; type: string; name: string; year: number | null; poster: string | null;
  description: string | null; genres: string[]; rating: number | null;
  imdbRating: number | null; rtScore: number | null; mcScore: number | null;
  runtime: number | null; certification: string | null;
  status: string | null; network: string | null; releaseDate: string | null;
  tmdbId: number | null; background: string | null;
  /** Bundle only, and absent from an API that predates them (#1115). */
  logo?: string | null | undefined;
  nextEpisode?: NextEpisode | null | undefined;
};

export type CastMemberInfo = {
  /** TMDB's person id, for `getPerson`; absent from detail cached before it was sent (#1300). */
  id?: number | undefined;
  name: string; character: string; photo: string | null; order: number;
};

/** One title on a person's filmography (#1300). */
export type PersonCredit = {
  imdbId: string;
  type: MediaType;
  name: string;
  year: number | null;
  poster: string | null;
  /** Who they played, when they were in the cast. */
  character: string | null;
  /** "Director", "Writer" or "Creator" (joined when more than one), when they were on the crew. */
  job: string | null;
  /** Whether they were in the cast, character name or not. Missing from an older server. */
  acted?: boolean;
};

/** A person and their filmography, as `GET /person/:tmdbId` returns it (#1300). */
/** One film age rating of a region (#1310), as `GET /search/certifications` lists them. */
export type Certification = { certification: string; meaning: string; order: number };

/**
 * A person whose known-for titles a search fell back to (#1302), as
 * `GET /search/browse` reports them in `matchedPeople`.
 */
export type SearchPerson = { id: number; name: string; photo: string | null };

export type PersonDetail = {
  id: number;
  name: string;
  photo: string | null;
  biography: string | null;
  birthday: string | null;
  deathday: string | null;
  knownForDepartment: string | null;
  /** Newest first, undated last. */
  films: PersonCredit[];
  shows: PersonCredit[];
};

export type SeasonSummary = {
  seasonNumber: number; name: string; episodeCount: number; airYear: number | null; poster: string | null;
};

/** A trailer, as `/meta/:type/:imdbId/videos` lists it; `key` is the YouTube video id. */
export type TitleVideo = { key: string; name: string; site: "YouTube" };

/** One film of a franchise (#1015). */
export type CollectionPart = { imdbId: string; name: string; year: number | null; poster: string | null; releaseDate?: string | null | undefined };
/** The franchise a film is part of, its films in release order (#1015). */
export type TitleCollection = { id: number; name: string; parts: CollectionPart[] };

export type WatchProviders = {
  /** TMDB's watch page for the title in this region (its data comes from JustWatch). */
  link: string | null;
  flatrate: WatchProvider[];
  free: WatchProvider[];
  ads: WatchProvider[];
  /** Optional: an API older than these fields leaves them out. */
  rent?: WatchProvider[] | undefined;
  buy?: WatchProvider[] | undefined;
  /** The ISO 3166-1 region the providers are for. */
  region?: string | null | undefined;
};

/** Everything the detail panel opens with, as `/meta/:type/:imdbId/bundle` returns it. */
export type DetailBundle = {
  meta: ItemMeta;
  cast: CastMemberInfo[];
  director: string | null;
  providers: WatchProviders;
  recommendations: TrendingMeta[];
  /**
   * The API answered before "More like this" was ready, and `recommendations`
   * is empty for that reason rather than because there are none: fetch the rail
   * separately. Absent from an API that predates it, which always waited.
   */
  recommendationsPending?: boolean | undefined;
  /** A film's franchise (#1015); null for one in none, for a series, and from an API that predates it. */
  collection?: TitleCollection | null | undefined;
  /** As `recommendationsPending`, for the franchise. */
  collectionPending?: boolean | undefined;
  seasons: SeasonSummary[];
  /**
   * The specials — TMDB's season 0 — never one of `seasons` (#1308). Null for
   * a show with none, a film, and absent from an API that predates it.
   */
  specials?: { episodeCount: number } | null | undefined;
  dropped: boolean;
};

export type EpisodeInfo = {
  episodeNumber: number;
  name: string;
  airDate: string | null;
  still: string | null;
  runtime: number | null;
  /** Optional: a response cached from before the API sent it has none. */
  overview?: string | null | undefined;
};

export type WatchedEpisode = {
  season: number;
  episode: number;
  /** How many times it has been played. Optional: an older API sends none. */
  plays?: number | undefined;
};

/**
 * One watch row that unticking an episode deleted — everything needed to put
 * it back as it was for the Undo on the toast.
 */
export type RemovedEpisodePlay = {
  /** ISO 8601. */
  watchedAt: string;
  dateUnknown: boolean;
  /** Same-day plays are one row with a count; the count comes back with it. */
  plays: number;
  note: string | null;
};

/** A play removed by unmarking a whole season (#1309): which episode it was a play of, too. */
export type RemovedSeasonPlay = RemovedEpisodePlay & { episode: number };

export type ItemListMembership = {
  listId: string;
  listName: string;
  listKind: string;
  type: string;
  addedAt: string;
  /** A list shared with this profile rather than one of its own (#1016). */
  shared?: boolean;
};

/** A step on the TV's age ladder; see `RATING_LEVELS` in `./ratingLevels`. */
export type RatingLevel = (typeof RATING_LEVELS)[number];

/** A title a kids profile may watch in "approved titles only" mode. */
export type ApprovedTitle = {
  /** Content ids from any addon (`tt…`, `tmdb:…`, `kitsu:…`). */
  ids: string[];
  type: string;
  name: string;
  poster: string | null;
  background: string | null;
};

/**
 * A kids profile's rules, which every paired TV applies. The screen time used
 * today is counted on each TV and isn't part of them.
 */
export type KidsRules = {
  /** Episodes that autoplay in a row; null for no cap. */
  autoplayEpisodeCap: number | null;
  approvedTitlesOnly: boolean;
  /** Minutes per day; null for no limit. */
  dailyMinutes: number | null;
  /** Minutes after midnight; both null for no bedtime. */
  bedtimeStartMinute: number | null;
  bedtimeEndMinute: number | null;
  /** At the limit, stop right away instead of letting the title finish. */
  hardStop: boolean;
  /**
   * The YouTube Kids screen is open to the profile. Off by default; turning
   * "approved titles only" on turns it off. Absent from an older API.
   */
  youTubeKids?: boolean | undefined;
  approvedTitles: ApprovedTitle[];
  /** When they last changed, on the website or a TV. */
  updatedAt: string | null;
};

/** The rule fields the website edits; approved titles are added on a TV. */
export type KidsRulesUpdate = Partial<Omit<KidsRules, "approvedTitles" | "updatedAt">>;

export type ProfileParental = {
  isKidsProfile: boolean;
  /** Null is unrestricted. */
  maxRating: RatingLevel | null;
  allowUnrated: boolean;
  /** Null until a TV or the website sets them; absent from an older API. */
  kidsRules?: KidsRules | null | undefined;
};

/**
 * A profile. Everything past `hasPin` mirrors what the TV keeps per profile;
 * optional because an older API answers without it.
 */
export type Profile = {
  id: string;
  name: string;
  hasPin: boolean;
  avatarColorHex?: string | null | undefined;
  avatarId?: string | null | undefined;
  profileBackgroundId?: string | null | undefined;
  /** The web app's theme, as an id from hooks/useTheme.ts; null until the profile picks one. */
  webTheme?: string | null | undefined;
  usesPrimaryAddons?: boolean | undefined;
  usesPrimaryPlugins?: boolean | undefined;
  parental?: ProfileParental | undefined;
};

/** The appearance, sharing and parental fields a create or update can carry. */
export type ProfileSettingsUpdate = {
  avatarColorHex?: string | null | undefined;
  avatarId?: string | null | undefined;
  webTheme?: string | null | undefined;
  usesPrimaryAddons?: boolean | undefined;
  parental?: (Partial<Omit<ProfileParental, "kidsRules">> & { kidsRules?: KidsRulesUpdate | undefined }) | undefined;
};

/** What deleting a profile takes with it. */
export type ProfileSummary = {
  watchEvents: number;
  lists: number;
  listItems: number;
  playbackProgress: number;
  ratings: number;
  collections: number;
};

/** A TV (or other client) signed in through pairing. */
export type Device = {
  id: string;
  name: string;
  createdAt: string;
  lastSeenAt: string | null;
  /** What the TV reported after its last sync. Absent from an older API. */
  appVersion?: string | null;
  flavor?: string | null;
  lastSyncAt?: string | null;
  lastSyncOk?: boolean | null;
  lastSyncError?: string | null;
  /** Below the server's minimum TV app (#639): it can't sync until it updates. Absent from an older API. */
  appTooOld?: boolean | null;
  /** The profile the TV last said it was using. */
  currentProfile?: { id: string; name: string } | null;
  /** The profiles on the TV, in its order. */
  profiles?: { id: string; name: string; slot: number }[];
};

/**
 * A collection's source, tagged by `provider`, in the TV's own serialized form
 * (`CollectionsDataStore`). Kept loose — fields this version doesn't know are
 * carried through untouched so a collection made on the TV round-trips.
 */
export type CollectionSource = {
  /** `local` is a list kept on one TV; the website carries it but can't add or preview one. */
  provider: "addon" | "tmdb" | "trakt" | "fetch" | "local";
  title?: string | null | undefined;
  // addon
  addonId?: string | undefined;
  /** The addon's address, so a TV without it installed can still load the row. */
  addonUrl?: string | undefined;
  type?: string | undefined;
  catalogId?: string | undefined;
  genre?: string | null | undefined;
  // tmdb
  tmdbSourceType?: TmdbSourceType | undefined;
  tmdbId?: number | null | undefined;
  mediaType?: "MOVIE" | "TV" | undefined;
  sortBy?: string | undefined;
  filters?: TmdbCollectionFilters | null | undefined;
  // trakt
  traktListId?: number | undefined;
  sortHow?: string | undefined;
  // fetch
  listId?: string | undefined;
  [key: string]: unknown;
};

export type TmdbSourceType = "LIST" | "COLLECTION" | "COMPANY" | "NETWORK" | "DISCOVER" | "PERSON" | "DIRECTOR";

/** A smart list's rules (#1274): a TMDB Discover source, as Home folders keep one. */
export type SmartListRules = {
  mediaType: "MOVIE" | "TV";
  sortBy?: string;
  filters?: TmdbCollectionFilters;
};

/** The TV's `TmdbCollectionFilters`; id lists are comma-separated strings, as TMDB takes them. */
export type TmdbCollectionFilters = {
  withGenres?: string | null | undefined;
  withoutGenres?: string | null | undefined;
  releaseDateGte?: string | null | undefined;
  releaseDateLte?: string | null | undefined;
  voteAverageGte?: number | null | undefined;
  voteAverageLte?: number | null | undefined;
  voteCountGte?: number | null | undefined;
  withOriginalLanguage?: string | null | undefined;
  withOriginCountry?: string | null | undefined;
  withKeywords?: string | null | undefined;
  withoutKeywords?: string | null | undefined;
  withCompanies?: string | null | undefined;
  withoutCompanies?: string | null | undefined;
  withNetworks?: string | null | undefined;
  year?: number | null | undefined;
  watchRegion?: string | null | undefined;
  withWatchProviders?: string | null | undefined;
  withoutWatchProviders?: string | null | undefined;
  [key: string]: unknown;
};

export type CollectionFolder = {
  id: string;
  title: string;
  coverImageUrl?: string | null | undefined;
  /** Plays on the folder's tile while it has focus on the TV. */
  focusGifUrl?: string | null | undefined;
  /** The TV treats a missing value as `true`. */
  focusGifEnabled?: boolean | undefined;
  coverEmoji?: string | null | undefined;
  tileShape?: "POSTER" | "LANDSCAPE" | "SQUARE" | undefined;
  hideTitle?: boolean | undefined;
  sources?: CollectionSource[] | undefined;
  heroBackdropUrl?: string | null | undefined;
  heroVideoUrl?: string | null | undefined;
  titleLogoUrl?: string | null | undefined;
  [key: string]: unknown;
};

export type CollectionViewMode = "TABBED_GRID" | "ROWS" | "FOLLOW_LAYOUT";

export type Collection = {
  id: string;
  title: string;
  backdropImageUrl?: string | null | undefined;
  pinToTop?: boolean | undefined;
  viewMode?: CollectionViewMode | undefined;
  showAllTab?: boolean | undefined;
  folders: CollectionFolder[];
  [key: string]: unknown;
};

/** `version` is what a save names in `If-Match`; 0 before the first save. */
export type CollectionsDocument = { collections: Collection[]; updatedAt: string | null; version: number };

export type ScrobbleSession = {
  id: string;
  type: "movie" | "episode";
  imdbId: string;
  seriesImdbId: string | null;
  season: number | null;
  episode: number | null;
  status: "playing" | "paused" | "stopped";
  progress: number;
  startedAt: string;
  updatedAt: string;
  name: string | null;
  poster: string | null;
};

/**
 * A resume point: where a profile stopped part-way through a film or an
 * episode (`GET /playback`). Episodes carry the series id as `imdbId`, the way
 * watch history stores them.
 */
export type PlaybackProgress = {
  id: string;
  type: "movie" | "episode";
  imdbId: string;
  season: number | null;
  episode: number | null;
  /** 0–100. */
  progress: number;
  /** Null when the player only reported a percentage. */
  positionSeconds: number | null;
  durationSeconds: number | null;
  pausedAt: string;
  name: string | null;
  poster: string | null;
  /** The title's landscape backdrop. Optional: an API older than this field leaves it out. */
  background?: string | null | undefined;
};

export type ExportPayload = {
  version: number;
  exportedAt: string;
  profile: { name: string };
  lists: Array<{
    name: string;
    /** Version 2 on. */
    description?: string | null;
    kind: "watchlist" | "custom" | "collection";
    /** `position` is the item's place in the list's manual order (version 2 on); null when never arranged. */
    items: Array<{ type: "movie" | "series"; imdbId: string; addedAt: string; position?: number | null }>;
  }>;
  watchEvents: Array<{
    type: "movie" | "episode";
    imdbId: string;
    seriesImdbId: string | null;
    season: number | null;
    episode: number | null;
    watchedAt: string;
    plays: number;
  }>;
  seriesProgress: Array<{
    seriesImdbId: string;
    lastSeason: number;
    lastEpisode: number;
    lastWatchedAt: string;
  }>;
  ratings: Array<{ imdbId: string; type: string; rating: number; ratedAt: string }>;
  /** Absent from files exported before resume points were. */
  playback?: Array<{
    type: "movie" | "episode";
    imdbId: string;
    season: number | null;
    episode: number | null;
    progress: number;
    positionSeconds: number | null;
    durationSeconds: number | null;
    pausedAt: string;
  }>;
  /** Version 2 on, as are the fields below. */
  tags?: Array<{ name: string; createdAt: string; items: Array<{ type: "movie" | "series" | "episode"; imdbId: string; createdAt: string }> }>;
  droppedShows?: Array<{ imdbId: string; droppedAt: string }>;
  /** The TV's settings document, as the TV writes it; null when the profile had none. */
  tvSettings?: Record<string, unknown> | null;
  homeLayout?: { rows: Array<{ key: string; hidden: boolean; title?: string }> } | null;
};

export type ImportSummary = {
  lists: number;
  listItems: number;
  watchEvents: number;
  seriesProgress: number;
  ratings: number;
  /** Absent when the API predates resume points. */
  playback?: number;
  /** Absent when the API predates version 2 of the export, as are the fields below. */
  tags?: number;
  taggedItems?: number;
  droppedShows?: number;
  /** Whether the file's TV settings were restored: false when the profile already had its own. */
  tvSettings?: boolean;
  /** Whether the file's Home layout was restored: false when the profile already had one. */
  homeLayout?: boolean;
};

/** `GET /export/account`: one export per profile this browser can open. */
export type AccountExportFile = {
  kind: "account";
  version: number;
  exportedAt: string;
  profiles: ExportPayload[];
  /** PIN profiles not unlocked here, so not in the file. */
  skipped: Array<{ name: string }>;
};

/** Why an entry of an account file can't go where it was matched. */
export type AccountImportBlock = "kids_target" | "pin_locked" | "parental_authority" | "unreadable" | "ambiguous";

/** `POST /import/account/preview`: the review step of an account import. */
export type AccountImportPreview = {
  kind: "account" | "profile";
  entries: Array<{
    index: number;
    name: string;
    isKidsProfile: boolean;
    /**
     * The account's profile of the same name; null when one will be created,
     * or when more than one profile could take it (`blocked: "ambiguous"`).
     */
    match: { id: string; name: string } | null;
    blocked: AccountImportBlock | null;
    error?: string;
  }>;
  /** Profiles the file says were left out of it for their PIN. */
  skipped: string[];
  canCreateProfiles: boolean;
  /** The most entries one `POST /import/account` takes; a larger file goes in batches. */
  maxEntriesPerImport?: number;
  profiles: Array<{ id: string; name: string; isKidsProfile: boolean; locked: boolean }>;
};

/** One entry of an account import and where it goes. */
export type AccountImportMapping = {
  entryIndex: number;
  /** A profile of the account, or "new" to create one. */
  targetProfileId: string;
  /**
   * The browser's name for this entry, kept across retries of one review: an
   * entry already imported under it answers with that import instead of
   * going in again.
   */
  importKey?: string;
};

/** `POST /import/account`: one row per entry imported or attempted. */
export type AccountImportResult = {
  status: string;
  profiles: Array<
    | {
        entryIndex: number;
        name: string;
        status: "imported";
        profileId: string;
        profileName: string;
        created: boolean;
        summary: ImportSummary;
        /** Imported by an earlier request with the same `importKey`; this is that import. */
        alreadyImported?: true;
      }
    | { entryIndex: number; name: string; status: "failed"; error: string; code?: string }
  >;
};

export type JobFailure = {
  job: string;
  message: string;
  failedAt: string;
};

/** The last run of a scheduled job, whether or not it failed. */
export type JobRun = {
  job: string;
  status: "ok" | "failed";
  message: string | null;
  durationMs: number | null;
  /** Ran past its own interval, so the tick that followed was dropped. */
  overran: boolean;
  at: string;
  /** Scheduled on this server, so "Run now" can start it. Absent from servers before #1322. */
  runnable?: boolean | undefined;
};

/** `source` says which key is in use: one saved here, or `TMDB_API_KEY`. */
export type TmdbStatus = {
  configured: boolean;
  source: "db" | "env" | null;
};
