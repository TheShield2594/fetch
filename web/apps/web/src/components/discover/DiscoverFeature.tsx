import { useCallback, useEffect, useRef, useState, useSyncExternalStore } from "react";
import { DotSpinner } from "../DotSpinner";
import { Bookmark, BookmarkCheck, Info, Pause, Play } from "lucide-react";
import { DISPLAY_TITLE } from "../typography";
import type { TrendingMeta, WatchProvider } from "../../api";
import { Poster } from "../Poster";
import { metaRun, kindWord } from "../PosterCard";
import { formatRating } from "../../utils/rating";
import { useReducedMotion } from "../../hooks/useMotionPreference";
import { HERO_BACKDROP_SIZES } from "./hero";

/**
 * Discover's lead: a few titles the viewer has not seen, drawn large, one at a
 * time.
 *
 * It used to be a 300px band across the top of the page holding the show the
 * viewer was already in the middle of — a face cropped at the eyebrows, a
 * small title in the corner, and the one thing on the page they already knew
 * about. A discovery page leads with a discovery: roughly half to
 * three-fifths of the screen, so the backdrop is a picture rather than a
 * strip, and the title at the size of the thing it is.
 *
 * One title was one chance (#1083): it now crossfades through the handful the
 * page hands it, with a dot for each. It holds still while a mouse is over it
 * or focus is inside it, while the tab is hidden, and — under
 * prefers-reduced-motion — altogether, leaving the dots and a swipe to move it.
 * The pause button beside the dots stops it for good: hovering and focus only
 * hold it, and a finger can do neither (WCAG 2.2.2).
 *
 * Each slide opens its title, from the art or its Details button, and its
 * other button puts it on the watchlist (#1084). The slide on show also says
 * where it streams, asked for that slide alone and only once it is shown.
 * Everything on the art is white over a fixed dark scrim — not a theme colour,
 * which on the light theme is a cream that vanishes into a bright still.
 */

export type FeatureWatchlist = {
  state: "idle" | "busy" | "added";
  onAdd: () => void;
};

/** How long each title holds before the next fades in. */
export const FEATURE_ROTATE_MS = 7000;
/** The crossfade, as `duration-700` on the slide. */
const FEATURE_FADE_MS = 700;

/** How many services the slide on show names. */
const FEATURE_PROVIDERS_MAX = 3;

/** How far a finger has to travel sideways before it counts as a swipe. */
const SWIPE_MIN_PX = 40;

// Dark from the floor up and from the reading edge across: the title and the
// paragraph under it need a floor, and the picture still needs its middle.
const FEATURE_SCRIM =
  "linear-gradient(to top, rgba(0,0,0,0.88) 0%, rgba(0,0,0,0.55) 32%, rgba(0,0,0,0) 65%), linear-gradient(to right, rgba(0,0,0,0.55) 0%, rgba(0,0,0,0) 55%)";

const ON_ART_DIM = "rgba(255,255,255,0.78)";

/** The lead's buttons, which opt back in to the pointer over the open target. */
const FEATURE_BUTTON =
  "pointer-events-auto inline-flex min-h-11 items-center gap-2 rounded-full px-5 text-sm font-semibold transition-transform duration-fast active:scale-[0.97] focus:outline-none focus-visible:ring-2 focus-visible:ring-focus focus-ring-offset";

/** The second button: an outline over a translucent fill, as on the Shelf's hero. */

/** A service the slide on show streams on: quieter than the buttons below it. */
const PROVIDER_CHIP_STYLE = {
  background: "rgba(255,255,255,0.14)",
  color: "rgba(255,255,255,0.9)",
} as const;

function subscribeVisibility(onChange: () => void) {
  document.addEventListener("visibilitychange", onChange);
  return () => document.removeEventListener("visibilitychange", onChange);
}
const readHidden = () => document.visibilityState === "hidden";

/** Whether the tab is in the background, where nobody is watching it turn. */
function useDocumentHidden(): boolean {
  return useSyncExternalStore(subscribeVisibility, readHidden, () => false);
}

