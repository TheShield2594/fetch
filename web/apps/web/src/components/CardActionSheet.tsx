import { useEffect, useId } from "react";
import { Bookmark, BookmarkCheck, Check, CircleMinus, Info, X } from "lucide-react";
import { useToast } from "../hooks/useToast";
import { useFocusTrap } from "../hooks/useFocusTrap";
import { useScrollLock } from "../hooks/useScrollLock";
import { useEscapeKey } from "../hooks/useEscapeKey";
import { useExitAnimation } from "../hooks/useExitAnimation";
import { useMediaQuery } from "../hooks/useMediaQuery";
import { StarRating } from "./media-detail/RatingsSection";
import type { CardActionsTitle } from "./CardQuickActions";
import { kindWord } from "./PosterCard";

// Loaded only when a sheet is first opened (see `CardQuickActions`): the stars
// and the overlay plumbing would otherwise ride in the Shelf's first load.
/**
 * The sheet a long press opens, and the dialog the cluster's star does.
 *
 * Built from the overlay pieces every other one uses — the focus trap that
 * inerts the page, the scroll lock, the Escape stack and the exit animation —
 * and drawn like the tab bar's More sheet on a phone: a card inset from the
 * edges with a grab handle, its rows one hairline-separated list.
 */
export function CardActionSheet({
  title,
  mode,
  watchlist,
  watched,
  watchedBusy,
  onMarkWatched,
  onOpen,
  remove,
  onClose,
}: {
  title: CardActionsTitle;
  mode: "all" | "rate";
  watchlist: { member: boolean; busy: boolean; label: string; onToggle: () => void } | null;
  watched: boolean;
  watchedBusy: boolean;
  /** Absent where there is nothing to mark (a show with no next episode known). */
  onMarkWatched: (() => void) | undefined;
  onOpen: (() => void) | undefined;
  /**
   * Taking the title off a row without logging anything, such as Up next's
   * Remove. On a phone it lives here rather than as a × on the card, a
   * thumb's width from the card's ✓.
   */
  remove?: { label: string; onRemove: () => void } | undefined;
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
    "flex min-h-[3.25rem] w-full items-center gap-3 rounded-2xl px-3 text-left text-headline transition-colors duration-fast hover:bg-[var(--surface)] disabled:opacity-50 focus:outline-none focus-visible:ring-2 focus-visible:ring-focus";
  const icon = "h-[1.375rem] w-[1.375rem] flex-none";
  // Neutral, like the More sheet's: red is kept for go, focus and here.
  const iconStyle = { color: "var(--text-dim)" } as const;

  return (
    // The scrim is the dialog's parent, as the watch dialog's is, rather than a
    // sibling: the focus trap inerts the dialog's siblings, and an inert scrim
    // cannot be tapped to close. Only a press on the scrim itself closes; the
    // keyboard's way out is Escape and the Close button.
    // eslint-disable-next-line jsx-a11y/click-events-have-key-events, jsx-a11y/no-static-element-interactions
    <div
      className={`overlay-scrim overlay-fade fixed inset-0 z-overlay ${exiting ? "overlay-exit" : ""}`}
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
              {watchlist?.member && ` · In ${watchlist.label}`}
            </p>
          </div>
          {/* On a phone too: a screen reader has no scrim to tap. */}
          <button
            type="button"
            onClick={requestClose}
            aria-label="Close"
            className="tap-target flex h-8 w-8 flex-none items-center justify-center rounded-full hover:opacity-80 focus:outline-none focus-visible:ring-2 focus-visible:ring-focus"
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
            {onMarkWatched && (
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
            )}
            {onOpen && (
              <li className="list-row" style={{ "--list-inset": "3.25rem" } as React.CSSProperties}>
                <button type="button" onClick={onOpen} className={row} style={{ color: "var(--text)" }}>
                  <Info aria-hidden="true" className={icon} style={iconStyle} />
                  Open details
                </button>
              </li>
            )}
            {remove && (
              <li className="list-row" style={{ "--list-inset": "3.25rem" } as React.CSSProperties}>
                <button
                  type="button"
                  onClick={remove.onRemove}
                  className={row}
                  style={{ color: "var(--text)" }}
                >
                  <CircleMinus aria-hidden="true" className={icon} style={{ color: "var(--text-mute)" }} />
                  {remove.label}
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
