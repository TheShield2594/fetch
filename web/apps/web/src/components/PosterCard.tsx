import { useRef, type ReactNode } from "react";
import { BookmarkCheck, Check, Ellipsis } from "lucide-react";
import { Poster } from "./Poster";
import { MyRating } from "./MyRating";
import { formatRating, ratingLabel } from "../utils/rating";
import { openWithTransition } from "../utils/viewTransition";
import { useLongPress } from "../hooks/useLongPress";

/**
 * The poster card: the one way a title is drawn as a poster anywhere in the app.
 *
 * The same title used to change shape on every page — a type badge and a heart
 * on Search, a different badge and a trash can on Lists, an amber disc on
 * Discover, a raw `movie` caption on Stats, and a hand-rolled 7rem button under
 * More Like This. Each was reasonable on its own page and together they made
 * one object look like five.
 *
 * So the card owns the frame *and* the vocabulary, and a page only chooses
 * which named slots to fill:
 *
 *   caption      `title` and `meta` under the frame, always 13px over the
 *                12px meta run, always the same gap.
 *   rating       `{ source: "tmdb" }` is a number with whose it is beside it
 *                ("TMDB 7.8"); `{ source: "mine" }` is the row of stars you
 *                filled in, in the accent. They sit in the same place and never
 *                look alike — a community score and your own are different
 *                facts, and drawing both as an amber badge is how a 4 out of 5
 *                read as worse than a 6 out of 10.
 *   membership   `inLists`: a small bookmark on the art's top-right corner,
 *                and the list names in the accessible name. Not a heart, not a
 *                chip: it is a fact about your library, and it is quiet.
 *   watched      `watched`: a tick in the same corner, before the bookmark,
 *                for a title you have already seen.
 *                The two share one flat tag tucked into the frame's corner, a
 *                label printed on the art rather than a control on top of it.
 *                They used to be 28px dark discs, the shape every real button
 *                over a poster has, and read as something to tap (#1211).
 *   marker       top-left of the art, for the one thing that is about *why*
 *                the card is here — an AI pick, a rank.
 *   progress     along the bottom of the art, where a scrubber would be.
 *   quickAction  bottom-right of the art: the one thing you can do without
 *                opening the title (add to a list).
 *   actions      bottom-left of the art: the quick-action cluster
 *                (`CardQuickActions`), shown on hover or while focus is in
 *                the card, on a device that can hover. `onLongPress` offers
 *                the same set on touch, as a sheet.
 *   cornerAction top-right of the art: the one thing that takes it away
 *                (remove from this list). Replaces the membership mark, which
 *                would only say the obvious on a list's own page.
 *   selection    a select mode's control (the Lists page's checkbox), laid
 *                over the whole card in place of the open button, with
 *                `selected` ringing the frame. While it is there a tap
 *                selects rather than opens.
 *
 * There is no type badge. A coloured MOVIE/SERIES pill over the picture says
 * what the meta run already says quietly; pages that need the kind put it
 * first in `meta`.
 */

export type CardRating = { source: "tmdb" | "mine"; value: number };

export function CardRatingMark({ rating }: { rating: CardRating }) {
  if (rating.source === "mine") return <MyRating rating={rating.value} size={11} />;
  const label = `TMDB: ${ratingLabel(rating.value)}`;
  return (
    <span role="img" aria-label={label} title={label}>
      <span aria-hidden="true">TMDB {formatRating(rating.value)}</span>
    </span>
  );
}

/** The caption's two text styles, exported for the landscape card and the skeletons. */
export const CARD_TITLE = "mt-2 truncate text-footnote font-semibold";
export const CARD_META = "meta truncate";

