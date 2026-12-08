import { userMessage } from "../../utils/userMessage";
import { useEffect, useId, useLayoutEffect, useMemo, useRef, useState } from "react";
import { ChevronDown, ChevronRight, MoreHorizontal, Tv } from "lucide-react";
import {
  api,
  type EpisodeInfo,
  markWatchStateStale,
  OfflineWriteQueuedError,
  type RemovedEpisodePlay,
  type RemovedSeasonPlay,
  WATCH_STATE_STALE_EVENT,
  type WatchedEpisode,
} from "../../api";
import type { ShowToastOptions } from "../../hooks/useToast";
import { prefersReducedMotion } from "../../utils/viewTransition";
import { useEscapeKey } from "../../hooks/useEscapeKey";
import { ConfirmReview } from "../ConfirmReview";
import { ProgressRuler } from "../ProgressRuler";
import { StarPicker } from "../StarPicker";
import { KICKER } from "../typography";
import { parseSizedTmdbImage, tmdbImageAtWidth } from "../../poster-widths";
import { localDateFromIsoDate, utcNoonIsoFromIsoDate } from "../../utils/calendarDate";
import { WatchDateModal } from "./WatchDateModal";
import type { WatchLogTarget, WatchWhen } from "./detailPanelUtils";
import type { EpisodeTarget } from "./episodeAddress";

export interface SeasonInfo {
  seasonNumber: number;
  name: string;
  episodeCount: number;
  airYear: number | null;
  poster: string | null;
}

/**
 * The widths TMDB lists for stills that suit a 112px thumbnail: 185 for a 1x
 * screen, 300 for a denser one. Not the poster ladder `buildTmdbSrcSet` offers:
 * that includes w154 and w342, which TMDB publishes for posters and not for
 * stills, and a still that failed to load at one of them would be dropped.
 */
const STILL_WIDTHS = [185, 300] as const;

function stillSrcSet(src: string): string | undefined {
  const image = parseSizedTmdbImage(src);
  if (!image) return undefined;
  return STILL_WIDTHS.map((w) => `${tmdbImageAtWidth(image, w)} ${w}w`).join(", ");
}

/**
 * An episode's still, in a 16:9 frame beside its name.
 *
 * Decorative: the name is on the row, and a still's content is not something
 * the app can describe. A frame with no picture (TMDB has none, or it failed to
 * load) keeps its place so the names in a season stay in one column.
 */
function EpisodeStill({ src, dimmed }: { src: string | null | undefined; dimmed: boolean }) {
  const [failed, setFailed] = useState(false);
  return (
    <div
      className="aspect-video w-24 flex-none overflow-hidden rounded-md sm:w-28"
      style={{ background: "var(--surface-strong)" }}
    >
      {src && !failed && (
        <img
          src={src}
          srcSet={stillSrcSet(src)}
          sizes="112px"
          alt=""
          loading="lazy"
          decoding="async"
          onError={() => setFailed(true)}
          className={`h-full w-full object-cover ${dimmed ? "opacity-60" : ""}`}
        />
      )}
    </div>
  );
}

/**
 * An episode row's overflow (#1307): one item, "Mark this and all previous
 * watched", for catching up on a show without ticking every earlier episode
 * by hand. A disclosure like the panel's More actions, not `role="menu"`: one
 * item promises no arrow-key navigation. Escape and a click elsewhere close it.
 */
function EpisodeMenu({
  episodeName,
  disabled,
  onMarkThrough,
}: {
  episodeName: string;
  disabled: boolean;
  onMarkThrough: () => void;
}) {
  const [open, setOpen] = useState(false);
  const rootRef = useRef<HTMLDivElement>(null);
  const triggerRef = useRef<HTMLButtonElement>(null);
  const panelId = useId();

  useEscapeKey(() => {
    setOpen(false);
    triggerRef.current?.focus();
  }, open);

  useEffect(() => {
    if (!open) return;
    const onPointerDown = (e: MouseEvent) => {
      if (rootRef.current && !rootRef.current.contains(e.target as Node)) setOpen(false);
    };
    document.addEventListener("mousedown", onPointerDown);
    return () => document.removeEventListener("mousedown", onPointerDown);
  }, [open]);

  return (
    <div ref={rootRef} className="relative flex-none">
      <button
        ref={triggerRef}
        type="button"
        onClick={() => setOpen((v) => !v)}
        aria-label={`More for ${episodeName}`}
        aria-expanded={open}
        aria-controls={open ? panelId : undefined}
        className="tap-target flex h-6 w-6 items-center justify-center rounded-full transition-colors hover:bg-[var(--surface-strong)] focus:outline-none focus-visible:ring-2 focus-visible:ring-focus"
        style={{ color: "var(--text-mute)" }}
      >
        <MoreHorizontal aria-hidden="true" className="h-4 w-4" />
      </button>
      {open && (
        <div
          id={panelId}
          role="group"
          aria-label={`More for ${episodeName}`}
          className="absolute right-0 z-30 mt-1 w-64 max-w-[calc(100vw-2.5rem)] overflow-hidden rounded-xl shadow-e2"
          style={{ background: "var(--bg-0)", border: "1px solid var(--border)" }}
        >
          <button
            type="button"
            disabled={disabled}
            onClick={() => {
              setOpen(false);
              triggerRef.current?.focus();
              onMarkThrough();
            }}
            className="block w-full px-3.5 py-3 text-left text-sm font-medium transition-colors hover:bg-[var(--surface)] disabled:opacity-50"
            style={{ color: "var(--text)" }}
          >
            Mark this and all previous watched
          </button>
        </div>
      )}
    </div>
  );
}

const episodeKey = (season: number, episode: number) => `${season}:${episode}`;

/** Shared so `watched ?? EMPTY_WATCHED` is a stable reference across renders. */
const EMPTY_WATCHED: ReadonlySet<string> = new Set<string>();

/** How many times each watched episode has been played, by `episodeKey`. */
function playCountsOf(episodes: WatchedEpisode[]): Record<string, number> {
  const counts: Record<string, number> = {};
  for (const e of episodes) counts[episodeKey(e.season, e.episode)] = e.plays ?? 1;
  return counts;
}

const totalPlays = (removed: RemovedEpisodePlay[]) => removed.reduce((sum, e) => sum + e.plays, 0);

/** Whether an episode's air date has come. One with none is not counted as aired. */
function hasAired(ep: EpisodeInfo, now: number): boolean {
  const day = ep.airDate ? localDateFromIsoDate(ep.airDate.slice(0, 10)) : null;
  return !!day && day.getTime() <= now;
}

/**
 * Whether every episode of a season that has aired is watched.
 *
 * From the season's episode list when it is loaded, which knows what has
 * aired — a season still airing is complete when you are caught up. Without
 * it, from TMDB's episode count, which can only say so once all are watched.
 */
function seasonComplete(
  season: SeasonInfo,
  watched: ReadonlySet<string>,
  episodes: EpisodeInfo[] | undefined,
  now: number
): boolean {
  const isWatched = (n: number) => watched.has(episodeKey(season.seasonNumber, n));
  if (episodes && episodes.length > 0) {
    const counted = episodes.filter((ep) => isWatched(ep.episodeNumber) || hasAired(ep, now));
    return counted.length > 0 && counted.every((ep) => isWatched(ep.episodeNumber));
  }
  if (season.episodeCount <= 0) return false;
  let count = 0;
  for (let n = 1; n <= season.episodeCount; n++) if (isWatched(n)) count++;
  return count >= season.episodeCount;
}

