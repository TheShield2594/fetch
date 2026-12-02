import { DotSpinner } from "./DotSpinner";
import { lazy, Suspense, useCallback, useEffect, useRef, useState, type ReactNode } from "react";
import { createPortal } from "react-dom";
import { Check, Ellipsis, Play, X } from "lucide-react";
import { useMediaQuery } from "../hooks/useMediaQuery";
import { useOptionalToast } from "../hooks/useToast";
import { rateFromCard, registerCardShortcuts } from "../utils/cardShortcuts";
import type { CardActionsTitle } from "./CardQuickActions";
import { Poster } from "./Poster";
import { openWithTransition } from "../utils/viewTransition";
import { DISPLAY_TITLE } from "./typography";

// Only fetched when a phone opens a card's ⋯, as CardQuickActions does.
const CardActionSheet = lazy(() => import("./CardActionSheet").then((m) => ({ default: m.CardActionSheet })));

/**
 * The landscape card: the other half of the card system, beside `PosterCard`.
 *
 * Where a poster card is a title in a library, this is a title you are part-way
 * through — so the still is the subject, the caption sits on it, and the
 * progress runs along the bottom where a scrubber would. Its slots mirror the
 * poster card's: `eyebrow` and `title` for the caption, `progress`, one
 * `action`, and a `dismiss` in the corner.
 *
 * Two sizes. `rail` is the compact card a row scrolls through; `lead` is the
 * one item a page opens on, drawn large with the same parts at a larger scale
 * rather than a different design.
 *
 * Two buttons rather than one: the card body opens the title, and the trailing
 * disc does the action. They cannot be nested, so the body's hit area is an
 * absolutely positioned button under the caption and the caption is
 * `pointer-events-none` above it, with the action opting back in.
 */

export type LandscapeAction = {
  label: string;
  onClick: () => void;
  busy?: boolean | undefined;
  /**
   * What the action does, drawn. Starting the next episode is a play glyph;
   * finishing the title you are on is a check — a play button there would
   * promise playback the web app can't give.
   */
  icon: "play" | "check";
};