export function DiscoverFeature<T extends TrendingMeta>({
  items,
  reasonFor,
  onOpen,
  watchlistFor,
  providersFor,
}: {
  /** The titles to rotate through, in order. Chosen once by the page. */
  items: readonly T[];
  /** Why this title — "Trending this week", "Because you watched Dark". Said above the title. */
  reasonFor: (item: T) => string;
  onOpen: (item: T) => void;
  /** Null when the profile has no watchlist to add to. */
  watchlistFor: (item: T) => FeatureWatchlist | null;
  /**
   * Where a title streams, flat-rate and free. Asked only for the slide on
   * show, and cancelled through `signal` when it stops being shown. Omitted,
   * no slide names any.
   */
  providersFor?: ((item: T, signal: AbortSignal) => Promise<readonly WatchProvider[]>) | undefined;
}) {
  const count = items.length;
  const [active, setActive] = useState(0);
  // The slide that was showing before `active`, kept opaque underneath while
  // the new one fades in over it — two half-transparent slides would let the
  // card's black through and dim the middle of every crossfade.
  const [previous, setPrevious] = useState<number | null>(null);
  // Slides whose art has been asked for. Every slide is in the DOM from the
  // start, but a hidden backdrop still downloads, so each one's art waits until
  // it is shown or is next in line.
  const [visited, setVisited] = useState<ReadonlySet<number>>(() => new Set([0]));
  const [hovered, setHovered] = useState(false);
  const [focusedWithin, setFocusedWithin] = useState(false);
  const [stopped, setStopped] = useState(false);
  const hidden = useDocumentHidden();
  const reduceMotion = useReducedMotion();

  const index = Math.min(active, Math.max(count - 1, 0));
  const autoAdvance = count > 1 && !reduceMotion;
  const paused = stopped || hovered || focusedWithin || hidden;
  const upNext = count > 1 ? (index + 1) % count : index;

  // Where each title streams, by id, once asked: a slide shown again names its
  // services at once rather than asking twice. A failure is kept as none, so
  // a rotation never retries it every seven seconds.
  const [providers, setProviders] = useState<ReadonlyMap<string, readonly WatchProvider[]>>(() => new Map());
  const shownItem = items[index];
  const shownId = shownItem?.id ?? null;
  const shownKnown = shownId !== null && providers.has(shownId);
  const providersForRef = useRef(providersFor);
  useEffect(() => {
    providersForRef.current = providersFor;
  });
  useEffect(() => {
    const ask = providersForRef.current;
    if (!ask || !shownItem || shownKnown) return;
    const controller = new AbortController();
    const remember = (list: readonly WatchProvider[]) =>
      setProviders((prev) => new Map(prev).set(shownItem.id, list));
    ask(shownItem, controller.signal).then(
      (list) => {
        if (!controller.signal.aborted) remember(list);
      },
      () => {
        if (!controller.signal.aborted) remember([]);
      }
    );
    // Moving on mid-request drops it: nothing is asked for a slide not shown.
    return () => controller.abort();
  }, [shownItem, shownKnown]);

  const show = useCallback(
    (target: number) => {
      if (count === 0) return;
      const next = ((target % count) + count) % count;
      if (next === index) return;
      setPrevious(index);
      setActive(next);
      setVisited((prev) => (prev.has(next) ? prev : new Set(prev).add(next)));
    },
    [count, index]
  );

  // Once the fade is over, the outgoing slide goes back to hidden, so showing
  // it again fades it in rather than cutting to it (its opacity would
  // otherwise already be 1, and a transition only runs on a change).
  useEffect(() => {
    if (previous === null) return;
    const id = window.setTimeout(() => setPrevious(null), FEATURE_FADE_MS);
    return () => window.clearTimeout(id);
  }, [previous, index]);

  // A fresh timer per slide, so a dot or a swipe gives the title it lands on
  // the full interval rather than whatever was left of the last one's.
  useEffect(() => {
    if (!autoAdvance || paused) return;
    const id = window.setTimeout(() => show(index + 1), FEATURE_ROTATE_MS);
    return () => window.clearTimeout(id);
  }, [autoAdvance, paused, index, show]);

  // Hover, focus and swipes are listened for on the element rather than
  // through props: the card is a region, not a control, and the touch
  // listeners can be passive — a vertical drag over the card is the page
  // scrolling, and must never wait on this.
  const step = useRef((delta: number) => show(index + delta));
  useEffect(() => {
    step.current = (delta: number) => show(index + delta);
  });
  const sectionRef = useRef<HTMLElement>(null);
  const hasItems = count > 0;
  useEffect(() => {
    const el = sectionRef.current;
    if (!el) return;
    // A mouse only: a tap also sends pointerenter, and nothing would send the
    // leave until the next tap somewhere else.
    const onEnter = (e: PointerEvent) => {
      if (e.pointerType === "mouse") setHovered(true);
    };
    const onLeave = () => setHovered(false);
    const onFocusIn = () => setFocusedWithin(true);
    const onFocusOut = (e: FocusEvent) => {
      if (!el.contains(e.relatedTarget as Node | null)) setFocusedWithin(false);
    };
    let start: { x: number; y: number } | null = null;
    const onTouchStart = (e: TouchEvent) => {
      const t = e.touches[0];
      start = t ? { x: t.clientX, y: t.clientY } : null;
    };
    const onTouchEnd = (e: TouchEvent) => {
      const from = start;
      start = null;
      const t = e.changedTouches[0];
      if (!from || !t) return;
      const dx = t.clientX - from.x;
      const dy = t.clientY - from.y;
      // Mostly sideways and far enough: anything else is a scroll or a tap.
      if (Math.abs(dx) < SWIPE_MIN_PX || Math.abs(dx) <= Math.abs(dy)) return;
      step.current(dx < 0 ? 1 : -1);
    };
    el.addEventListener("pointerenter", onEnter);
    el.addEventListener("pointerleave", onLeave);
    el.addEventListener("focusin", onFocusIn);
    el.addEventListener("focusout", onFocusOut);
    el.addEventListener("touchstart", onTouchStart, { passive: true });
    el.addEventListener("touchend", onTouchEnd, { passive: true });
    return () => {
      el.removeEventListener("pointerenter", onEnter);
      el.removeEventListener("pointerleave", onLeave);
      el.removeEventListener("focusin", onFocusIn);
      el.removeEventListener("focusout", onFocusOut);
      el.removeEventListener("touchstart", onTouchStart);
      el.removeEventListener("touchend", onTouchEnd);
    };
  }, [hasItems]);

  if (count === 0) return null;

  return (
    <section
      ref={sectionRef}
      aria-label="Featured"
      aria-roledescription={count > 1 ? "carousel" : undefined}
      // Quiet while it turns by itself; a title picked by hand is announced.
      aria-live={autoAdvance && !paused ? "off" : "polite"}
      className="relative isolate grid min-h-[26rem] touch-pan-y touch-pinch-zoom overflow-hidden rounded-3xl sm:min-h-[50vh] lg:min-h-[min(60vh,42rem)] [background:var(--art-placeholder)]"
    >
      {items.map((item, i) => (
        <FeatureSlide
          key={item.id}
          item={item}
          position={i}
          count={count}
          state={i === index ? "active" : i === previous ? "leaving" : "hidden"}
          showArt={visited.has(i) || i === upNext}
          reason={reasonFor(item)}
          onOpen={() => onOpen(item)}
          watchlist={watchlistFor(item)}
          providers={i === index ? (providers.get(item.id) ?? []).slice(0, FEATURE_PROVIDERS_MAX) : []}
        />
      ))}

      {count > 1 && (
        // Bottom-left under the caption on a phone, where the caption leaves
        // room for them; the far corner from the reading edge from `sm` up.
        <div
          role="group"
          aria-label="Choose a featured title"
          className="absolute bottom-3 left-3 z-10 flex items-center sm:bottom-6 sm:left-auto sm:right-6"
        >
          {!reduceMotion && (
            <button
              type="button"
              onClick={() => setStopped((s) => !s)}
              aria-label={stopped ? "Resume changing titles" : "Pause changing titles"}
              className="grid h-8 w-8 place-items-center rounded-full focus:outline-none focus-visible:ring-2 focus-visible:ring-focus text-[color:var(--on-art-text)]"
            >
              {stopped ? <Play aria-hidden="true" size={14} /> : <Pause aria-hidden="true" size={14} />}
            </button>
          )}
          {items.map((item, i) => {
            const current = i === index;
            return (
              <button
                key={item.id}
                type="button"
                onClick={() => show(i)}
                aria-label={`Show ${item.name}, ${i + 1} of ${count}`}
                aria-current={current ? "true" : undefined}
                className="group grid h-8 min-w-8 place-items-center rounded-full focus:outline-none focus-visible:ring-2 focus-visible:ring-focus"
              >
                <span
                  aria-hidden="true"
                  className={`block h-1.5 rounded-full transition-[width,opacity] duration-base ease-settle ${
                    current ? "w-5 opacity-95" : "w-1.5 opacity-50 group-hover:opacity-80"
                  } [background:var(--on-art-text)]`}
                />
              </button>
            );
          })}
        </div>
      )}
    </section>
  );
}

