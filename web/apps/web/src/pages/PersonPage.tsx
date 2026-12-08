import { useCallback, useEffect, useMemo, useState } from "react";
import { Link, useLocation } from "react-router";
import { api, ApiError, type PersonCredit, type PersonDetail, type TrendingMeta } from "../api";
import { useAccount } from "../hooks/useAccount";
import { useLibraryMarks } from "../hooks/useLibraryMarks";
import { useTitlePanel } from "../components/media-detail/titlePanel";
import { DiscoverRail } from "../components/discover/DiscoverRail";
import type { DiscoveryItem } from "../components/discover/DiscoveryCard";
import { EmptyState, EMPTY_STATE_ACTION } from "../components/EmptyState";
import { FetchLoader } from "../components/FetchLoader";
import { PageFrame, PageHeader } from "../components/PageFrame";
import { SectionError } from "../components/SectionError";
import { loadErrorMessage } from "../utils/loadError";
import { NotFoundPage } from "./NotFoundPage";

/** Past about four lines at the page's width, the biography offers Show more. */
const BIO_CLAMP_CHARS = 320;
const BIO_CLAMP_LINES = 4;

/**
 * Whether a biography is clipped to four lines behind Show more. Only one that
 * offers Show more is clipped, so no line is ever hidden with no way to it.
 */
export const isLongBiography = (text: string) =>
  text.length > BIO_CLAMP_CHARS || text.split("\n").filter((line) => line.trim()).length > BIO_CLAMP_LINES;

type State =
  | { status: "loading" }
  | { status: "ready"; person: PersonDetail }
  | { status: "missing" }
  | { status: "no-tmdb" }
  | { status: "error"; message: string };

/** Newest first, undated last — films and shows together, as one career. */
function byYear(credits: PersonCredit[]): PersonCredit[] {
  return credits
    .map((credit, index) => ({ credit, index }))
    .sort((a, b) => {
      const left = a.credit.year;
      const right = b.credit.year;
      if ((left == null) !== (right == null)) return left == null ? 1 : -1;
      return (right ?? 0) - (left ?? 0) || a.index - b.index;
    })
    .map((entry) => entry.credit);
}

/**
 * Acting and directing, apart (#1301). The API gives one entry per title, a
 * cast role's `character`, the crew jobs joined in `job`, and `acted` when it
 * was a cast credit, character name or not. An older server sends no `acted`:
 * then a title with no job counts as a cast credit.
 */
export function splitCredits(person: Pick<PersonDetail, "films" | "shows">): {
  acting: PersonCredit[];
  directing: PersonCredit[];
} {
  const all = byYear([...person.films, ...person.shows]);
  return {
    acting: all.filter((c) => c.acted ?? (c.character !== null || c.job === null)),
    directing: all.filter((c) => c.job?.split(", ").includes("Director") === true),
  };
}

const toMeta = (credit: PersonCredit): TrendingMeta => ({
  id: credit.imdbId,
  type: credit.type,
  name: credit.name,
  poster: credit.poster ?? undefined,
  year: credit.year ?? undefined,
});

function lifeDates(person: PersonDetail): string | null {
  const born = person.birthday?.slice(0, 4);
  const died = person.deathday?.slice(0, 4);
  if (born && died) return `${born}–${died}`;
  if (born) return `Born ${born}`;
  if (died) return `Died ${died}`;
  return null;
}

/**
 * A person and their filmography (#1301), opened from a cast member in the
 * title panel. A routed page, so Back from it returns to the panel it was
 * opened from; a title opened here opens the panel over it.
 */
