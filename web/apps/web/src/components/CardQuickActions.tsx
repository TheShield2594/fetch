import { useCallback, useEffect, useId, useRef, useState, type ReactNode } from "react";
import { createPortal } from "react-dom";
import { Bookmark, BookmarkCheck, Check, Info, RotateCw, Star, X } from "lucide-react";
import { api, OfflineWriteQueuedError, runtimeConfig, type MediaType } from "../api";
import { type ListMembership, type ListRef, useListMembership } from "../hooks/useListMembership";
import { useToast } from "../hooks/useToast";
import { useFocusTrap } from "../hooks/useFocusTrap";
import { useScrollLock } from "../hooks/useScrollLock";
import { useEscapeKey } from "../hooks/useEscapeKey";
import { useExitAnimation } from "../hooks/useExitAnimation";
import { useMediaQuery } from "../hooks/useMediaQuery";
import { WatchDateModal } from "./media-detail/WatchDateModal";
import { StarRating } from "./media-detail/RatingsSection";
import { loadMovieReleaseDate } from "../utils/releaseDates";
import { kindWord } from "./PosterCard";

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
  } | null;
  /** Already watched: the action then reads "Mark watched again" for a film. */
  watched: boolean;
  /** A watch went in (or was queued offline). */
  onWatched?: (() => void) | undefined;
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
  useEffect(() => {
    onWatchedRef.current = config?.onWatched;
  });

  const toggleWatchlist = useCallback(() => {
    if (!title || !watchlist) return;
    if (membership.isPending(watchlist.list.id, title)) return;
    void membership.setMembership(watchlist.list, title, !watchlist.member, watchlist.onChange);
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
      const episode = `S${marked.season}:E${marked.episode}`;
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
              .then(() => onWatchedRef.current?.())
              .catch((err: unknown) => showToast(err instanceof Error ? err.message : `Couldn't unmark ${episode}`, "error"));
          },
        },
      });
    } catch (err) {
      if (err instanceof OfflineWriteQueuedError) {
        showToast(err.message, "info");
        return;
      }
      showToast(err instanceof Error ? err.message : "Couldn't mark that episode", "error");
    } finally {
      if (mounted.current) setMarkingNext(false);
    }
  }, [showToast, title]);

  const markWatched = useCallback(() => {
    if (!title) return;
    if (title.type === "movie") setAskingWhen(true);
    else void markNextEpisode();
  }, [markNextEpisode, title]);

  const logFilm = useCallback(
    async (when: { watchedAt: string; dateUnknown?: boolean | undefined }) => {
      if (!title) return;
      try {
        await api.logWatch({ type: "movie", imdbId: title.imdbId, watchedAt: when.watchedAt, dateUnknown: when.dateUnknown });
      } catch (err) {
        if (!(err instanceof OfflineWriteQueuedError)) throw err;
        showToast(err.message, "info");
        onWatchedRef.current?.();
        return;
      }
      showToast(`Marked ${title.name} watched`, "success");
      onWatchedRef.current?.();
    },
    [showToast, title]
  );

  const loadReleaseDate = useCallback(async () => (title ? loadMovieReleaseDate(title.imdbId) : null), [title]);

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
    <div role="group" aria-label={`Quick actions for ${title.name}`} className="flex gap-1.5">
      {watchlist && (
        <button
          type="button"
          onClick={toggleWatchlist}
          disabled={watchlistBusy}
          aria-label={watchlistLabel}
          title={watchlistLabel}
          className={DISC}
          style={DISC_STYLE}
        >
          {watchlistBusy ? (
            <RotateCw aria-hidden="true" className="h-3.5 w-3.5 animate-spin" />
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
        title={watchedLabel}
        className={DISC}
        style={DISC_STYLE}
      >
        {markingNext ? (
          <RotateCw aria-hidden="true" className="h-3.5 w-3.5 animate-spin" />
        ) : (
          <Check aria-hidden="true" className="h-3.5 w-3.5" strokeWidth={2.75} />
        )}
      </button>
      <button
        type="button"
        onClick={() => setSheet("rate")}
        aria-label={`Rate ${title.name}`}
        aria-haspopup="dialog"
        title={`Rate ${title.name}`}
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
            />,
            document.body
          )}
        {askingWhen &&
          createPortal(
            <WatchDateModal
              target={{ kind: "movie", imdbId: title.imdbId, releaseDate: undefined }}
              onLog={logFilm}
              loadReleaseDate={loadReleaseDate}
              onClose={() => setAskingWhen(false)}
            />,
            document.body
          )}
      </>
    );

  return { cluster, onLongPress: () => setSheet("all"), overlays, markWatched, marking: markingNext };
}

/**
 * The sheet a long press opens, and the dialog the cluster's star does.
 *
 * Built from the overlay pieces every other one uses — the focus trap that
 * inerts the page, the scroll lock, the Escape stack and the exit animation —
 * and drawn like the tab bar's More sheet on a phone: a card inset from the
 * edges with a grab handle, its rows one hairline-separated list.
 */
