import { useEffect, useMemo, useState } from "react";
import { Search } from "lucide-react";
import { DotSpinner } from "../components/DotSpinner";
import { SegmentedControl, type SegmentedOption } from "../components/SegmentedControl";
import { Poster } from "../components/Poster";
import { ListBackdrop } from "../components/ListBackdrop";
import { RankBadge } from "../components/RankBadge";
import { PosterGrid } from "../components/PosterGrid";
import { PAGE_TITLE } from "../components/typography";
import { apiUrl } from "../utils/shareLinks";
import { copySharedHref, rememberSharedCopy } from "../utils/sharedCopy";
import { formatRating, ratingLabel } from "../utils/rating";

type SharedItem = {
  type: "movie" | "series";
  imdbId: string;
  name: string;
  year: number | null;
  poster: string | null;
  /** TMDB's genres and score (#1260); absent from an older API, read as none. */
  genres?: string[];
  rating?: number | null;
  /** For the link out to TMDB (#1259); null or absent sends it to IMDb. */
  tmdbId?: number | null;
};

type SharedList = {
  /** `truncated`: the page carries only the first `items.length` of `itemCount` titles. */
  list: {
    name: string;
    description: string | null;
    itemCount: number;
    truncated?: boolean;
    /** The owner's chosen art (#1006); null or absent when automatic. */
    coverUrl?: string | null;
    backdropUrl?: string | null;
    /** The list's sort, and whether a ranked list numbers it (#1268); absent from an older API. */
    sortMode?: string;
    ranked?: boolean;
  };
  items: SharedItem[];
};

type State = { status: "loading" } | { status: "ready"; data: SharedList } | { status: "missing" } | { status: "failed" };

const plural = (count: number, word: string) => `${count} ${word}${count === 1 ? "" : "s"}`;

/** More titles than this and the page offers a search and a sort (#1262). */
const SEARCH_FROM = 8;

type SharedSort = "list" | "name" | "year" | "rating";

const SORT_OPTIONS: SegmentedOption<SharedSort>[] = [
  { value: "list", label: "List order" },
  { value: "name", label: "Name" },
  { value: "year", label: "Year" },
  { value: "rating", label: "Rating" },
];

const NO_ITEMS: SharedItem[] = [];

/** "List order" is the server's, as received; year and rating newest and highest first, ties kept in it. */
function sortShared(items: readonly SharedItem[], sort: SharedSort): SharedItem[] {
  const sorted = [...items];
  switch (sort) {
    case "name":
      return sorted.sort((a, b) => a.name.localeCompare(b.name));
    case "year":
      return sorted.sort((a, b) => (b.year ?? 0) - (a.year ?? 0));
    case "rating":
      return sorted.sort((a, b) => (b.rating ?? 0) - (a.rating ?? 0));
    default:
      return sorted;
  }
}

const imdbUrl =(imdbId: string) => `https://www.imdb.com/title/${encodeURIComponent(imdbId)}/`;
const tmdbUrl = (item: SharedItem) =>
  item.tmdbId != null ? `https://www.themoviedb.org/${item.type === "movie" ? "movie" : "tv"}/${item.tmdbId}` : null;

/**
 * One title: its poster and name link out (#1259), since this page has no app
 * to open a title in. To TMDB when its id is known, with IMDb a second link
 * under the caption; to IMDb otherwise.
 */