function FeatureSlide({
  item,
  position,
  count,
  state,
  showArt,
  reason,
  onOpen,
  watchlist,
  providers,
}: {
  item: TrendingMeta;
  position: number;
  count: number;
  state: "active" | "leaving" | "hidden";
  showArt: boolean;
  reason: string;
  onOpen: () => void;
  watchlist: FeatureWatchlist | null;
  /** Where it streams: the slide on show only, and nothing until known. */
  providers: readonly WatchProvider[];
}) {
  const art = item.background ?? item.poster;
  const isBackdrop = Boolean(item.background);
  const genres = item.genres?.slice(0, 2).join(", ");
  const rating = item.rating != null && item.rating > 0 ? `TMDB ${formatRating(item.rating)}` : null;
  const meta = metaRun(kindWord(item.type), item.year, genres || null, rating);
  const isActive = state === "active";
  const titleId = `discover-feature-title-${position}`;

  return (
    // Every slide sits in the one grid cell, so the card is as tall as its
    // tallest caption and the slides stack without leaving the flow. Only the
    // incoming slide eases — it fades in over the outgoing one, which stays
    // opaque beneath it — and the reduced-motion rule in index.css collapses
    // that fade to a cut.
    <div
      role={count > 1 ? "group" : undefined}
      aria-roledescription={count > 1 ? "slide" : undefined}
      aria-labelledby={titleId}
      aria-hidden={isActive ? undefined : true}
      inert={!isActive}
      className={`feature-slide card-pressable relative col-start-1 row-start-1 flex flex-col justify-end ${
        isActive ? "transition-opacity duration-700 ease-in-out" : ""
      }`}
      style={{ opacity: state === "hidden" ? 0 : 1, zIndex: isActive ? 2 : state === "leaving" ? 1 : 0 }}
    >
      {/* The art in a `.card-art`, which is what the press and hover rules
          in index.css scale (#1085). */}
      {showArt && (
        <div className="card-art absolute inset-0 overflow-hidden">
          <Poster
            src={art}
            alt=""
            variant={isBackdrop ? "backdrop" : "poster"}
            eager={position === 0}
            lead={position === 0}
            sizes={HERO_BACKDROP_SIZES}
            className="absolute inset-0 h-full w-full"
          />
        </div>
      )}
      <div aria-hidden="true" className="absolute inset-0" style={{ background: FEATURE_SCRIM }} />
      {/* The card's open target, under the caption. The caption is
          pointer-events-none above it and its buttons opt back in,
          because a button can't sit inside another button. */}
      <button
        type="button"
        onClick={onOpen}
        aria-label={`Open details for ${item.name}`}
        className="card-hit absolute inset-0 h-full w-full rounded-3xl focus:outline-none focus-visible:ring-2 focus-visible:ring-focus focus-visible:ring-inset"
      />
      {/* Room at the foot for the dots on a phone, which sit under the caption there. */}
      <div className={`pointer-events-none relative z-10 max-w-2xl p-5 sm:p-8 ${count > 1 ? "pb-12" : ""}`}>
        {/* Two lines at most: an AI pick's reason is a sentence, not a label. */}
        <p className="eyebrow line-clamp-2" style={{ color: ON_ART_DIM }}>
          {reason}
        </p>
        <h2 id={titleId} className={`mt-1.5 text-white ${DISPLAY_TITLE}`}>
          {item.name}
        </h2>
        {meta && (
          <p className="meta-row mt-2" style={{ color: ON_ART_DIM }}>
            {meta}
          </p>
        )}
        {providers.length > 0 && (
          <ul aria-label="Where to watch" className="mt-3 flex flex-wrap gap-2">
            {providers.map((p) => (
              <li
                key={p.id}
                className="flex items-center gap-1.5 rounded-full px-2.5 py-1 text-xs font-medium"
                style={PROVIDER_CHIP_STYLE}
              >
                {p.logo && <img src={p.logo} alt="" className="h-4 w-4 rounded" loading="lazy" decoding="async" />}
                {p.name}
              </li>
            ))}
          </ul>
        )}
        {/* Not below `sm`: on a phone the title, the facts and the button are
            what fit over the art, and three clamped lines pushed the card past
            most of the first screen. */}
        {item.description && (
          <p
            className="mt-3 hidden max-w-xl text-callout leading-relaxed sm:line-clamp-3"
            style={{ color: "rgba(255,255,255,0.86)" }}
          >
            {item.description}
          </p>
        )}
        <div className="mt-5 flex flex-wrap items-center gap-3">
          {watchlist && (
            <button
              type="button"
              onClick={watchlist.onAdd}
              disabled={watchlist.state !== "idle"}
              className={`${FEATURE_BUTTON} disabled:cursor-default [background:var(--on-art)] [color:var(--on-art-ink)]`}
              // White on the art, as the landscape card's action is: it is the
              // one fill legible over a still of any colour.
            >
              {watchlist.state === "busy" ? (
                <DotSpinner size={16} />
              ) : watchlist.state === "added" ? (
                <BookmarkCheck aria-hidden="true" className="h-4 w-4" />
              ) : (
                <Bookmark aria-hidden="true" className="h-4 w-4" />
              )}
              {watchlist.state === "added" ? "On your Watchlist" : "Add to Watchlist"}
            </button>
          )}
          {/* The art opens the title too, but nothing says so: this does, and
              is a Tab stop of its own (#1084). Shown with or without a
              watchlist, as the Shelf's hero shows its "Open details". */}
          <button type="button" onClick={onOpen} className={`${FEATURE_BUTTON} [color:var(--on-art-text)]`} style={{ background: "rgba(255,255,255,0.14)", border: "1px solid rgba(255,255,255,0.32)" }}>
            <Info aria-hidden="true" className="h-4 w-4" />
            Details
          </button>
        </div>
      </div>
    </div>
  );
}