export function PersonPage() {
  // Read from the path rather than `useParams`, which nothing else in the app
  // uses: it would put router code on the cold start for this one page.
  const raw = /^\/person\/([^/]+)\/?$/.exec(useLocation().pathname)?.[1] ?? "";
  const tmdbId = /^\d{1,10}$/.test(raw) && Number(raw) > 0 ? Number(raw) : null;
  const { isAdmin } = useAccount();
  const { openTitle, current } = useTitlePanel();
  const [attempt, setAttempt] = useState(0);
  // Each answer is filed under the request it answers, so a new id (or a
  // Retry) reads as loading until its own answer lands.
  const requestKey = `${tmdbId}:${attempt}`;
  const [answer, setAnswer] = useState<{ key: string; state: State } | null>(null);
  const state: State = answer?.key === requestKey ? answer.state : { status: "loading" };
  const [bioOpenFor, setBioOpenFor] = useState<number | null>(null);

  useEffect(() => {
    if (tmdbId === null) return;
    const controller = new AbortController();
    const settle = (next: State) => {
      if (!controller.signal.aborted) setAnswer({ key: requestKey, state: next });
    };
    api.getPerson(tmdbId, controller.signal).then(
      ({ person }) => settle({ status: "ready", person }),
      (err: unknown) => {
        if (err instanceof ApiError && err.code === "tmdb_not_configured") settle({ status: "no-tmdb" });
        else if (err instanceof ApiError && (err.status === 404 || err.status === 400)) settle({ status: "missing" });
        else settle({ status: "error", message: loadErrorMessage(err, "this person") });
      }
    );
    return () => controller.abort();
  }, [tmdbId, requestKey]);

  // Named for the person, once there is one, whenever the title panel isn't
  // naming the tab for its title. A microtask, because the panel's provider
  // writes the route's title in the same pass of effects as this one, after it.
  const name = state.status === "ready" ? state.person.name : null;
  const panelOpen = current !== null;
  useEffect(() => {
    if (!name || panelOpen) return;
    let live = true;
    queueMicrotask(() => {
      if (live) document.title = `${name} · Fetch`;
    });
    return () => {
      live = false;
    };
  }, [name, panelOpen]);

  const openMeta = useCallback(
    (item: DiscoveryItem | TrendingMeta) =>
      openTitle({
        imdbId: item.id,
        type: item.type === "series" ? "series" : "movie",
        name: item.name,
        year: item.year ?? null,
        poster: item.poster ?? null,
        description: null,
        genres: [],
        rating: null,
        inWatchlist: false,
        lists: [],
      }),
    [openTitle]
  );
  const { cardState } = useLibraryMarks(openMeta);

  const ready = state.status === "ready" ? state.person : null;
  const credits = useMemo(() => (ready ? splitCredits(ready) : null), [ready]);
  const characters = useMemo(() => {
    const out: Record<string, string> = {};
    for (const c of credits?.acting ?? []) if (c.character) out[c.imdbId] = c.character;
    return out;
  }, [credits]);

  if (tmdbId === null || state.status === "missing") return <NotFoundPage />;

  if (state.status === "loading") {
    return (
      <PageFrame>
        <FetchLoader label="Loading…" className="items-center py-24" />
      </PageFrame>
    );
  }

  if (state.status === "no-tmdb") {
    return (
      <PageFrame>
        <EmptyState
          title="People aren't on yet"
          action={
            isAdmin ? (
              <Link to="/settings?section=tmdb" className={EMPTY_STATE_ACTION}>
                Add a TMDB key in Settings &rarr;
              </Link>
            ) : undefined
          }
        >
          {isAdmin
            ? "Cast and crew come from TMDB, which needs a free key."
            : "Cast and crew come from TMDB, which your server's admin hasn't set up yet."}
        </EmptyState>
      </PageFrame>
    );
  }

  if (state.status === "error") {
    return (
      <PageFrame>
        <SectionError variant="page" message={state.message} onRetry={() => setAttempt((n) => n + 1)} />
      </PageFrame>
    );
  }

  const { person } = state;
  const bioOpen = bioOpenFor === person.id;
  const bioLong = person.biography ? isLongBiography(person.biography) : false;
  const dates = lifeDates(person);
  const summary = [person.knownForDepartment, dates].filter(Boolean).join(" · ");

  return (
    <PageFrame>
      <div className="mb-8 flex flex-col gap-5 sm:flex-row sm:items-start">
        {person.photo ? (
          <img
            src={person.photo}
            alt=""
            className="h-40 w-40 flex-none rounded-full object-cover"
            style={{ boxShadow: "0 0 0 1px var(--border)" }}
          />
        ) : (
          <div
            className="flex h-40 w-40 flex-none items-center justify-center rounded-full"
            style={{ background: "var(--surface-strong)", boxShadow: "0 0 0 1px var(--border)" }}
            aria-hidden="true"
          >
            {/* An initial, not an icon: an icon here would grow the cold start's icon chunk. */}
            <span className="text-title1 font-semibold" style={{ color: "var(--text-mute)" }}>
              {person.name.trim().charAt(0).toUpperCase()}
            </span>
          </div>
        )}
        <div className="min-w-0">
          <PageHeader title={person.name} summary={summary || undefined} className="mb-3" />
          {person.biography && (
            <div className="max-w-prose text-sm" style={{ color: "var(--text-dim)" }}>
              <p className={`whitespace-pre-line ${bioLong && !bioOpen ? "line-clamp-4" : ""}`}>{person.biography}</p>
              {bioLong && (
              <button
                type="button"
                onClick={() => setBioOpenFor(bioOpen ? null : person.id)}
                aria-expanded={bioOpen}
                className="mt-1 text-sm font-medium text-accent-text underline-offset-2 hover:underline focus:outline-none focus-visible:ring-2 focus-visible:ring-focus focus-ring-offset rounded"
              >
                {bioOpen ? "Show less" : "Show more"}
              </button>
              )}
            </div>
          )}
        </div>
      </div>

      <div className="space-y-10">
        {credits && credits.acting.length > 0 && (
          <DiscoverRail
            title="Acting"
            reason={`${credits.acting.length} ${credits.acting.length === 1 ? "title" : "titles"}, newest first`}
            items={credits.acting.map(toMeta)}
            reasons={characters}
            onSelect={openMeta}
            cardState={cardState}
          />
        )}
        {credits && credits.directing.length > 0 && (
          <DiscoverRail
            title="Directing"
            reason={`${credits.directing.length} ${credits.directing.length === 1 ? "title" : "titles"}, newest first`}
            items={credits.directing.map(toMeta)}
            onSelect={openMeta}
            cardState={cardState}
          />
        )}
        {credits && credits.acting.length === 0 && credits.directing.length === 0 && (
          <EmptyState title="No titles yet" size="section">
            TMDB doesn't list any films or shows for {person.name}.
          </EmptyState>
        )}
      </div>
    </PageFrame>
  );
}