/** Whether a season has begun airing, so finishing the show waits on it. */
function seasonAired(season: SeasonInfo, episodes: EpisodeInfo[] | undefined, now: number): boolean {
  if (episodes && episodes.length > 0) return episodes.some((ep) => hasAired(ep, now));
  return season.airYear != null && season.airYear <= new Date(now).getFullYear();
}

/**
 * What a mark just finished, if anything: "Season 2 complete", or the whole
 * show when every season that has aired is now watched (#1092). Only a season
 * the mark moved from unfinished to finished counts, so nothing is said on
 * load, or for a mark inside a season already complete.
 */
function markMilestone(
  seasons: SeasonInfo[],
  episodesBySeason: Record<number, EpisodeInfo[]>,
  before: ReadonlySet<string>,
  after: ReadonlySet<string>,
  seasonNumber: number,
  showName: string | undefined,
  now = Date.now()
): string | null {
  const season = seasons.find((s) => s.seasonNumber === seasonNumber);
  if (!season) return null;
  const episodes = episodesBySeason[seasonNumber];
  if (seasonComplete(season, before, episodes, now) || !seasonComplete(season, after, episodes, now)) return null;
  const finishedShow = seasons
    .filter((s) => s.seasonNumber === seasonNumber || seasonAired(s, episodesBySeason[s.seasonNumber], now))
    .every((s) => seasonComplete(s, after, episodesBySeason[s.seasonNumber], now));
  return finishedShow && showName ? `You've finished ${showName}` : `Season ${seasonNumber} complete`;
}