function CardActionSheet({
  title,
  mode,
  watchlist,
  watched,
  watchedBusy,
  onMarkWatched,
  onOpen,
  onClose,
}: {
  title: CardActionsTitle;
  mode: "all" | "rate";
  watchlist: { member: boolean; busy: boolean; label: string; onToggle: () => void } | null;
  watched: boolean;
  watchedBusy: boolean;
  onMarkWatched: () => void;
  onOpen: (() => void) | undefined;
  onClose: () => void;
}) {
  const { showToast } = useToast();
  const { exiting, requestClose, onExitAnimationEnd } = useExitAnimation(onClose);
  const sheetRef = useFocusTrap<HTMLDivElement>();
  useScrollLock();
  useEscapeKey(requestClose);
  const headingId = useId();
  // The same breakpoint the tab bar hides at: a sheet where the More sheet is
  // one, a dialog where there is a pointer and room.
  const wide = useMediaQuery("(min-width: 640px)");
  // Focus lands on the first action rather than on Close, which leads the
  // header: the trap's default is whatever comes first.
  useEffect(() => {
    sheetRef.current?.querySelector<HTMLElement>("[data-first-action]")?.focus();
  }, [sheetRef]);

  const row =
    "flex min-h-[3.25rem] w-full items-center gap-3 rounded-2xl px-3 text-left text-[1.0625rem] transition-colors duration-fast hover:bg-[var(--surface)] disabled:opacity-50 focus:outline-none focus-visible:ring-2 focus-visible:ring-focus";
  const icon = "h-[1.375rem] w-[1.375rem] flex-none";
  const iconStyle = { color: "rgb(var(--accent-rgb))" } as const;

  return (
    // The scrim is the dialog's parent, as the watch dialog's is, rather than a
    // sibling: the focus trap inerts the dialog's siblings, and an inert scrim
    // cannot be tapped to close. Only a press on the scrim itself closes; the
    // keyboard's way out is Escape and the Close button.
    // eslint-disable-next-line jsx-a11y/click-events-have-key-events, jsx-a11y/no-static-element-interactions
    <div
      className={`overlay-scrim overlay-fade fixed inset-0 z-50 ${exiting ? "overlay-exit" : ""}`}
      onClick={(event) => {
        if (event.target === event.currentTarget) requestClose();
      }}
    >
      <div
        ref={sheetRef}
        role="dialog"
        aria-modal="true"
        aria-labelledby={headingId}
        onAnimationEnd={onExitAnimationEnd}
        className={
          wide
            ? `overlay-dialog absolute left-1/2 top-1/2 w-[calc(100%-2rem)] max-w-sm -translate-x-1/2 -translate-y-1/2 rounded-3xl p-5 shadow-e3 ${exiting ? "overlay-exit" : ""}`
            : `overlay-sheet absolute inset-x-3 bottom-0 rounded-3xl p-2 pt-2.5 shadow-e3 ${exiting ? "overlay-exit" : ""}`
        }
        style={{
          background: "var(--bg-1)",
          border: "0.5px solid var(--border)",
          ...(wide ? {} : { marginBottom: "calc(0.75rem + env(safe-area-inset-bottom))" }),
        }}
      >
        {!wide && (
          <span aria-hidden="true" className="mx-auto mb-2 block h-1 w-9 rounded-full" style={{ background: "var(--border-strong)" }} />
        )}
        <div className={`flex items-start justify-between gap-3 ${wide ? "mb-4" : "px-3 pb-2"}`}>
          <div className="min-w-0">
            <h2 id={headingId} className="truncate text-base font-semibold" style={{ color: "var(--text)" }}>
              {title.name}
            </h2>
            <p className="meta" style={{ color: "var(--text-mute)" }}>
              {kindWord(title.type)}
              {watched && " · Watched"}
              {watchlist?.member && ` · On ${watchlist.label}`}
            </p>
          </div>
          {/* On a phone too: a screen reader has no scrim to tap. */}
          <button
            type="button"
            onClick={requestClose}
            aria-label="Close"
            className="flex h-8 w-8 flex-none items-center justify-center rounded-full hover:opacity-80 focus:outline-none focus-visible:ring-2 focus-visible:ring-focus"
            style={{ color: "var(--text-mute)" }}
          >
            <X aria-hidden="true" className="h-4 w-4" />
          </button>
        </div>
        {mode === "all" && (
          <ul>
            {watchlist && (
              <li className="list-row" style={{ "--list-inset": "3.25rem" } as React.CSSProperties}>
                <button
                  type="button"
                  onClick={watchlist.onToggle}
                  disabled={watchlist.busy}
                  data-first-action=""
                  className={row}
                  style={{ color: "var(--text)" }}
                >
                  {watchlist.member ? (
                    <BookmarkCheck aria-hidden="true" className={icon} style={iconStyle} />
                  ) : (
                    <Bookmark aria-hidden="true" className={icon} style={iconStyle} />
                  )}
                  {watchlist.member ? `Remove from ${watchlist.label}` : `Add to ${watchlist.label}`}
                </button>
              </li>
            )}
            <li className="list-row" style={{ "--list-inset": "3.25rem" } as React.CSSProperties}>
              <button
                type="button"
                onClick={onMarkWatched}
                disabled={watchedBusy}
                data-first-action=""
                className={row}
                style={{ color: "var(--text)" }}
              >
                <Check aria-hidden="true" className={icon} style={iconStyle} strokeWidth={2.5} />
                {title.type === "movie" ? (watched ? "Mark watched again" : "Mark watched") : "Mark next episode watched"}
              </button>
            </li>
            {onOpen && (
              <li className="list-row" style={{ "--list-inset": "3.25rem" } as React.CSSProperties}>
                <button type="button" onClick={onOpen} className={row} style={{ color: "var(--text)" }}>
                  <Info aria-hidden="true" className={icon} style={iconStyle} />
                  Open details
                </button>
              </li>
            )}
          </ul>
        )}
        {/* The title panel's own stars: the same load, the same "pick it again
            to clear", the same scale. */}
        <div className={wide ? "" : "px-3 pb-3 pt-2"}>
          <StarRating
            imdbId={title.imdbId}
            type={title.type}
            onError={(message) => showToast(message, "error")}
          />
        </div>
      </div>
    </div>
  );
}