function SharedTitle({ item, rank }: { item: SharedItem; rank?: number | undefined }) {
  const tmdb = tmdbUrl(item);
  return (
    <figure className="min-w-0">
      <a
        href={tmdb ?? imdbUrl(item.imdbId)}
        target="_blank"
        rel="noopener noreferrer"
        aria-label={`${item.name} on ${tmdb ? "TMDB" : "IMDb"}`}
        className="group relative block rounded-lg focus:outline-none focus-visible:ring-2 focus-visible:ring-focus focus-ring-offset"
      >
        <Poster src={item.poster ?? undefined} alt="" className="aspect-[2/3] w-full rounded-lg" />
        {rank !== undefined && (
          <span className="absolute left-2 top-2">
            <RankBadge rank={rank} />
          </span>
        )}
        <span className="mt-1.5 block truncate text-sm font-medium group-hover:underline">{item.name}</span>
      </a>
      <figcaption>
        <p className="text-xs" style={{ color: "var(--text-mute)" }}>
          {[item.type === "movie" ? "Film" : "Series", item.year].filter(Boolean).join(" · ")}
          {/* TMDB's score, labelled as the signed-in cards label it (#1260). */}
          {item.rating != null && item.rating > 0 && (
            <>
              {" · "}
              <span role="img" aria-label={`TMDB: ${ratingLabel(item.rating)}`}>
                <span aria-hidden="true">TMDB {formatRating(item.rating)}</span>
              </span>
            </>
          )}
        </p>
        {item.genres && item.genres.length > 0 && (
          <p className="truncate text-xs" style={{ color: "var(--text-dim)" }}>
            {item.genres.slice(0, 2).join(", ")}
          </p>
        )}
        {tmdb && (
          <a
            href={imdbUrl(item.imdbId)}
            target="_blank"
            rel="noopener noreferrer"
            aria-label={`${item.name} on IMDb`}
            className="text-2xs font-medium underline-offset-2 hover:underline"
            style={{ color: "var(--text-mute)" }}
          >
            IMDb
          </a>
        )}
      </figcaption>
    </figure>
  );
}

/**
 * A shared list, for someone with the link and no account here.
 *
 * Rendered in place of the whole app (see main.tsx), so nothing about it asks
 * who is signed in: no session, no profile, no sidebar. It reads the one public
 * route the link is a key to, and can change nothing.
 */