export function SeasonsSection({
  imdbId, showName, seasons, specials = null, loading, onError, onToast, onWatched, target,
}: {
  imdbId: string;
  /** For the toast when the last episode is marked: "You've finished <show>". */
  showName?: string | undefined;
  seasons: SeasonInfo[];
  /**
   * The specials (season 0), drawn as a "Specials" row after the last season
   * (#1308). Its episodes tick like any others but it has no count, ruler or
   * season controls, and nothing else here — progress, milestones, the
   * season opened on arrival — ever sees it.
   */
  specials?: { episodeCount: number } | null | undefined;
  loading: boolean;
  onError?: (message: string) => void;
  onToast?: (message: string, type: "success" | "info", options?: ShowToastOptions) => void;
  /** Something was logged here, for a caller showing the history to refresh it. */
  onWatched?: (() => void) | undefined;
  /**
   * The episode the panel was opened at — History's episode rows (#1304). Its
   * season opens in place of the one in progress, and the row is scrolled to
   * and marked. One this show doesn't have is ignored.
   */
  target?: EpisodeTarget | null | undefined;
}) {
  /**
   * The episode or season the watch dialog is open for. Marking one watched
   * asks when, as logging a watch from the panel does: an episode seen years
   * ago ticked off today would otherwise be filed under today.
   */
  const [logTarget, setLogTarget] = useState<Extract<WatchLogTarget, { kind: "episode" | "season" }> | null>(null);
  /*
   * The episodes of this show that have been watched — or `null`, meaning the
   * read has not answered yet.
   *
   * The distinction is in the type rather than in a flag beside it, because an
   * empty set means two very different things before and after the answer
   * lands, and the auto-expand effect below has to tell them apart. A parallel
   * boolean would have needed the failure path to set it *and* to cause a
   * render, which is the bug a ref version of it had: nothing else changes on
   * that path, so the effect never ran again and a show whose history could not
   * be read left every season collapsed.
   */
  const [watched, setWatched] = useState<Set<string> | null>(null);
  /*
   * How many times each watched episode has been played. Unticking one deletes
   * every play, so more than one is asked about first (#987); an episode
   * missing here counts as one.
   */
  const [playCounts, setPlayCounts] = useState<Record<string, number>>({});
  /** The episode whose "remove all its plays?" panel is open. */
  const [confirmingUntick, setConfirmingUntick] = useState<string | null>(null);
  /** The season whose "unmark it all?" panel is open (#1309). */
  const [confirmingSeasonUnmark, setConfirmingSeasonUnmark] = useState<number | null>(null);
  const [expanded, setExpanded] = useState<number | null>(null);
  const [episodesBySeason, setEpisodesBySeason] = useState<Record<number, EpisodeInfo[]>>({});
  const [episodesLoading, setEpisodesLoading] = useState<Record<number, boolean>>({});
  // Seasons whose episode list failed to load: told apart from a season with no
  // episodes, which is what a swallowed error used to read as (#1120).
  const [episodesFailed, setEpisodesFailed] = useState<Record<number, boolean>>({});
  const [pendingEpisode, setPendingEpisode] = useState<Record<string, boolean>>({});
  // Episodes ticked here, this visit: their check draws itself in. One that
  // arrived ticked (or was untouched) just has it.
  const [justMarked, setJustMarked] = useState<ReadonlySet<string>>(EMPTY_WATCHED);
  const markDrawn = (keys: string[], drawn: boolean) =>
    setJustMarked((prev) => {
      const next = new Set(prev);
      for (const key of keys) {
        if (drawn) next.add(key);
        else next.delete(key);
      }
      return next;
    });
  const [pendingSeason, setPendingSeason] = useState<Record<number, boolean>>({});
  // A "Mark this and all previous watched" in progress (#1307): one at a time.
  const [catchingUp, setCatchingUp] = useState(false);
  // A season is rated on its own terms — "season 4 was the weak one" is not the
  // same judgement as a score for the whole show, which is why both are kept.
  const [seasonRatings, setSeasonRatings] = useState<Record<number, number>>({});
  const [episodeRatings, setEpisodeRatings] = useState<Record<string, number>>({});
  const [pendingRating, setPendingRating] = useState<Record<string, boolean>>({});
  // Which synopses are open: revealed, for an episode not yet watched; shown in
  // full rather than clamped, for one that has been.
  const [openSynopsis, setOpenSynopsis] = useState<Record<string, boolean>>({});
  /*
   * Guards every late-arriving response below against a show that has since
   * been swapped underneath it.
   *
   * `useLayoutEffect`, not `useEffect` and not an assignment during render.
   * The original bug was the plain `useEffect`: passive effects run after the
   * paint, in their own task, so a response that resolved between the commit
   * and that task compared itself against the previous show's id. A layout
   * effect runs synchronously inside the commit, and JavaScript is
   * single-threaded — no promise continuation can interleave between the two —
   * so the window is closed.
   *
   * Assigning during render would close it too, and DetailPanel.tsx and
   * ListsPage.tsx do exactly that. The difference is what reads the ref: theirs
   * is read from an event handler, which cannot run until something is
   * committed, so a render React discards costs them nothing. This one is read
   * from a promise continuation, and it gates the `episodesLoading` cleanup
   * below — a ref left holding a discarded render's id strands that flag `true`,
   * and `loadEpisodes` then refuses to retry the season for as long as the
   * panel stays on this title.
   */
  const imdbIdRef = useRef(imdbId);
  useLayoutEffect(() => {
    imdbIdRef.current = imdbId;
  }, [imdbId]);
  /*
   * Whether this section is still on screen. An unticked episode's Undo runs
   * from a toast that outlives the panel, and a restore that lands after the
   * panel has closed has nothing here to put the tick back on.
   */
  const mountedRef = useRef(true);
  useEffect(() => {
    mountedRef.current = true;
    return () => { mountedRef.current = false; };
  }, []);
  /*
   * What the rest of the component reads: the answer, or an empty set while
   * there isn't one. Only the auto-expand effect cares about the difference.
   */
  const watchedSet = watched ?? EMPTY_WATCHED;

  useEffect(() => {
    let cancelled = false;
    setWatched(null);
    setPlayCounts({});
    setConfirmingUntick(null);
    setConfirmingSeasonUnmark(null);
    setExpanded(null);
    setEpisodesBySeason({});
    setEpisodesFailed({});
    setEpisodesLoading({});
    setSeasonRatings({});
    setEpisodeRatings({});
    setOpenSynopsis({});
    setJustMarked(EMPTY_WATCHED);
    api.getWatchedEpisodes(imdbId)
      .then((res) => {
        if (cancelled) return;
        setWatched(new Set(res.episodes.map((e) => episodeKey(e.season, e.episode))));
        setPlayCounts(playCountsOf(res.episodes));
      })
      .catch(() => {
        // Best-effort — but a failed read is still an answer as far as opening
        // a season goes, or a show whose history won't load never opens one.
        // An empty set, not `null`: nothing watched is what we will act on.
        if (!cancelled) setWatched(new Set());
      });
    // Every rating for this show in one request — the series' own, its seasons'
    // and its episodes' — rather than one per row as they come into view.
    api.getTitleRatings(imdbId)
      .then((res) => {
        if (cancelled) return;
        // Not `seasons`/`episodes`: `seasons` is a prop of this component, and
        // shadowing it here reads as the season list rather than its ratings.
        const bySeason: Record<number, number> = {};
        const byEpisode: Record<string, number> = {};
        for (const rating of res.ratings) {
          if (rating.type === "season" && rating.season != null) {
            bySeason[rating.season] = rating.rating;
          } else if (rating.type === "episode" && rating.season != null && rating.episode != null) {
            byEpisode[episodeKey(rating.season, rating.episode)] = rating.rating;
          }
        }
        setSeasonRatings(bySeason);
        setEpisodeRatings(byEpisode);
      })
      .catch(() => { /* best-effort */ });
    return () => { cancelled = true; };
  }, [imdbId]);

  /*
   * Re-read the watched set when watch state has changed somewhere else.
   *
   * Two causes. A queued write turned out to have been refused: the ticks put
   * on optimistically for an offline write live in this component's own state,
   * so dropping the API cache does nothing for them — a write the user was told
   * was saved would keep reading as saved until the panel was closed and
   * reopened. Or the panel around this logged, checked out or deleted a watch
   * through its own controls, which change these ticks just as much (#986).
   * Either way this asks the server what is actually true.
   *
   * Only the watched set, not the whole load above: that one also collapses
   * every open season and clears the ratings, which would be a strange thing to
   * do to someone who is mid-scroll through season four.
   */
  useEffect(() => {
    // With a signal of its own, which also keeps the read out of the client's
    // sharing of identical GETs: joined to one already on the wire, issued
    // before the write that raised the event, it would hand back the ticks and
    // play counts from before that write. A newer event replaces an older
    // read, and leaving the show drops whatever is still out.
    let controller: AbortController | null = null;
    const revalidate = () => {
      const requestImdbId = imdbId;
      controller?.abort();
      const current = new AbortController();
      controller = current;
      api.getWatchedEpisodes(requestImdbId, current.signal)
        .then((res) => {
          if (current.signal.aborted || imdbIdRef.current !== requestImdbId) return;
          setWatched(new Set(res.episodes.map((e) => episodeKey(e.season, e.episode))));
          setPlayCounts(playCountsOf(res.episodes));
        })
        .catch(() => {
          // Best-effort, and deliberately not falling back to an empty set the
          // way the initial load does: there we have no answer at all, here we
          // have the last one, and it is closer to the truth than nothing.
        });
    };
    window.addEventListener(WATCH_STATE_STALE_EVENT, revalidate);
    return () => {
      window.removeEventListener(WATCH_STATE_STALE_EVENT, revalidate);
      controller?.abort();
    };
  }, [imdbId]);

  /*
   * How many of each season are watched — from the set fetched for the whole
   * show on mount, not from the episode lists.
   *
   * The distinction is the point: the episode lists arrive one season at a time
   * and only when a season is opened, so counting from them meant a collapsed
   * season could say nothing at all about itself. The watched set is already
   * here, and `season.episodeCount` is the denominator, so every season can
   * carry its own count and its own ruler whether or not it has ever been
   * opened.
   */
  const watchedBySeason = useMemo(() => {
    const counts: Record<number, number> = {};
    for (const key of watchedSet) {
      const season = Number(key.slice(0, key.indexOf(":")));
      if (Number.isFinite(season)) counts[season] = (counts[season] ?? 0) + 1;
    }
    return counts;
  }, [watchedSet]);

  const loadEpisodes = (seasonNumber: number) => {
    if (episodesBySeason[seasonNumber] || episodesLoading[seasonNumber]) return;
    const requestImdbId = imdbId;
    setEpisodesLoading((p) => ({ ...p, [seasonNumber]: true }));
    setEpisodesFailed((p) => ({ ...p, [seasonNumber]: false }));
    api.getSeasonEpisodes(imdbId, seasonNumber)
      .then((res) => {
        if (imdbIdRef.current !== requestImdbId) return;
        setEpisodesBySeason((c) => ({ ...c, [seasonNumber]: res.episodes }));
      })
      .catch(() => {
        if (imdbIdRef.current === requestImdbId) setEpisodesFailed((p) => ({ ...p, [seasonNumber]: true }));
      })
      .finally(() => {
        if (imdbIdRef.current === requestImdbId) setEpisodesLoading((p) => ({ ...p, [seasonNumber]: false }));
      });
  };

  /*
   * Open on the season you are in.
   *
   * Every season used to arrive collapsed, so the panel's most-used surface —
   * the episode you are about to watch — was always one click away behind a
   * disclosure, on a screen you had scrolled to for exactly that. The season in
   * progress is the first that is started and unfinished; failing that, the
   * first that is unstarted (the one you would begin next); failing that, the
   * last, for a show watched to the end.
   *
   * Ref-guarded per title rather than run on every change, so collapsing the
   * season it picked stays collapsed — the next `watched` update must not
   * reopen it under the reader.
   *
   * An episode asked for (#1304) comes first: its season opens without waiting
   * on the watched read, and the season in progress then stands down for this
   * title rather than replacing it. Once per title and target, so collapsing
   * it stays collapsed too. A season this show doesn't have is ignored.
   */
  const autoExpandedRef = useRef<string | null>(null);
  const targetKey = target ? `${imdbId}:${episodeKey(target.season, target.episode)}` : null;
  const targetedRef = useRef<string | null>(null);
  useEffect(() => {
    // The last season is the fallback below, and having one is the same thing
    // as having any seasons at all — so this is the emptiness check.
    const lastSeason = seasons.at(-1);
    if (!lastSeason) return;
    const targeted = target && targetedRef.current !== targetKey && seasons.some((s) => s.seasonNumber === target.season);
    let open: SeasonInfo | undefined;
    if (targeted) {
      targetedRef.current = targetKey;
      open = seasons.find((s) => s.seasonNumber === target.season);
    } else {
      if (autoExpandedRef.current === imdbId) return;
      // Nothing to go on yet: the watched read lands a moment after the seasons
      // do, and choosing before it answers would always pick the first season.
      if (watched === null) return;
      const inProgress = seasons.find((s) => {
        const count = watchedBySeason[s.seasonNumber] ?? 0;
        return count > 0 && count < s.episodeCount;
      });
      const unstarted = seasons.find((s) => (watchedBySeason[s.seasonNumber] ?? 0) === 0);
      open = inProgress ?? unstarted ?? lastSeason;
    }
    if (!open) return;
    autoExpandedRef.current = imdbId;
    setExpanded(open.seasonNumber);
    loadEpisodes(open.seasonNumber);
    // eslint-disable-next-line react-hooks/exhaustive-deps -- loadEpisodes is recreated each render and guards its own duplicate fetches; `targetKey` stands for `target`
  }, [imdbId, seasons, watched, watchedBySeason, targetKey]);

  // The row itself: scrolled to once its season's episodes are on screen, and
  // outlined for a few seconds so the eye finds it.
  const targetRowRef = useRef<HTMLDivElement>(null);
  const [targetFlash, setTargetFlash] = useState(false);
  const scrolledToRef = useRef<string | null>(null);
  const targetEpisodes = target ? episodesBySeason[target.season] : undefined;
  useEffect(() => {
    const row = targetRowRef.current;
    if (!row || !targetKey || scrolledToRef.current === targetKey) return;
    scrolledToRef.current = targetKey;
    row.scrollIntoView?.({ block: "center", behavior: prefersReducedMotion() ? "instant" : "smooth" });
    setTargetFlash(true);
  }, [targetKey, targetEpisodes, expanded]);
  useEffect(() => {
    if (!targetFlash) return;
    const timer = setTimeout(() => setTargetFlash(false), 2500);
    return () => clearTimeout(timer);
  }, [targetFlash]);

  const toggleExpand = (seasonNumber: number) => {
    const next = expanded === seasonNumber ? null : seasonNumber;
    setExpanded(next);
    if (next != null) loadEpisodes(next);
  };

  const toggleEpisode = async (seasonNumber: number, ep: EpisodeInfo) => {
    const episodeNumber = ep.episodeNumber;
    const k = episodeKey(seasonNumber, episodeNumber);
    if (pendingEpisode[k]) return;
    if (!watchedSet.has(k)) {
      setLogTarget({
        kind: "episode",
        seriesImdbId: imdbId,
        season: seasonNumber,
        episode: episodeNumber,
        fixed: true,
        airDate: ep.airDate,
        name: ep.name,
      });
      return;
    }
    // Every play goes with the tick — a rewatch's date and its note too. One
    // play is put back by the Undo on the toast; more than that is asked first.
    if ((playCounts[k] ?? 1) > 1) {
      setConfirmingUntick(k);
      return;
    }
    await untickEpisode(seasonNumber, ep);
  };

  const untickEpisode = async (seasonNumber: number, ep: EpisodeInfo) => {
    const episodeNumber = ep.episodeNumber;
    const k = episodeKey(seasonNumber, episodeNumber);
    setConfirmingUntick(null);
    // This is the guard `imdbIdRef` exists for: a tick changed after the panel
    // has been swapped to another show would write the previous show's episode
    // key into this one's watched set, and the set is keyed by season and
    // episode alone.
    const requestImdbId = imdbId;
    setPendingEpisode((p) => ({ ...p, [k]: true }));
    try {
      const res = await api.unmarkEpisodeWatched(imdbId, seasonNumber, episodeNumber);
      // Only this show's state is guarded: the panel may have moved on while
      // the delete was out, but the plays it removed are still the original
      // show's, and the Undo below is still the way to get them back.
      if (imdbIdRef.current === requestImdbId) {
        setWatched((prev) => { const next = new Set(prev ?? []); next.delete(k); return next; });
        setPlayCounts((prev) => { const next = { ...prev }; delete next[k]; return next; });
        // Off at once: only a tick going on is drawn.
        markDrawn([k], false);
        onWatched?.();
      }
      const removed = res?.removed ?? [];
      if (removed.length > 0) {
        const plays = totalPlays(removed);
        onToast?.(
          plays > 1 ? `Removed ${plays} plays of ${ep.name}` : `Unmarked ${ep.name}`,
          "info",
          { action: { label: "Undo", onAction: () => void restoreEpisode(requestImdbId, seasonNumber, ep, removed) } }
        );
      }
    } catch (err) {
      onError?.(userMessage(err, "Failed to update episode"));
    } finally {
      setPendingEpisode((p) => ({ ...p, [k]: false }));
    }
  };

  /**
   * The Undo on an untick: logs each removed play again at its own date, with
   * its note and its count, so the history reads as it did before.
   */
  const restoreEpisode = (showImdbId: string, seasonNumber: number, ep: EpisodeInfo, removed: RemovedEpisodePlay[]) =>
    restorePlays(showImdbId, seasonNumber, removed.map((play) => ({ ...play, episode: ep.episodeNumber })), ep.name);

  /**
   * Logs removed plays of a season's episodes again, each at its own date,
   * with its note and its count — an untick's Undo, and an unmarked season's
   * (#1309) — then ticks them back on.
   *
   * Run from a toast that outlives the click, so it is written against the
   * show it was raised for rather than whatever the panel shows now, and only
   * touches this section's state if that is still the show on screen.
   */
  const restorePlays = async (showImdbId: string, seasonNumber: number, removed: RemovedSeasonPlay[], name: string) => {
    let queued = false;
    try {
      // One at a time: rows on the same day fold into one on the server, and
      // two writes racing for that row is what the dedup retry is there for
      // rather than something to lean on.
      for (const play of removed) {
        try {
          await api.logWatch({
            type: "episode",
            imdbId: showImdbId,
            seriesImdbId: showImdbId,
            season: seasonNumber,
            episode: play.episode,
            watchedAt: play.watchedAt,
            dateUnknown: play.dateUnknown,
            note: play.note,
            ...(play.plays > 1 ? { plays: play.plays } : {}),
          });
        } catch (err) {
          // Held by the worker, which will send it: what will be true, so the
          // rest are queued behind it and the tick goes back on.
          if (!(err instanceof OfflineWriteQueuedError)) throw err;
          queued = true;
        }
      }
    } catch {
      onError?.(`Could not restore ${name}`);
      // Some of the plays may have gone back before the one that failed; the
      // server knows which.
      markWatchStateStale();
      return;
    }
    // Landed: every surface showing this show's ticks re-reads them, before
    // the guard below. The panel may have been closed and opened on the same
    // show since the toast went up, and that newer section is not this one.
    // Not for a queued restore, which the server can't confirm yet.
    if (!queued) markWatchStateStale();
    if (!mountedRef.current || imdbIdRef.current !== showImdbId) return;
    const playsByKey: Record<string, number> = {};
    for (const play of removed) {
      const k = episodeKey(seasonNumber, play.episode);
      playsByKey[k] = (playsByKey[k] ?? 0) + play.plays;
    }
    setWatched((prev) => {
      const next = new Set(prev ?? []);
      for (const k of Object.keys(playsByKey)) next.add(k);
      return next;
    });
    // Online, the re-read above settles the count: a play logged again since
    // the untick is the server's to add up. Until it lands, what is known.
    setPlayCounts((prev) => {
      const next = { ...prev };
      for (const [k, plays] of Object.entries(playsByKey)) next[k] = (queued ? 0 : (prev[k] ?? 0)) + plays;
      return next;
    });
    onWatched?.();
  };

  /**
   * Logs an episode at the time the watch dialog was given. Rejects with what
   * went wrong so the dialog can stay open and say so.
   */
  const logEpisode = async (seasonNumber: number, episodeNumber: number, when: WatchWhen) => {
    const k = episodeKey(seasonNumber, episodeNumber);
    const requestImdbId = imdbId;
    setPendingEpisode((p) => ({ ...p, [k]: true }));
    try {
      await api.markEpisodeWatched(imdbId, seasonNumber, episodeNumber, {
        watchedAt: when.watchedAt,
        dateUnknown: when.dateUnknown,
      });
      if (imdbIdRef.current !== requestImdbId) return;
      const milestone = markMilestone(
        seasons,
        episodesBySeason,
        watchedSet,
        new Set(watchedSet).add(k),
        seasonNumber,
        showName
      );
      setWatched((prev) => new Set(prev ?? []).add(k));
      setPlayCounts((prev) => ({ ...prev, [k]: (prev[k] ?? 0) + 1 }));
      markDrawn([k], true);
      onWatched?.();
      if (milestone) onToast?.(milestone, "success");
    } catch (err) {
      // Held by the service worker until the connection is back. Ticking it is
      // what the user just asked for and what will be true; the toast is the
      // whole of the difference from an online tap.
      if (!(err instanceof OfflineWriteQueuedError)) throw err;
      if (imdbIdRef.current !== requestImdbId) return;
      setWatched((prev) => new Set(prev ?? []).add(k));
      setPlayCounts((prev) => ({ ...prev, [k]: (prev[k] ?? 0) + 1 }));
      markDrawn([k], true);
      onToast?.(err.message, "info");
    } finally {
      setPendingEpisode((p) => ({ ...p, [k]: false }));
    }
  };

  // Picking the rating already saved clears it, the same gesture the detail
  // panel's stars use.
  const rate = async (
    key: string,
    current: number | undefined,
    value: number,
    save: () => Promise<void>,
    clear: () => Promise<void>,
    apply: (next: number | null) => void
  ) => {
    if (pendingRating[key]) return;
    const requestImdbId = imdbId;
    setPendingRating((p) => ({ ...p, [key]: true }));
    try {
      if (current === value) {
        await clear();
        if (imdbIdRef.current === requestImdbId) apply(null);
      } else {
        await save();
        if (imdbIdRef.current === requestImdbId) apply(value);
      }
    } catch (err) {
      onError?.(userMessage(err, "Failed to save rating"));
    } finally {
      setPendingRating((p) => ({ ...p, [key]: false }));
    }
  };

  const rateSeason = (seasonNumber: number, value: number) =>
    rate(
      `s${seasonNumber}`,
      seasonRatings[seasonNumber],
      value,
      () => api.setRating(imdbId, "season", value, { season: seasonNumber }).then(() => undefined),
      () => api.deleteRating("season", imdbId, { season: seasonNumber }),
      (next) =>
        setSeasonRatings((prev) => {
          const updated = { ...prev };
          if (next === null) delete updated[seasonNumber];
          else updated[seasonNumber] = next;
          return updated;
        })
    );

  const rateEpisode = (seasonNumber: number, episodeNumber: number, value: number) => {
    const k = episodeKey(seasonNumber, episodeNumber);
    return rate(
      `e${k}`,
      episodeRatings[k],
      value,
      () =>
        api
          .setRating(imdbId, "episode", value, { season: seasonNumber, episode: episodeNumber })
          .then(() => undefined),
      () => api.deleteRating("episode", imdbId, { season: seasonNumber, episode: episodeNumber }),
      (next) =>
        setEpisodeRatings((prev) => {
          const updated = { ...prev };
          if (next === null) delete updated[k];
          else updated[k] = next;
          return updated;
        })
    );
  };

  const markSeasonWatched = (season: SeasonInfo) => {
    if (pendingSeason[season.seasonNumber]) return;
    setLogTarget({ kind: "season", seriesImdbId: imdbId, season: season.seasonNumber, name: season.name });
  };

  /** Every play of a season's watched episodes, which is what unmarking it removes. */
  const seasonPlays = (seasonNumber: number) => {
    let plays = 0;
    for (const k of watchedSet) {
      if (k.startsWith(`${seasonNumber}:`)) plays += playCounts[k] ?? 1;
    }
    return plays;
  };

  /**
   * "Unmark" on a season (#1309): every play of its episodes goes, in one
   * request. More than one play is asked about first, as unticking a rewatched
   * episode is; the toast's Undo logs each play back at its own date, with its
   * note and its count.
   */
  const requestUnmarkSeason = (season: SeasonInfo) => {
    if (pendingSeason[season.seasonNumber]) return;
    if (seasonPlays(season.seasonNumber) > 1) {
      setConfirmingSeasonUnmark(season.seasonNumber);
      return;
    }
    void unmarkSeason(season);
  };

  const unmarkSeason = async (season: SeasonInfo) => {
    const seasonNumber = season.seasonNumber;
    setConfirmingSeasonUnmark(null);
    const requestImdbId = imdbId;
    setPendingSeason((p) => ({ ...p, [seasonNumber]: true }));
    try {
      const { removed } = await api.unmarkSeasonWatched(imdbId, seasonNumber);
      // As in `untickEpisode`: only this show's state is guarded, and the Undo
      // still puts the original show's plays back.
      if (imdbIdRef.current === requestImdbId) {
        const inSeason = (k: string) => k.startsWith(`${seasonNumber}:`);
        const cleared = [...watchedSet].filter(inSeason);
        setWatched((prev) => new Set([...(prev ?? [])].filter((k) => !inSeason(k))));
        setPlayCounts((prev) => Object.fromEntries(Object.entries(prev).filter(([k]) => !inSeason(k))));
        markDrawn(cleared, false);
        onWatched?.();
      }
      const episodes = new Set(removed.map((play) => play.episode)).size;
      if (episodes > 0) {
        onToast?.(`Unmarked ${episodes} episode${episodes === 1 ? "" : "s"}`, "info", {
          action: { label: "Undo", onAction: () => void restorePlays(requestImdbId, seasonNumber, removed, season.name) },
        });
      }
    } catch (err) {
      onError?.(userMessage(err, "Failed to unmark the season"));
    } finally {
      setPendingSeason((p) => ({ ...p, [seasonNumber]: false }));
    }
  };

  /** As `logEpisode`, for every episode of a season. */
  const logSeason = async (season: SeasonInfo, when: WatchWhen) => {
    const requestImdbId = imdbId;
    setPendingSeason((p) => ({ ...p, [season.seasonNumber]: true }));
    // Declared out here so the catch below can tick the same episodes the write
    // was for: a season loaded by this very call is not in `episodesBySeason`
    // yet, and won't be until React has re-rendered.
    let episodeNumbers: number[] = [];
    try {
      let episodes = episodesBySeason[season.seasonNumber];
      if (!episodes) {
        const res = await api.getSeasonEpisodes(imdbId, season.seasonNumber);
        if (imdbIdRef.current !== requestImdbId) return;
        episodes = res.episodes;
        setEpisodesBySeason((c) => ({ ...c, [season.seasonNumber]: episodes! }));
      }
      episodeNumbers = episodes.map((e) => e.episodeNumber);
      // "Release dates": each episode that has aired on the day it did. One
      // with no air date, or one still to come, gets the shared time (now).
      let byEpisode: Record<number, string> | undefined;
      if (when.releaseDates) {
        byEpisode = {};
        for (const ep of episodes) {
          const day = ep.airDate ? localDateFromIsoDate(ep.airDate.slice(0, 10)) : null;
          const iso = day && day.getTime() <= Date.now() ? utcNoonIsoFromIsoDate(ep.airDate!.slice(0, 10)) : null;
          if (iso) byEpisode[ep.episodeNumber] = iso;
        }
      }
      const res = await api.markSeasonWatched(
        imdbId,
        season.seasonNumber,
        episodeNumbers,
        { watchedAt: when.watchedAt, dateUnknown: when.dateUnknown },
        byEpisode
      );
      if (imdbIdRef.current !== requestImdbId) return;
      const seasonKeys = episodeNumbers.map((n) => episodeKey(season.seasonNumber, n));
      // Assumed (#1092): finishing a season this way is as much a milestone
      // as ticking its last episode, and says so instead of the count.
      const milestone =
        res.marked > 0
          ? markMilestone(
              seasons,
              { ...episodesBySeason, [season.seasonNumber]: episodes },
              watchedSet,
              new Set([...watchedSet, ...seasonKeys]),
              season.seasonNumber,
              showName
            )
          : null;
      setWatched((prev) => {
        const next = new Set(prev ?? []);
        for (const key of seasonKeys) next.add(key);
        return next;
      });
      markDrawn(seasonKeys.filter((key) => !watchedSet.has(key)), true);
      // The server skips episodes already watched, so only the new ones gain a play.
      setPlayCounts((prev) => {
        const next = { ...prev };
        for (const n of episodeNumbers) next[episodeKey(season.seasonNumber, n)] ??= 1;
        return next;
      });
      onWatched?.();
      onToast?.(
        milestone ??
          (res.marked > 0 ? `Marked ${res.marked} episode${res.marked === 1 ? "" : "s"} watched` : "Season already watched"),
        "success"
      );
    } catch (err) {
      // As in `logEpisode`: queued is saved, so the ticks go on. How many of
      // them were already ticked is the server's count, which nobody has yet —
      // the message says what happened instead of guessing at a number.
      if (err instanceof OfflineWriteQueuedError && imdbIdRef.current === requestImdbId) {
        setWatched((prev) => {
          const next = new Set(prev ?? []);
          for (const n of episodeNumbers) next.add(episodeKey(season.seasonNumber, n));
          return next;
        });
        onToast?.(err.message, "info");
      } else if (!(err instanceof OfflineWriteQueuedError)) {
        throw err;
      }
    } finally {
      setPendingSeason((p) => ({ ...p, [season.seasonNumber]: false }));
    }
  };

  /**
   * "Mark this and all previous watched" (#1307): every aired, unwatched
   * episode before this one — the whole of each earlier season, and this
   * season up to and including it — logged now, a season per request, in
   * order. Seasons not loaded yet are loaded first. The toast's Undo takes
   * back exactly the episodes the server says it added, so ones watched
   * before stay watched. Queued offline, the ticks go on and there is no Undo,
   * as with "Mark watched" on a season.
   */
  const markThrough = async (targetSeason: number, targetEpisode: number) => {
    if (catchingUp) return;
    const requestImdbId = imdbId;
    const before = watchedSet;
    // The panel's usual "now", for the watches and for what has aired.
    const startedAt = new Date();
    const watchedAt = startedAt.toISOString();
    const now = startedAt.getTime();
    setCatchingUp(true);
    const added: { season: number; episodes: number[] }[] = [];
    const ticked: string[] = [];
    let queued: OfflineWriteQueuedError | null = null;
    let failure: unknown = null;
    try {
      for (const season of seasons) {
        if (season.seasonNumber < 1 || season.seasonNumber > targetSeason) continue;
        let episodes = episodesBySeason[season.seasonNumber];
        if (!episodes) {
          const res = await api.getSeasonEpisodes(requestImdbId, season.seasonNumber);
          if (imdbIdRef.current !== requestImdbId) return;
          const loaded = res.episodes;
          episodes = loaded;
          setEpisodesBySeason((c) => ({ ...c, [season.seasonNumber]: loaded }));
        }
        const numbers = episodes
          .filter(
            (ep) =>
              (season.seasonNumber < targetSeason || ep.episodeNumber <= targetEpisode) &&
              hasAired(ep, now) &&
              !before.has(episodeKey(season.seasonNumber, ep.episodeNumber))
          )
          .map((ep) => ep.episodeNumber);
        if (numbers.length === 0) continue;
        try {
          const res = await api.markSeasonWatched(requestImdbId, season.seasonNumber, numbers, { watchedAt, dateUnknown: false });
          // An API older than `markedEpisodes` skipped only what was already
          // watched, which these weren't as far as this panel knew.
          const marked = res.markedEpisodes ?? numbers;
          if (marked.length > 0) added.push({ season: season.seasonNumber, episodes: marked });
        } catch (err) {
          // Held by the worker, which will send it; the rest queue behind it.
          if (!(err instanceof OfflineWriteQueuedError)) throw err;
          queued = err;
        }
        ticked.push(...numbers.map((n) => episodeKey(season.seasonNumber, n)));
      }
    } catch (err) {
      failure = err;
    } finally {
      setCatchingUp(false);
    }
    if (imdbIdRef.current !== requestImdbId) return;

    if (ticked.length > 0) {
      setWatched((prev) => {
        const next = new Set(prev ?? []);
        for (const key of ticked) next.add(key);
        return next;
      });
      setPlayCounts((prev) => {
        const next = { ...prev };
        for (const key of ticked) next[key] ??= 1;
        return next;
      });
      markDrawn(ticked, true);
      onWatched?.();
    }
    if (failure) {
      onError?.(userMessage(failure, "Failed to mark the episodes watched"));
      // Some seasons may have gone through before the one that failed.
      markWatchStateStale();
      return;
    }
    if (queued) {
      onToast?.(queued.message, "info");
      return;
    }
    const count = added.reduce((sum, entry) => sum + entry.episodes.length, 0);
    if (count === 0) {
      onToast?.("Already caught up", "success");
      return;
    }
    onToast?.(`Marked ${count} episode${count === 1 ? "" : "s"} watched`, "success", {
      action: { label: "Undo", onAction: () => void undoMarkThrough(requestImdbId, added) },
    });
  };

  /**
   * The Undo on "Mark this and all previous watched": unmarks each episode it
   * added, one at a time, and unticks them if this show is still on screen.
   * Written against the show the toast was raised for, as `restoreEpisode` is.
   */
  const undoMarkThrough = async (showImdbId: string, added: { season: number; episodes: number[] }[]) => {
    const removed: string[] = [];
    try {
      for (const { season, episodes } of added) {
        for (const episode of episodes) {
          await api.unmarkEpisodeWatched(showImdbId, season, episode);
          removed.push(episodeKey(season, episode));
        }
      }
    } catch (err) {
      onError?.(userMessage(err, "Could not undo marking those episodes"));
    }
    markWatchStateStale();
    if (!mountedRef.current || imdbIdRef.current !== showImdbId || removed.length === 0) return;
    setWatched((prev) => {
      const next = new Set(prev ?? []);
      for (const key of removed) next.delete(key);
      return next;
    });
    setPlayCounts((prev) => {
      const next = { ...prev };
      for (const key of removed) delete next[key];
      return next;
    });
    markDrawn(removed, false);
    onWatched?.();
  };

  if (loading) {
    return (
      <div>
        <h3 className={`mb-2 ${KICKER}`} style={{ color: "var(--text-mute)" }}>Seasons</h3>
        <div className="space-y-2">
          {[1, 2, 3].map((i) => <div key={i} className="skeleton h-11 rounded-xl" />)}
        </div>
      </div>
    );
  }

  // The rows drawn: the seasons, then the specials. Only the render reads it.
  const rows: SeasonInfo[] = specials
    ? [...seasons, { seasonNumber: 0, name: "Specials", episodeCount: specials.episodeCount, airYear: null, poster: null }]
    : seasons;
  if (rows.length === 0) return null;

  return (
    <div>
      <h3 className={`mb-3 flex items-center gap-2 ${KICKER}`} style={{ color: "var(--text-mute)" }}>
        <Tv className="h-3.5 w-3.5" /> Seasons
      </h3>
      <div className="space-y-2">
        {rows.map((s) => {
          const isSpecials = s.seasonNumber === 0;
          const isExpanded = expanded === s.seasonNumber;
          const episodes = episodesBySeason[s.seasonNumber];
          const watchedCount = watchedBySeason[s.seasonNumber] ?? 0;
          const currentEpisode = episodes?.find(
            (ep) => !watchedSet.has(episodeKey(s.seasonNumber, ep.episodeNumber))
          )?.episodeNumber;
          const seasonHasStills = episodes?.some((ep) => !!ep.still) ?? false;

          return (
            // A grouped inset list per season — the group carries the fill and
            // the radius, and the episodes inside it are separated by hairlines
            // that start past the check circle rather than boxed each in a
            // border of their own. See `.list-group` in index.css.
            <div key={s.seasonNumber} className="list-group">
              {/* Wraps because the star picker is 240px wide — the width ten
                  24px pointer targets need — which a narrow panel can't spare
                  beside a season name and a "Mark watched" button. */}
              <div className="px-3.5 pb-3 pt-2.5">
                <div className="flex items-center gap-2">
                  <button
                    type="button"
                    onClick={() => toggleExpand(s.seasonNumber)}
                    className="flex min-w-0 flex-1 items-baseline gap-2 text-left"
                    aria-expanded={isExpanded}
                    // The count is rendered inside this button, and an
                    // aria-label replaces the name computed from its contents —
                    // so without it here, the progress reaches assistive tech
                    // nowhere in the list. The ruler cannot cover for it: it is
                    // `decorative`, which is exactly the trade this label was
                    // silently breaking.
                    aria-label={
                      isSpecials
                        ? `${isExpanded ? "Collapse" : "Expand"} ${s.name}`
                        : `${isExpanded ? "Collapse" : "Expand"} ${s.name}, ${watchedCount} of ${s.episodeCount} episodes watched`
                    }
                  >
                    {isExpanded ? (
                      <ChevronDown className="h-3.5 w-3.5 flex-none self-center" style={{ color: "var(--text-mute)" }} />
                    ) : (
                      <ChevronRight className="h-3.5 w-3.5 flex-none self-center" style={{ color: "var(--text-mute)" }} />
                    )}
                    <span className="min-w-0 flex-1 truncate text-headline font-semibold" style={{ color: "var(--text)" }}>
                      {s.name}
                    </span>
                    {/* The count climbs as episodes are ticked off under it.
                        Tabular figures on the count alone keep the row still
                        while it does; the rest is prose. */}
                    {/* Specials count toward nothing, so they say how many
                        there are rather than how far along. */}
                    <span className="flex-none text-footnote" style={{ color: "var(--text-dim)" }}>
                      {isSpecials ? (
                        `${s.episodeCount} ${s.episodeCount === 1 ? "episode" : "episodes"}`
                      ) : (
                        <>
                          <span className="num">{watchedCount}</span> of {s.episodeCount}
                          {s.airYear ? ` · ${s.airYear}` : ""}
                        </>
                      )}
                    </span>
                  </button>
                </div>

                {/* One tick per episode, at the weight a detail screen gives a
                    ruler that is the subject of its section rather than a
                    caption under a title. The row above writes the same count
                    out in words, so this is decorative — announcing "4 of 10"
                    twice in two wordings is worse than announcing it once. */}
                {!isSpecials && (
                  <ProgressRuler
                    value={watchedCount}
                    total={s.episodeCount}
                    discrete
                    size="md"
                    decorative
                    className="mt-2.5"
                  />
                )}

                {/*
                  * The season's own controls, only while it is open.
                  *
                  * The star picker is 240px wide — the width ten 24px pointer
                  * targets need — so on a phone it and the "Mark watched"
                  * button each wrapped onto a line of their own, and a
                  * *collapsed* season was three rows tall. A show with five of
                  * them was a screen of controls for seasons nobody had asked
                  * to see. Closed, a season is now its name, its count and its
                  * ticks; opening one is what asks for the rest.
                  */}
                {isExpanded && !isSpecials && (
                  <div className="mt-3 flex flex-wrap items-center gap-2">
                    <StarPicker
                      value={seasonRatings[s.seasonNumber] ?? null}
                      onRate={(value) => void rateSeason(s.seasonNumber, value)}
                      disabled={pendingRating[`s${s.seasonNumber}`]}
                      size="sm"
                      subject={s.name}
                    />
                    <button
                      type="button"
                      onClick={() => markSeasonWatched(s)}
                      disabled={pendingSeason[s.seasonNumber]}
                      className="btn-tonal btn-xs flex-none"
                    >
                      Mark watched
                    </button>
                    {watchedCount > 0 && confirmingSeasonUnmark !== s.seasonNumber && (
                      <button
                        type="button"
                        onClick={() => requestUnmarkSeason(s)}
                        disabled={pendingSeason[s.seasonNumber]}
                        className="btn-secondary btn-xs flex-none"
                        aria-label={`Unmark ${s.name}`}
                      >
                        Unmark
                      </button>
                    )}
                  </div>
                )}
                {isExpanded && confirmingSeasonUnmark === s.seasonNumber && (
                  <ConfirmReview
                    label={`Unmark ${s.name}?`}
                    message={`Remove all ${seasonPlays(s.seasonNumber)} plays of ${s.name}? Their dates and notes go too.`}
                    confirmLabel="Unmark season"
                    onConfirm={() => void unmarkSeason(s)}
                    onCancel={() => setConfirmingSeasonUnmark(null)}
                    className="mt-3 space-y-2"
                  />
                )}
              </div>

              {isExpanded && (
                <div style={{ borderTop: "1px solid var(--border)" }}>
                  {episodesLoading[s.seasonNumber] ? (
                    <div className="space-y-1.5 p-2">
                      {[1, 2, 3].map((i) => <div key={i} className="skeleton h-9 rounded-lg" />)}
                    </div>
                  ) : episodesFailed[s.seasonNumber] && !episodes ? (
                    <p role="alert" className="flex items-center justify-center gap-3 p-3 text-xs text-danger">
                      Couldn&apos;t load the episodes.
                      <button type="button" className="btn-secondary btn-sm" onClick={() => loadEpisodes(s.seasonNumber)}>
                        Retry
                      </button>
                    </p>
                  ) : (episodes ?? []).length === 0 ? (
                    <p className="p-3 text-center text-xs" style={{ color: "var(--text-mute)" }}>No episode data</p>
                  ) : (
                    episodes!.map((ep) => {
                      const k = episodeKey(s.seasonNumber, ep.episodeNumber);
                      const isWatched = watchedSet.has(k);
                      // The one you are up to: the first unwatched episode of
                      // the season. It is the row the screen was opened for,
                      // and without it a part-watched season is a list of
                      // twenty rows in two states with nothing saying where you
                      // stopped.
                      const isCurrent = !isWatched && ep.episodeNumber === currentEpisode;
                      const synopsis = ep.overview?.trim() || null;
                      const synopsisOpen = openSynopsis[k] === true;
                      // Stars on an episode you have seen — or one you have
                      // already rated. Rating an episode you have not watched
                      // is not a thing anyone does, so the rows that don't need
                      // the picker don't pay for it. The second half is not
                      // symmetry: unmarking an episode deletes the watch event
                      // and leaves the rating, and this is the only control in
                      // the app that can clear one.
                      const showStars = isWatched || episodeRatings[k] != null;
                      const isTarget = target?.season === s.seasonNumber && target.episode === ep.episodeNumber;
                      return (
                        /*
                          * The number leads, then the still, then the name and
                          * its facts, and the control that changes anything is
                          * the circle on the trailing edge. The synopsis and
                          * the stars sit on lines of their own under that, at
                          * the still's left edge: the star picker is 240px
                          * wide, which the column beside a still cannot spare
                          * on a phone.
                          *
                          * A row, not one big button: the stars and the
                          * synopsis are buttons of their own and cannot be
                          * nested inside another.
                          */
                        <div
                          key={ep.episodeNumber}
                          ref={isTarget ? targetRowRef : undefined}
                          aria-current={isTarget ? "true" : undefined}
                          className={`list-row w-full px-4 py-2.5 ${isTarget ? "rounded-xl transition-[outline-color] duration-slow" : ""}`}
                          // Past the number column and its gap, so the hairline
                          // starts under the still rather than under the figure
                          // beside it.
                          style={{
                            "--list-inset": "2.75rem",
                            ...(isTarget
                              ? { outline: "2px solid", outlineOffset: "-2px", outlineColor: targetFlash ? "var(--accent)" : "transparent" }
                              : {}),
                          } as React.CSSProperties}
                        >
                          <div className="flex items-center gap-3">
                            <span
                              className={`num w-5 flex-none text-callout ${isCurrent ? "font-semibold" : ""}`}
                              style={{
                                color: isCurrent
                                  ? "var(--accent-text)"
                                  : isWatched
                                    ? "var(--text-mute)"
                                    : "var(--text-dim)",
                              }}
                            >
                              {ep.episodeNumber}
                            </span>

                            {/* Only in a season that has stills at all — a
                                season with none stays the plain checklist
                                rather than a column of empty frames. */}
                            {seasonHasStills && (
                              <EpisodeStill src={ep.still} dimmed={isWatched} />
                            )}

                            <div className="min-w-0 flex-1">
                              <p
                                className={`truncate text-callout ${isCurrent ? "font-semibold" : ""}`}
                                style={{ color: isWatched ? "var(--text-mute)" : "var(--text)" }}
                              >
                                {ep.name}
                              </p>
                              {(ep.runtime || ep.airDate) && (
                                <p className="mt-0.5 truncate text-footnote" style={{ color: "var(--text-mute)" }}>
                                  {[
                                    ep.runtime ? `${ep.runtime} min` : null,
                                    // `2025-02-14` parses as UTC midnight, which
                                    // is the 13th anywhere west of Greenwich. An
                                    // air date is a calendar date, not an
                                    // instant, so it is read in local time.
                                    ep.airDate
                                      ? new Date(`${ep.airDate.slice(0, 10)}T00:00:00`).toLocaleDateString(
                                          undefined,
                                          { month: "short", day: "numeric", year: "numeric" }
                                        )
                                      : null,
                                  ]
                                    .filter(Boolean)
                                    .join(" · ")}
                                </p>
                              )}
                            </div>

                            {/* Filled when watched, an open ring when not — the
                                two states of a checklist row on the platform.
                                `ring-inset` so the ring is the edge of the circle
                                rather than a halo around it, which at 20px is
                                most of the circle. `tap-target` because 20px is
                                well under the 44px SC 2.5.5 asks for, and the
                                circle is deliberately not growing to meet it. */}
                            {/* Catching up (#1307): on an unwatched episode
                                with anything before it. */}
                            {!isWatched && !isSpecials && !(s.seasonNumber <= 1 && ep.episodeNumber <= 1) && (
                              <EpisodeMenu
                                episodeName={ep.name}
                                disabled={catchingUp}
                                onMarkThrough={() => void markThrough(s.seasonNumber, ep.episodeNumber)}
                              />
                            )}

                            <button
                              type="button"
                              onClick={() => void toggleEpisode(s.seasonNumber, ep)}
                              disabled={pendingEpisode[k]}
                              className={`tap-target flex h-5 w-5 flex-none items-center justify-center rounded-full transition-opacity hover:opacity-75 disabled:opacity-50 focus:outline-none focus-visible:ring-2 focus-visible:ring-focus focus-ring-offset ${
                                isWatched ? "" : "ring-[1.5px] ring-current ring-inset"
                              }`}
                              style={
                                isWatched
                                  ? { background: "rgb(var(--accent-rgb))" }
                                  : { color: "var(--text-mute)" }
                              }
                              aria-pressed={isWatched}
                              aria-label={`${isWatched ? "Unmark" : "Mark"} ${ep.name} watched`}
                            >
                              {/* Drawn in, stroke by stroke, when ticked here;
                                  gone at once when unticked. */}
                              {isWatched && (
                                <svg
                                  aria-hidden="true"
                                  viewBox="0 0 24 24"
                                  fill="none"
                                  stroke="currentColor"
                                  strokeWidth={3}
                                  strokeLinecap="round"
                                  strokeLinejoin="round"
                                  className="h-3 w-3 text-accent-on"
                                >
                                  <path
                                    d="M4 12l5 5L20 6"
                                    pathLength={1}
                                    className={justMarked.has(k) ? "check-draw" : undefined}
                                  />
                                </svg>
                              )}
                            </button>
                          </div>

                          {confirmingUntick === k && (
                            <ConfirmReview
                              label={`Remove all ${playCounts[k] ?? 1} plays of ${ep.name}?`}
                              message={`Remove all ${playCounts[k] ?? 1} plays of this episode? Their dates and notes go too.`}
                              confirmLabel="Remove all plays"
                              onConfirm={() => void untickEpisode(s.seasonNumber, ep)}
                              onCancel={() => setConfirmingUntick(null)}
                              className="mt-2 space-y-2 pl-8"
                            />
                          )}

                          {(synopsis || showStars) && (
                            <div className="mt-1.5 pl-8">
                              {/*
                                * The synopsis of an episode you have not seen is
                                * a spoiler, so it is not drawn until asked for —
                                * left out rather than blurred, since blurred
                                * text is still read out by a screen reader. One
                                * you have seen shows its first two lines. Either
                                * way the text is the button: pressing it opens
                                * the whole synopsis, pressing again puts it back.
                                */}
                              {synopsis && (
                                <button
                                  type="button"
                                  onClick={() => setOpenSynopsis((p) => ({ ...p, [k]: !synopsisOpen }))}
                                  aria-expanded={synopsisOpen}
                                  // Named only while the text is withheld; once
                                  // it is drawn, the text is the name.
                                  aria-label={isWatched || synopsisOpen ? undefined : `Show synopsis of ${ep.name}`}
                                  className="block w-full rounded-md text-left text-footnote leading-snug focus:outline-none focus-visible:ring-2 focus-visible:ring-focus"
                                  style={{ color: "var(--text-dim)" }}
                                >
                                  {isWatched || synopsisOpen ? (
                                    <span className={synopsisOpen ? "" : "line-clamp-2"}>{synopsis}</span>
                                  ) : (
                                    <span className="underline-offset-2 hover:underline" style={{ color: "var(--text-mute)" }}>
                                      Show synopsis
                                    </span>
                                  )}
                                </button>
                              )}
                              {showStars && (
                                <div className={synopsis ? "mt-1.5" : ""}>
                                  <StarPicker
                                    value={episodeRatings[k] ?? null}
                                    onRate={(value) => void rateEpisode(s.seasonNumber, ep.episodeNumber, value)}
                                    disabled={pendingRating[`e${k}`]}
                                    size="sm"
                                    subject={ep.name}
                                  />
                                </div>
                              )}
                            </div>
                          )}
                        </div>
                      );
                    })
                  )}
                </div>
              )}
            </div>
          );
        })}
      </div>

      {logTarget && (
        <WatchDateModal
          target={logTarget}
          onLog={async (when) => {
            if (logTarget.kind === "episode") {
              await logEpisode(logTarget.season, logTarget.episode, when);
            } else {
              const season = seasons.find((x) => x.seasonNumber === logTarget.season);
              if (season) await logSeason(season, when);
            }
          }}
          onClose={() => setLogTarget(null)}
        />
      )}
    </div>
  );
}
