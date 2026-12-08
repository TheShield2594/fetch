import { userMessage } from "../utils/userMessage";
import { DotSpinner } from "./DotSpinner";
import { lazy, Suspense, useCallback, useEffect, useRef, useState, type ReactNode } from "react";
import { createPortal } from "react-dom";
import { Bookmark, BookmarkCheck, Check, Star } from "lucide-react";
import { api, OfflineWriteQueuedError, runtimeConfig, type MediaType } from "../api";
import { type ListMembership, type ListRef, useListMembership } from "../hooks/useListMembership";
import { useToast } from "../hooks/useToast";
import { cardRootOf, rateFromCard, registerCardShortcuts } from "../utils/cardShortcuts";

// The sheet, the stars and the watch dialog load on first use: drawn on every
// Shelf card, they would otherwise sit in the app's first load (its bundle
// budget is checked in CI).
const CardActionSheet = lazy(() => import("./CardActionSheet").then((m) => ({ default: m.CardActionSheet })));
import { askOrLogNow, CHANGE_DATE_LABEL } from "../utils/watchDatePrompt";

const WatchDateModal = lazy(() => import("./media-detail/WatchDateModal").then((m) => ({ default: m.WatchDateModal })));

/*
 * A poster card's quick actions — put it on the watchlist, mark it watched,
 * rate it — without opening the title.
 *
 * One component for every page that draws poster cards (the Shelf's library,
 * Discover's rails, Search's results), in two forms over the same actions:
 *
 *   cluster  three small discs over the bottom-left of the art, for a device
 *            that can hover. Hidden at rest and shown on hover or while focus
 *            is inside the card (`.card-actions` in index.css), so a keyboard
 *            reaches it by tabbing past the card's open button.
 *   sheet    the same actions, and "Open details", for a touch held on the
 *            card. A bottom sheet on a phone — the same card-over-the-page the
 *            tab bar's More sheet is — and a centred dialog from `sm`, where
 *            the cluster's star opens it to rate.
 *
 * What each action writes goes through what already exists: the watchlist
 * through `useListMembership` (its toast and its Undo), a film's watch through
 * the watch dialog every other "Mark watched" opens, a show's through the
 * server's next-episode mark, and the stars are the title panel's own
 * `StarRating`. Each page keeps its marks where it already kept them and hears
 * about a change through `onChange` / `onWatched`.
 */

export type CardActionsTitle = { type: MediaType; imdbId: string; name: string };

export type CardActionsConfig = {
  title: CardActionsTitle;
  /** The profile's watchlist and whether the title is on it; null when there is none. */
  watchlist: {
    list: ListRef;
    member: boolean;
    /** Called optimistically, and again with the opposite value if the write fails. */
    onChange: (member: boolean) => void;
    /** Called once the card's own write has stuck, with where it left the title. */
    onSaved?: ((member: boolean) => void) | undefined;
  } | null;
  /** Already watched: the action then reads "Mark watched again" for a film. */
  watched: boolean;
  /** A watch went in (or was queued offline). */
  onWatched?: (() => void) | undefined;
  /**
   * A watch was taken back (the Undo on a show's next-episode mark). Not
   * `onWatched`: whether the title is still watched depends on what other
   * plays it has, so a page re-reads rather than marks.
   */
  onUnwatched?: (() => void) | undefined;
  /** The sheet's "Open details". */
  onOpen?: (() => void) | undefined;
  /** A page's shared instance, so a pending add on one card is pending everywhere. */
  membership?: ListMembership | undefined;
};

/** Fixed rather than themed, like the card's other marks: they sit on artwork. */
const DISC_STYLE = { background: "rgba(0,0,0,0.66)" } as const;
const DISC =
  "pointer-events-auto flex h-8 w-8 items-center justify-center rounded-full text-white shadow-e1 transition-[transform,background-color] duration-fast hover:bg-black/80 active:scale-95 disabled:opacity-50 focus:outline-none focus-visible:ring-2 focus-visible:ring-focus focus-ring-offset";

/**
 * The actions for one card. Called unconditionally — `null` draws nothing —
 * so a card component can take its config as an optional prop.
 *
 * `cluster` goes in the card's `actions` slot, `onLongPress` in its own, and
 * `overlays` anywhere in the card: the sheet and the watch dialog are portalled
 * to the body, out of the card's transformed frame and its rail's scroller.
 */