export function PosterCard({
  poster,
  name,
  onOpen,
  openLabel,
  eager = false,
  sizes,
  hover = true,
  title,
  meta,
  rating,
  inLists,
  watched = false,
  marker,
  progress,
  quickAction,
  actions,
  onLongPress,
  cornerAction,
  selection,
  selected = false,
  note,
  className = "",
  children,
}: {
  poster: string | null | undefined;
  /** Used as the poster's alt text, the caption's title and, by default, the button's label. */
  name: string;
  /** Omit for a card that is not itself a button. */
  onOpen?: (() => void) | undefined;
  /** Defaults to "Open details for <name>". */
  openLabel?: string | undefined;
  eager?: boolean | undefined;
  /** Omit inside a `PosterGrid` or a rail that provides `PosterSizesContext`. */
  sizes?: string | undefined;
  /** The frame lifts slightly on hover. Off for a card inside a dense list. */
  hover?: boolean | undefined;
  /** The caption's first line. Defaults to `name`; `null` draws no caption at all. */
  title?: ReactNode | null | undefined;
  /** The caption's second line: kind, year, episodes — joined with " · " by the caller. */
  meta?: ReactNode | undefined;
  rating?: CardRating | null | undefined;
  /** Names of the lists this title is in. Empty or omitted: no mark. */
  inLists?: readonly string[] | undefined;
  /** Draws the watched tick on the art, and says "Watched" to assistive tech. */
  watched?: boolean | undefined;
  marker?: ReactNode | undefined;
  progress?: ReactNode | undefined;
  /**
   * Controls laid over the art. They land in a box the size of the frame that
   * takes no clicks, so each control has to say `pointer-events-auto` and place
   * itself; the slot only decides the corner.
   */
  quickAction?: ReactNode | undefined;
  /**
   * The hover cluster, in the same click-through overlay as `quickAction`.
   * Hidden at rest, and on a device that cannot hover; see `.card-actions`.
   */
  actions?: ReactNode | undefined;
  /** A touch held on the card. The tap that ends the hold does not also open the title. */
  onLongPress?: (() => void) | undefined;
  cornerAction?: ReactNode | undefined;
  /**
   * A select mode's control, given the whole card to cover. It replaces the
   * open button — pass no `onOpen` alongside it — and has to fill and place
   * itself, as the overlay slots do.
   */
  selection?: ReactNode | undefined;
  /** Rings the frame: the card is part of the current selection. */
  selected?: boolean | undefined;
  /** A third caption line, clamped to two — the reason a recommendation is here. */
  note?: string | undefined;
  /** Extra classes for the outer wrapper — a fixed width, a flex rule. */
  className?: string | undefined;
  /** Anything that hangs off the caption: a quick-add menu. */
  children?: ReactNode | undefined;
}) {
  const listed = !cornerAction && inLists && inLists.length > 0;
  const captionTitle = title === undefined ? name : title;
  const frameRef = useRef<HTMLDivElement>(null);
  const longPress = useLongPress(onLongPress);
  const marked = !cornerAction && (watched || listed);

  return (
    // Four states for a card that opens something: rest, hover (the frame
    // lifts), pressed (`card-pressable` — the frame sinks while the hit button
    // is held) and focus (the ring on the hit button).
    <div className={`group relative rounded-2xl${onOpen ? " card-pressable" : ""} ${className}`.trimEnd()}>
      {/* A real button stretched over the whole card: Enter and Space, and the
          announcement assistive tech expects, for free. `overflow-hidden`
          belongs to the frame below rather than here, so the poster's hover
          scale is clipped without also clipping this button's focus ring. */}
      {onOpen && (
        <button
          type="button"
          // Every caller opens a title, so the tapped art becomes the panel's.
          onClick={(event) => {
            if (longPress.swallowClick(event)) return;
            openWithTransition(frameRef.current, onOpen);
          }}
          {...(onLongPress ? longPress.handlers : {})}
          aria-label={openLabel ?? `Open details for ${name}`}
          className={`card-hit absolute inset-0 z-10 cursor-pointer rounded-2xl focus:outline-none focus-visible:ring-2 focus-visible:ring-focus focus-ring-offset${onLongPress ? " select-none" : ""}`}
          // No image callout or text selection under a held finger: the hold
          // is the card's own gesture.
          style={onLongPress ? { WebkitTouchCallout: "none" } : undefined}
        />
      )}
      <div
        ref={frameRef}
        className={`poster-frame relative aspect-poster overflow-hidden rounded-2xl${hover ? " group-hover:scale-[1.03]" : ""}${selected ? " ring-2 ring-accent-500 ring-offset-2 ring-offset-[var(--bg-0)]" : ""}`}
      >
        <Poster src={poster ?? undefined} alt={name} className="h-full w-full" eager={eager} sizes={sizes} />
        {marker && <div className="absolute left-2 top-2">{marker}</div>}
        {marked && (
          // Decorative: what they say is in the caption's sr-only text.
          // Stands aside while the quick actions show: one of them is the
          // same bookmark, as a button, and two of it read as a mistake.
          // A corner tag rather than discs: flush with the frame's top and
          // right edges, square where it meets them (the frame's own radius
          // clips that corner) and rounded only on the inside one, so it
          // reads as part of the art. The thin dark backing — fixed rather
          // than themed, on artwork of unknown colour — and the icons' own
          // shadow keep it legible on a pale poster.
          <div
            aria-hidden="true"
            data-card-marks=""
            className={`absolute right-0 top-0 flex items-center gap-1.5 rounded-bl-lg py-1.5 pl-2 pr-2.5 text-white transition-opacity duration-fast${quickAction || actions ? " [@media(hover:hover)]:group-hover:opacity-0 group-focus-within:opacity-0" : ""}`}
            style={{ background: "rgba(0,0,0,0.45)" }}
          >
            {watched && (
              <span title="Watched" className="flex">
                <Check className="h-4 w-4 drop-shadow-[0_1px_1px_rgba(0,0,0,0.6)]" strokeWidth={3} />
              </span>
            )}
            {listed && (
              <span title={`In ${inLists.join(", ")}`} className="flex">
                <BookmarkCheck className="h-4 w-4 drop-shadow-[0_1px_1px_rgba(0,0,0,0.6)]" />
              </span>
            )}
          </div>
        )}
        {progress && <div className="absolute inset-x-2 bottom-2">{progress}</div>}
      </div>
      {/* The quick actions under a finger. Holding the card opens the same
          sheet, but nothing says so; this says so, where a phone has no hover
          to reveal the actions the way a mouse does. */}
      {onLongPress && !selection && (
        <div className="pointer-events-none absolute inset-x-0 top-0 z-20 hidden aspect-poster [@media(pointer:coarse)]:block">
          <button
            type="button"
            onClick={onLongPress}
            aria-label={`More for ${name}`}
            aria-haspopup="dialog"
            className={`pointer-events-auto absolute right-0.5 flex h-11 w-11 items-center justify-center rounded-full text-white focus:outline-none focus-visible:ring-2 focus-visible:ring-focus ${progress ? "bottom-5" : "bottom-0.5"}`}
          >
            <span className="flex h-8 w-8 items-center justify-center rounded-full" style={{ background: "rgba(0,0,0,0.55)" }}>
              <Ellipsis aria-hidden="true" className="h-4 w-4" />
            </span>
          </button>
        </div>
      )}
      {selection && <div className="absolute inset-0 z-10">{selection}</div>}
      {(quickAction || cornerAction || actions) && (
        <div className="pointer-events-none absolute inset-x-0 top-0 z-20 aspect-poster">
          {cornerAction && <div className="absolute right-2 top-2">{cornerAction}</div>}
          {/* Inset on both sides and free to wrap, so a larger text size (#1328) can't push the cluster past a narrow card. */}
          {actions && <div className="card-actions absolute bottom-2 left-2 right-2">{actions}</div>}
          {quickAction && <div className="absolute bottom-2 right-2">{quickAction}</div>}
        </div>
      )}
      {children}
      {captionTitle !== null && (
        <>
          <p className={CARD_TITLE} style={{ color: "var(--text)" }}>
            {captionTitle}
          </p>
          {(meta || rating) && (
            <p className={CARD_META} style={{ color: "var(--text-mute)" }}>
              {meta}
              {meta && rating && " · "}
              {rating && <CardRatingMark rating={rating} />}
            </p>
          )}
          {!cornerAction && watched && <span className="sr-only">Watched</span>}
          {listed && <span className="sr-only">In {inLists.join(", ")}</span>}
          {note && (
            <p className="mt-0.5 line-clamp-2 text-2xs italic leading-snug" style={{ color: "var(--text-dim)" }} title={note}>
              {note}
            </p>
          )}
        </>
      )}
    </div>
  );
}

/** The skeleton of one poster card, the same shape the card lands in. */
export function PosterCardSkeleton() {
  return (
    <div aria-hidden="true">
      <div className="skeleton aspect-poster rounded-2xl" />
      <div className="skeleton mt-2 h-3.5 w-3/4 rounded" />
      <div className="skeleton mt-1 h-3 w-1/2 rounded" />
    </div>
  );
}

/**
 * The kind, as the first token of a card's meta run. "Show" and "Film"
 * everywhere — the Shelf said Show, Stats said Series and Search said Movie,
 * three words for two things.
 */
export const kindWord = (type: string): "Show" | "Film" => (type === "movie" ? "Film" : "Show");

/** Parts joined with the separator every meta run uses; empty parts drop out. */
export const metaRun = (...parts: (string | number | null | undefined | false)[]): string =>
  parts
    .filter((part): part is string | number => (typeof part === "string" && part.length > 0) || typeof part === "number")
    .join(" · ");