export function SharedListPage({ listId, shareKey }: { listId: string; shareKey: string }) {
  const [state, setState] = useState<State>({ status: "loading" });

  useEffect(() => {
    const controller = new AbortController();
    void (async () => {
      try {
        // A plain fetch, without the app's client: no cookie and no profile
        // header belong on a request anyone with the link can make.
        const response = await fetch(apiUrl(`/shared/lists/${listId}/${shareKey}`), {
          signal: controller.signal,
          credentials: "omit",
          headers: { Accept: "application/json" },
        });
        if (response.status === 404) return setState({ status: "missing" });
        if (!response.ok) return setState({ status: "failed" });
        setState({ status: "ready", data: (await response.json()) as SharedList });
      } catch {
        if (!controller.signal.aborted) setState({ status: "failed" });
      }
    })();
    return () => controller.abort();
  }, [listId, shareKey]);

  useEffect(() => {
    document.title = state.status === "ready" ? `${state.data.list.name} · Fetch` : "Shared list · Fetch";
  }, [state]);

  // This page's own search and sort (#1262): nothing in the address, nothing asked of the server.
  const [query, setQuery] = useState("");
  const [sort, setSort] = useState<SharedSort>("list");
  const loaded = state.status === "ready" ? state.data.items : NO_ITEMS;
  const shown = useMemo(() => {
    const q = query.trim().toLowerCase();
    return sortShared(q ? loaded.filter((item) => item.name.toLowerCase().includes(q)) : loaded, sort);
  }, [loaded, query, sort]);
  // A ranked list in its owner's order numbers its titles (#1268), as the
  // owner sees it: only in List order and with nothing searched, when the
  // grid is that whole order.
  const ranked =
    state.status === "ready" &&
    state.data.list.ranked === true &&
    state.data.list.sortMode === "manual" &&
    sort === "list" &&
    !query.trim();

  return (
    <main className="mx-auto min-h-dvh w-full max-w-[1400px] px-5 py-8 sm:px-8" style={{ color: "var(--text)" }}>
      {state.status === "loading" && (
        <p className="flex items-center gap-2 text-sm" style={{ color: "var(--text-dim)" }}>
          <DotSpinner size={16} /> Loading the list…
        </p>
      )}

      {state.status === "missing" && (
        <div className="mx-auto max-w-prose py-16 text-center">
          <h1 className={PAGE_TITLE}>This list isn't shared</h1>
          <p className="mt-3 text-sm" style={{ color: "var(--text-dim)" }}>
            The link is out of date, or the list's owner stopped sharing it. Ask them for a new link.
          </p>
        </div>
      )}

      {state.status === "failed" && (
        <div className="mx-auto max-w-prose py-16 text-center">
          <h1 className={PAGE_TITLE}>The list couldn't be loaded</h1>
          <p className="mt-3 text-sm" style={{ color: "var(--text-dim)" }}>Check your connection and reload the page.</p>
        </div>
      )}

      {state.status === "ready" && (
        <>
          {/* Over the backdrop its owner chose, when there is one (#1006). */}
          <header className={`relative isolate mb-6 ${state.data.list.backdropUrl ? "px-3 pt-8" : ""}`}>
            <ListBackdrop src={state.data.list.backdropUrl} />
            <p className="text-xs font-medium" style={{ color: "var(--text-mute)" }}>
              Shared list
            </p>
            <h1 className={`mt-1 ${PAGE_TITLE}`}>{state.data.list.name}</h1>
            <p className="meta-row mt-1" style={{ color: "var(--text-mute)" }}>
              {state.data.list.truncated
                ? `Showing the first ${state.data.items.length.toLocaleString()} of ${state.data.list.itemCount.toLocaleString()} titles`
                : plural(state.data.list.itemCount, "title")}
            </p>
            {state.data.list.description && (
              <p className="mt-2 max-w-prose text-sm" style={{ color: "var(--text-dim)" }}>
                {state.data.list.description}
              </p>
            )}
            {/* A plain link into the signed-in app (#1258): this page asks
                nothing of a session. The note it leaves in this tab carries
                the copy through a sign-in that lands somewhere else. */}
            <a
              href={copySharedHref(listId, shareKey)}
              onClick={(event) => {
                // A plain click stays in this tab; a new tab notes it itself
                // (the sign-in card does), so this one keeps nothing to replay.
                if (event.button === 0 && !event.metaKey && !event.ctrlKey && !event.shiftKey && !event.altKey) {
                  rememberSharedCopy(`${listId}/${shareKey}`);
                }
              }}
              className="btn-primary mt-4 inline-flex"
            >
              Copy to my Fetch
            </a>
          </header>

          {/* Search and sort (#1262), over what was loaded: only for a list
              long enough to need them. */}
          {state.data.items.length > SEARCH_FROM && (
            <div className="mb-4 flex flex-wrap items-center gap-2">
              <div className="relative min-w-0 flex-1 basis-56">
                <Search aria-hidden="true" className="absolute left-3 top-1/2 h-4 w-4 -translate-y-1/2" style={{ color: "var(--text-mute)" }} />
                <input
                  type="search"
                  value={query}
                  onChange={(e) => setQuery(e.target.value)}
                  placeholder="Search this list…"
                  aria-label="Search within list"
                  className="w-full rounded-full border py-2 pl-9 pr-3 text-sm field-control"
                  style={{ borderColor: "var(--border-field)", color: "var(--text)", background: "var(--bg-1)" }}
                />
              </div>
              <SegmentedControl label="Sort by" options={SORT_OPTIONS} value={sort} onChange={setSort} className="w-full sm:w-96" />
            </div>
          )}

          {state.data.items.length === 0 ? (
            <p className="text-sm" style={{ color: "var(--text-dim)" }}>Nothing on this list yet.</p>
          ) : shown.length === 0 ? (
            <p className="py-10 text-center text-sm" style={{ color: "var(--text-dim)" }}>No titles match</p>
          ) : (
            <PosterGrid density="library">
              {shown.map((item, index) => (
                <SharedTitle key={`${item.type}:${item.imdbId}`} item={item} rank={ranked ? index + 1 : undefined} />
              ))}
            </PosterGrid>
          )}

          <footer className="mt-10 text-xs" style={{ color: "var(--text-mute)" }}>
            Shared from Fetch. This page is read-only.
          </footer>
        </>
      )}
    </main>
  );
}