export function useCardActions(config: CardActionsConfig | null): {
  cluster: ReactNode;
  onLongPress: (() => void) | undefined;
  overlays: ReactNode;
  /** The watched action on its own, for a caller that draws its own button (the Shelf's hero). */
  markWatched: () => void;
  marking: boolean;
} {
  const { showToast } = useToast();
  const ownMembership = useListMembership(showToast);
  const membership = config?.membership ?? ownMembership;
  const [sheet, setSheet] = useState<"all" | "rate" | null>(null);
  const [askingWhen, setAskingWhen] = useState(false);
  const [markingNext, setMarkingNext] = useState(false);
  const mounted = useRef(true);
  useEffect(() => {
    mounted.current = true;
    return () => {
      mounted.current = false;
    };
  }, []);

  const title = config?.title;
  const watchlist = config?.watchlist ?? null;
  const onWatchedRef = useRef(config?.onWatched);
  const onUnwatchedRef = useRef(config?.onUnwatched);
  useEffect(() => {
    onWatchedRef.current = config?.onWatched;
    onUnwatchedRef.current = config?.onUnwatched;
  });

  const toggleWatchlist = useCallback(() => {
    if (!title || !watchlist) return;
    if (membership.isPending(watchlist.list.id, title)) return;
    const want = !watchlist.member;
    const onSaved = watchlist.onSaved;
    void membership.setMembership(watchlist.list, title, want, watchlist.onChange).then((stuck) => {
      if (stuck) onSaved?.(want);
    });
  }, [membership, title, watchlist]);

  /**
   * A show's next episode, marked now. A card knows nothing of how far into a
   * show you are, so there is no episode for the watch dialog to name — the
   * server picks it (the one after your latest, or S1 E1) and says which, and
   * the toast names it with an Undo that takes exactly that one back.
   */
  const markNextEpisode = useCallback(async () => {
    if (!title) return;
    const profileId = runtimeConfig.getProfileId();
    setMarkingNext(true);
    try {
      const marked = await api.markNextEpisodeWatched(title.imdbId);
      onWatchedRef.current?.();
      if (!marked) {
        showToast(`Marked the next episode of ${title.name}`, "success");
        return;
      }
      const episode = `S${marked.season} E${marked.episode}`;
      showToast(`Marked ${episode} of ${title.name}`, "success", {
        action: {
          label: "Undo",
          onAction: () => {
            if (runtimeConfig.getProfileId() !== profileId) {
              showToast(`Couldn't undo: ${episode} of ${title.name} was marked on another profile`, "error");
              return;
            }
            void api
              .unmarkEpisodeWatched(title.imdbId, marked.season, marked.episode)
              .then(() => onUnwatchedRef.current?.())
              .catch((err: unknown) => showToast(userMessage(err, `Couldn't unmark ${episode}`), "error"));
          },
        },
      });
    } catch (err) {
      if (err instanceof OfflineWriteQueuedError) {
        showToast(err.message, "info");
        // Queued is as good as written for the card, as it is for a film.
        onWatchedRef.current?.();
        return;
      }
      showToast(userMessage(err, "Couldn't mark that episode"), "error");
    } finally {
      if (mounted.current) setMarkingNext(false);
    }
  }, [showToast, title]);

  const logFilm = useCallback(
    async (when: { watchedAt: string; dateUnknown?: boolean | undefined }, quick = false) => {
      if (!title) return;
      let loggedId: string | undefined;
      try {
        loggedId = (await api.logWatch({ type: "movie", imdbId: title.imdbId, watchedAt: when.watchedAt, dateUnknown: when.dateUnknown }))?.watchEvent?.id;
      } catch (err) {
        if (!(err instanceof OfflineWriteQueuedError)) {
          if (quick) {
            showToast(userMessage(err, "Couldn't mark it watched"), "error");
            return;
          }
          throw err;
        }
        showToast(err.message, "info");
        onWatchedRef.current?.();
        return;
      }
      // Logged as just now without asking (#1213): Undo, or take it back and ask.
      const id = loggedId;
      const undo = () =>
        api.deleteWatchEvent(id!).then(
          () => {
            onUnwatchedRef.current?.();
            return true;
          },
          (err: unknown) => {
            showToast(userMessage(err, "Couldn't undo that watch"), "error");
            return false;
          }
        );
      showToast(
        `Marked ${title.name} watched`,
        "success",
        quick && id
          ? {
              action: { label: "Undo", onAction: () => void undo() },
              secondaryAction: {
                label: CHANGE_DATE_LABEL,
                onAction: () =>
                  void undo().then((undone) => {
                    if (undone && mounted.current) setAskingWhen(true);
                  }),
              },
            }
          : undefined
      );
      onWatchedRef.current?.();
    },
    [showToast, title]
  );

  const markWatched = useCallback(() => {
    if (!title) return;
    if (title.type === "movie") {
      askOrLogNow(
        () => setAskingWhen(true),
        (when) => void logFilm(when, true)
      );
    } else void markNextEpisode();
  }, [logFilm, markNextEpisode, title]);

  const loadReleaseDate = useCallback(async () => {
    if (!title) return null;
    const { loadMovieReleaseDate } = await import("../utils/releaseDates");
    return loadMovieReleaseDate(title.imdbId);
  }, [title]);

  // The card's keyboard shortcuts (utils/cardShortcuts): the cluster sits in
  // the card, so its ref finds the card it registers them on.
  const shortcutsRef = useRef<{ watchlist: (() => void) | null; markWatched: () => void; title: CardActionsTitle | undefined }>({
    watchlist: null,
    markWatched,
    title,
  });
  useEffect(() => {
    shortcutsRef.current = { watchlist: config?.watchlist ? toggleWatchlist : null, markWatched, title };
  });
  const clusterRef = useCallback(
    (node: HTMLDivElement | null) => {
      const card = cardRootOf(node);
      if (!card) return;
      return registerCardShortcuts(card, {
        watchlist: () => shortcutsRef.current.watchlist?.(),
        markWatched: () => shortcutsRef.current.markWatched(),
        rate: (stars) => {
          const current = shortcutsRef.current.title;
          if (current) void rateFromCard(current, stars, showToast);
        },
      });
    },
    [showToast],
  );

  if (!config || !title) return { cluster: null, onLongPress: undefined, overlays: null, markWatched, marking: false };

  const watchlistBusy = watchlist ? membership.isPending(watchlist.list.id, title) : false;
  const watchedLabel =
    title.type === "movie"
      ? `Mark ${title.name} watched${config.watched ? " again" : ""}`
      : `Mark the next episode of ${title.name} watched`;
  const watchlistLabel = watchlist
    ? watchlist.member
      ? `Remove ${title.name} from ${watchlist.list.name}`
      : `Add ${title.name} to ${watchlist.list.name}`
    : "";

  const cluster = (
    // A group, so the three are announced as belonging to this title.
    <div ref={clusterRef} role="group" aria-label={`Quick actions for ${title.name}`} className="flex gap-1.5">
      {watchlist && (
        <button
          type="button"
          onClick={toggleWatchlist}
          disabled={watchlistBusy}
          aria-label={watchlistLabel}
          // The key in the tooltip, where a mouse user learns it.
          title={`${watchlistLabel} (W)`}
          aria-keyshortcuts="W"
          className={DISC}
          style={DISC_STYLE}
        >
          {watchlistBusy ? (
            <DotSpinner size={14} />
          ) : watchlist.member ? (
            <BookmarkCheck aria-hidden="true" className="h-3.5 w-3.5" />
          ) : (
            <Bookmark aria-hidden="true" className="h-3.5 w-3.5" />
          )}
        </button>
      )}
      <button
        type="button"
        onClick={markWatched}
        disabled={markingNext}
        aria-label={watchedLabel}
        title={`${watchedLabel} (M)`}
        aria-keyshortcuts="M"
        className={DISC}
        style={DISC_STYLE}
      >
        {markingNext ? (
          <DotSpinner size={14} />
        ) : (
          <Check aria-hidden="true" className="h-3.5 w-3.5" strokeWidth={2.75} />
        )}
      </button>
      <button
        type="button"
        onClick={() => setSheet("rate")}
        aria-label={`Rate ${title.name}`}
        aria-haspopup="dialog"
        title={`Rate ${title.name} (1–5)`}
        className={DISC}
        style={DISC_STYLE}
      >
        <Star aria-hidden="true" className="h-3.5 w-3.5" />
      </button>
    </div>
  );

  const overlays =
    typeof document === "undefined" ? null : (
      <>
        {sheet &&
          createPortal(
            <Suspense fallback={null}>
            <CardActionSheet
              title={title}
              mode={sheet}
              watchlist={
                watchlist
                  ? { member: watchlist.member, busy: watchlistBusy, label: watchlist.list.name, onToggle: toggleWatchlist }
                  : null
              }
              watched={config.watched}
              watchedBusy={markingNext}
              onMarkWatched={() => {
                // The sheet steps aside for the watch dialog rather than
                // stacking under it; for a show the toast is the answer.
                setSheet(null);
                markWatched();
              }}
              onOpen={
                config.onOpen
                  ? () => {
                      setSheet(null);
                      config.onOpen?.();
                    }
                  : undefined
              }
              onClose={() => setSheet(null)}
            />
            </Suspense>,
            document.body
          )}
        {askingWhen &&
          createPortal(
            <Suspense fallback={null}>
            <WatchDateModal
              target={{ kind: "movie", imdbId: title.imdbId, releaseDate: undefined, name: title.name }}
              onLog={(when) => logFilm(when)}
              loadReleaseDate={loadReleaseDate}
              onClose={() => setAskingWhen(false)}
            />
            </Suspense>,
            document.body
          )}
      </>
    );

  return { cluster, onLongPress: () => setSheet("all"), overlays, markWatched, marking: markingNext };
}
