import type { ReactNode } from "react";
import { Check, Info, Play, RotateCw, X } from "lucide-react";
import { Poster } from "./Poster";
import { DotNumber } from "./DotNumber";
import { ProgressRuler } from "./ProgressRuler";
import { DISPLAY_TITLE } from "./typography";
import { HERO_BACKDROP_SIZES } from "./discover/hero";
import type { ShelfRuler } from "../pages/shelf";

/*
 * The Shelf's hero: the one thing to do next, across the full width of the
 * page.
 *
 * The page used to open on a text title and a segmented control, then a 16:9
 * card capped at half the width beside a rail — the lead of Up next, drawn
 * only a little larger than the cards after it. This is that lead promoted to
 * a band: the backdrop as a picture rather than a thumbnail, where you are in
 * it ("S3 E4 · 42 min left"), the ruler, and the two things you came to do —
 * mark it watched, or open it.
 *
 * With nothing in progress the band still leads, with the next best answer the
 * page already has: a title from the watchlist, or the next thing airing. A
 * Shelf that opens on a poster grid has no entry point at all.
 *
 * Everything on the art is white over a fixed dark scrim, as on Discover's
 * lead: a theme colour (the light theme's cream) vanishes into a bright still.
 * The only motion is the slide a new lead arrives with (`card-advance`, keyed
 * by the caller), which the reduced-motion block collapses.
 */

// Dark from the floor up and from the reading edge across; the picture keeps
// its upper right. The same ramp as Discover's lead, a little firmer on the
// left because this band is shorter and the caption fills more of it.
const SHELF_HERO_SCRIM =
  "linear-gradient(to top, rgba(0,0,0,0.9) 0%, rgba(0,0,0,0.6) 38%, rgba(0,0,0,0.1) 75%), linear-gradient(to right, rgba(0,0,0,0.6) 0%, rgba(0,0,0,0) 60%)";

/** White fills: the one fill legible over a still of any colour. */
const PRIMARY_STYLE = { background: "var(--on-art)", color: "var(--on-art-ink)" } as const;
const SECONDARY_STYLE = {
  background: "rgba(255,255,255,0.14)",
  color: "var(--on-art-text)",
  border: "1px solid rgba(255,255,255,0.32)",
} as const;
const BUTTON =
  "pointer-events-auto inline-flex min-h-11 items-center gap-2 rounded-full px-5 text-sm font-semibold transition-transform duration-fast active:scale-[0.97] disabled:opacity-60 focus:outline-none focus-visible:ring-2 focus-visible:ring-focus focus-ring-offset";

export type ShelfHeroAction = {
  /** What the button says on screen — "Mark watched". */
  text: string;
  /** Its full name, where the text alone would not say which episode. */
  label?: string | undefined;
  onClick: () => void;
  busy?: boolean | undefined;
  icon: "check" | "play";
};

export function ShelfHero({
  kicker,
  kickerId,
  title,
  art,
  artIsBackdrop,
  meta,
  ruler,
  action,
  onDetails,
  dismiss,
  eager = true,
  className = "",
}: {
  /** Why this is the lead — "Up next", "From your watchlist", "Airing next". A heading: the band's section is named by it. */
  kicker: ReactNode;
  kickerId: string;
  title: string;
  art: string | null | undefined;
  artIsBackdrop: boolean;
  /** Where you are in it, or what it is: "S3 E4 · 42 min left". */
  meta?: string | null | undefined;
  ruler?: ShelfRuler | null | undefined;
  action?: ShelfHeroAction | undefined;
  onDetails: () => void;
  dismiss?: { label: string; onClick: () => void } | undefined;
  eager?: boolean | undefined;
  className?: string | undefined;
}) {
  const busy = action?.busy ?? false;
  return (
    <div
      className={`relative isolate flex min-h-[17rem] flex-col justify-end overflow-hidden rounded-3xl shadow-e1 sm:min-h-[19rem] lg:min-h-[21rem] ${className}`.trimEnd()}
      style={{ background: "var(--art-placeholder)" }}
    >
      <Poster
        src={art ?? undefined}
        alt=""
        variant={artIsBackdrop ? "backdrop" : "poster"}
        eager={eager}
        sizes={HERO_BACKDROP_SIZES}
        className="absolute inset-0 h-full w-full"
      />
      <div aria-hidden="true" className="absolute inset-0" style={{ background: SHELF_HERO_SCRIM }} />
      <div className="relative z-10 max-w-2xl p-5 sm:p-8">
        <h2 id={kickerId} className="eyebrow" style={{ color: "rgba(255,255,255,0.78)" }}>
          {kicker}
        </h2>
        <p className={`mt-1.5 line-clamp-2 text-white ${DISPLAY_TITLE}`}>{title}</p>
        {meta && (
          <p className="meta-row mt-2" style={{ color: "rgba(255,255,255,0.82)" }}>
            {meta}
          </p>
        )}
        {ruler && (
          <div className="mt-3 flex max-w-[24rem] items-center gap-3">
            {/* Episodes as a count in the wordmark's dots, "4/8": the one
                number on the Shelf that is the reason to open it. The
                ruler's label already says it, so the dots aren't spoken. */}
            {ruler.discrete && (
              <DotNumber
                value={`${Math.min(Math.max(Math.floor(ruler.value), 0), ruler.total)}/${ruler.total}`}
                spoken={false}
                className="flex-none text-base text-white"
              />
            )}
            <div className="min-w-0 flex-1">
              <ProgressRuler
                value={ruler.value}
                total={ruler.total}
                partial={ruler.partial}
                discrete={ruler.discrete}
                label={ruler.label}
                onArt
              />
            </div>
          </div>
        )}
        <div className="mt-5 flex flex-wrap items-center gap-2">
          {action && (
            <button
              type="button"
              onClick={action.onClick}
              disabled={busy}
              aria-label={action.label}
              className={BUTTON}
              style={PRIMARY_STYLE}
            >
              {busy ? (
                <RotateCw aria-hidden="true" className="h-4 w-4 animate-spin" />
              ) : action.icon === "check" ? (
                <Check aria-hidden="true" className="h-4 w-4" strokeWidth={2.5} />
              ) : (
                <Play aria-hidden="true" className="h-4 w-4 translate-x-[1px] fill-current" />
              )}
              {action.text}
            </button>
          )}
          <button
            type="button"
            onClick={onDetails}
            aria-label={`Open details for ${title}`}
            className={BUTTON}
            style={SECONDARY_STYLE}
          >
            <Info aria-hidden="true" className="h-4 w-4" />
            Open details
          </button>
        </div>
      </div>
      {dismiss && (
        <button
          type="button"
          onClick={dismiss.onClick}
          disabled={busy}
          aria-label={dismiss.label}
          title={dismiss.label}
          // Top-right and quiet, as on the card it grew from: the action
          // nobody should hit by accident sits away from the one they came for.
          className="absolute right-3 top-3 z-10 flex h-9 w-9 items-center justify-center rounded-full text-white transition-colors duration-fast hover:bg-black/70 disabled:opacity-50 focus:outline-none focus-visible:ring-2 focus-visible:ring-focus"
          style={{ background: "rgba(0,0,0,0.55)" }}
        >
          <X aria-hidden="true" className="h-4 w-4" />
        </button>
      )}
    </div>
  );
}