export function LandscapeCard({
  art,
  artIsBackdrop,
  title,
  eyebrow,
  progress,
  onOpen,
  openLabel,
  action,
  dismiss,
  sheetTitle,
  badge,
  size = "rail",
  eager = false,
  className = "",
}: {
  art: string | null | undefined;
  /** A real 16:9 still takes the backdrop ladder; a poster standing in for one keeps the poster ladder. */
  artIsBackdrop: boolean;
  title: string;
  eyebrow?: ReactNode | undefined;
  /** A `ProgressRuler` with `onArt` set. */
  progress?: ReactNode | undefined;
  onOpen: () => void;
  openLabel: string;
  action?: LandscapeAction | undefined;
  dismiss?: { label: string; onClick: () => void } | undefined;
  /**
   * The title, for the sheet a touch screen gets in place of the × (see
   * below). Without it the × stays on the card everywhere.
   */
  sheetTitle?: CardActionsTitle | undefined;
  /**
   * A short word pinned to the top-left of the art, such as "Premiere". It is
   * drawn only: put the same words in `openLabel` where they matter.
   */
  badge?: string | null | undefined;
  size?: "rail" | "lead";
  eager?: boolean | undefined;
  /** Width and layout, which belong to the row the card sits in. */
  className?: string | undefined;
}) {
  const lead = size === "lead";
  const busy = action?.busy ?? false;
  const artRef = useRef<HTMLDivElement>(null);
  // On a touch screen the × sat a thumb's width from the ✓, which is the one
  // thing on the card nobody should hit by accident. There, Remove goes into
  // the card's ⋯ sheet with its other actions.
  const coarse = useMediaQuery("(pointer: coarse)");
  const overflow = coarse && dismiss && sheetTitle ? sheetTitle : null;
  const [sheetOpen, setSheetOpen] = useState(false);

  // The card keys the ⌘K palette lists (utils/cardShortcuts): M is this
  // card's ✓, 1–5 rate its title. There is no watchlist on an Up next card.
  const toast = useOptionalToast();
  const keys = useRef({ action, sheetTitle, toast });
  useEffect(() => {
    keys.current = { action, sheetTitle, toast };
  });
  const rootRef = useCallback((node: HTMLDivElement | null) => {
    if (!node) return;
    return registerCardShortcuts(node, {
      watchlist: null,
      markWatched: () => keys.current.action?.onClick(),
      rate: (stars) => {
        const { sheetTitle: title, toast: t } = keys.current;
        if (title) void rateFromCard(title, stars, t?.showToast ?? null);
      },
    });
  }, []);

  return (
    // Rest, hover (the still eases in and the card lifts), pressed (the card
    // sinks while its body is held) and focus (the inset ring) — the same four
    // states as a poster card. See `.landscape-card` in index.css.
    <div
      ref={rootRef}
      className={`landscape-card card-pressable relative isolate overflow-hidden rounded-2xl ${className}`.trimEnd()}
      style={{ aspectRatio: "16 / 9", background: "var(--surface)" }}
    >
      <div ref={artRef} className="card-art absolute inset-0">
      <Poster
        src={art ?? undefined}
        alt=""
        className="absolute inset-0 h-full w-full"
        eager={eager}
        sizes={lead ? "(min-width: 1024px) 480px, 100vw" : "240px"}
        variant={artIsBackdrop ? "backdrop" : "poster"}
      />
      </div>
      {/* The scrim starts part-way down rather than at the top: a caption needs
          a floor under it, and darkening the whole frame to get one takes the
          picture down with it. The lead's caption is taller, so its scrim
          starts higher. */}
      <div
        aria-hidden="true"
        className="absolute inset-0"
        style={{
          background: `linear-gradient(180deg, rgba(0,0,0,0) ${lead ? 25 : 35}%, rgba(0,0,0,0.8) 100%)`,
        }}
      />
      <button
        type="button"
        onClick={() => openWithTransition(artRef.current, onOpen)}
        aria-label={openLabel}
        className="card-hit absolute inset-0 h-full w-full rounded-2xl focus:outline-none focus-visible:ring-2 focus-visible:ring-focus focus-visible:ring-inset"
      />
      <div
        className={`pointer-events-none absolute flex items-end ${lead ? "inset-x-5 bottom-5 gap-4" : "inset-x-3 bottom-3 gap-2.5"}`}
      >
        <div className="min-w-0 flex-1">
          {eyebrow && (
            <p className="eyebrow truncate" style={{ color: "rgba(255,255,255,0.72)" }}>
              {eyebrow}
            </p>
          )}
          {/* Two lines before an ellipsis: "The Lord of the Rings: The Rings of
              Po…" was cut on one line where a second would fit. The lead is
              the Shelf's one display-rank element, capped from `lg` where it
              shares the row with the rail. */}
          <p
            className={`line-clamp-2 text-white ${lead ? `mt-1 ${DISPLAY_TITLE} lg:text-display-cap` : "mt-0.5 text-callout font-bold leading-snug"}`}
          >
            {title}
          </p>
          {progress && <div className={lead ? "mt-3 max-w-[16rem]" : "mt-2 max-w-[10rem]"}>{progress}</div>}
        </div>
        {action && (
          <button
            type="button"
            onClick={action.onClick}
            disabled={busy}
            aria-label={action.label}
            title={action.label}
            className={`tap-target pointer-events-auto flex flex-none items-center justify-center rounded-full transition-transform duration-fast active:scale-95 disabled:opacity-50 focus:outline-none focus-visible:ring-2 focus-visible:ring-focus ${lead ? "h-12 w-12" : "h-9 w-9"}`}
            // White rather than the accent: it sits on artwork of unknown
            // colour, and white is the only fill legible over all of it.
            style={{ background: "var(--on-art)", color: "var(--on-art-ink)" }}
          >
            {busy ? (
              <DotSpinner size={lead ? 20 : 16} />
            ) : action.icon === "check" ? (
              <Check className={lead ? "h-5 w-5" : "h-4 w-4"} strokeWidth={2.5} />
            ) : (
              // Nudged right by a pixel: a triangle's optical centre sits left
              // of its bounding box.
              <Play className={`${lead ? "h-5 w-5" : "h-4 w-4"} translate-x-[1px] fill-current`} />
            )}
          </button>
        )}
      </div>
      {badge && (
        <span
          aria-hidden="true"
          className={`pointer-events-none absolute rounded-full bg-accent-500 font-semibold text-accent-on shadow-e1 ${lead ? "left-4 top-4 px-3 py-1 text-xs" : "left-2.5 top-2.5 px-2 py-0.5 text-2xs"}`}
        >
          {badge}
        </span>
      )}
      {overflow && (
        <button
          type="button"
          onClick={() => setSheetOpen(true)}
          aria-label={`More for ${title}`}
          aria-haspopup="dialog"
          className="absolute right-1.5 top-1.5 flex h-11 w-11 items-center justify-center rounded-full text-white focus:outline-none focus-visible:ring-2 focus-visible:ring-focus"
        >
          <span className="flex h-8 w-8 items-center justify-center rounded-full" style={{ background: "rgba(0,0,0,0.55)" }}>
            <Ellipsis aria-hidden="true" className="h-4 w-4" />
          </span>
        </button>
      )}
      {overflow &&
        sheetOpen &&
        createPortal(
          <Suspense fallback={null}>
            <CardActionSheet
              title={overflow}
              mode="all"
              watchlist={null}
              watched={false}
              watchedBusy={busy}
              onMarkWatched={
                action
                  ? () => {
                      setSheetOpen(false);
                      action.onClick();
                    }
                  : undefined
              }
              onOpen={() => {
                setSheetOpen(false);
                onOpen();
              }}
              remove={{
                label: "Remove from Up next",
                onRemove: () => {
                  setSheetOpen(false);
                  dismiss?.onClick();
                },
              }}
              onClose={() => setSheetOpen(false)}
            />
          </Suspense>,
          document.body,
        )}
      {dismiss && !overflow && (
        <button
          type="button"
          onClick={dismiss.onClick}
          disabled={busy}
          aria-label={dismiss.label}
          title={dismiss.label}
          // Top-right and quiet: the action nobody should hit by accident sits
          // away from the one they came for.
          className="absolute right-2.5 top-2.5 flex h-8 w-8 items-center justify-center rounded-full text-white transition-colors duration-fast hover:bg-black/70 disabled:opacity-50 focus:outline-none focus-visible:ring-2 focus-visible:ring-focus"
          style={{ background: "rgba(0,0,0,0.55)" }}
        >
          <X className="h-4 w-4" />
        </button>
      )}
    </div>
  );
}
