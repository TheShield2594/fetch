import { useEffect, useMemo, useRef, useState, type RefObject } from "react";
import { DOT_RADIUS, DOT_ROWS, dotGrid } from "../components/dotMatrix";
import {
  drawMosaic,
  fitCanvas,
  RIPPLE_MS,
  sampleMosaic,
  TextDisplay,
  type Rgb,
  type Ripple,
} from "./landingDisplay";

/*
 * The front page's moving parts: the canvas dot display, the Press Play
 * row's mosaics, the typed reason line, the focus ring that travels between
 * tiles, and the rows' entrance. LandingPage.tsx lays them out.
 *
 * Durations come from the motion tokens in index.css: 120, 240 and 480ms.
 */
const DURATION_FAST = 120;
const DURATION_SLOW = 480;

export function usePrefersReducedMotion() {
  const [reduced, setReduced] = useState(
    () => typeof window.matchMedia === "function" && window.matchMedia("(prefers-reduced-motion: reduce)").matches,
  );
  useEffect(() => {
    if (typeof window.matchMedia !== "function") return;
    const query = window.matchMedia("(prefers-reduced-motion: reduce)");
    const update = () => setReduced(query.matches);
    query.addEventListener?.("change", update);
    return () => query.removeEventListener?.("change", update);
  }, []);
  return reduced;
}

// ── SVG dot type: the fallback, and the small row labels ────────────────────

/**
 * Text drawn on the dot matrix as SVG, with the display's unlit dots faintly
 * behind the lit ones when `unlit` is set. Always hidden from screen readers:
 * the caller puts the same words in the DOM as text.
 */
export function Dots({ text, className, unlit = false }: { text: string; className?: string; unlit?: boolean }) {
  const { cells, width } = dotGrid(text);
  return (
    <svg viewBox={`0 0 ${width} ${DOT_ROWS}`} className={className} aria-hidden="true" focusable="false" fill="currentColor">
      {unlit && (
        <g className="landing-dots-off">
          {cells
            .filter((c) => !c.lit)
            .map(({ cx, cy }) => (
              <circle key={`o${cx}-${cy}`} cx={cx} cy={cy} r={DOT_RADIUS} />
            ))}
        </g>
      )}
      {cells
        .filter((c) => c.lit)
        .map(({ cx, cy }) => (
          <circle key={`${cx}-${cy}`} cx={cx} cy={cy} r={DOT_RADIUS} />
        ))}
    </svg>
  );
}

// ── The canvas display ───────────────────────────────────────────────────────

/** Focus this far from a display, in CSS px, is too far to stir its dots. */
const RIPPLE_RANGE = 360;

/**
 * `text` as a lit dot-matrix panel on a canvas. When focus lands on a tile
 * near it, the dots around the ring brighten and a soft front ripples
 * outwards. It draws only while something changes, and not at all while off
 * screen. Without a canvas it is the SVG `Dots`; with reduced motion it is
 * the still panel.
 */
export function DotDisplay({ text, className = "", reduced }: { text: string; className?: string; reduced: boolean }) {
  const canvasRef = useRef<HTMLCanvasElement>(null);
  const [fallback, setFallback] = useState(false);
  const display = useMemo(() => new TextDisplay(text), [text]);

  useEffect(() => {
    const canvas = canvasRef.current;
    if (!canvas) return;
    if (!canvas.getContext("2d")) {
      setFallback(true);
      return;
    }
    let width = canvas.getBoundingClientRect().width;
    let ripple: Ripple | null = null;
    let frame = 0;
    let onScreen = true;

    const paint = (now: number) => {
      frame = 0;
      if (width <= 0) return;
      const ctx = fitCanvas(canvas, width, width * display.aspect);
      if (!ctx) return;
      const running = ripple !== null && now - ripple.start < RIPPLE_MS && onScreen;
      display.draw(ctx, width, running ? ripple : null, now);
      if (running) frame = requestAnimationFrame(paint);
      else ripple = null;
    };
    const schedule = () => {
      if (!frame) frame = requestAnimationFrame(paint);
    };

    const resize = new ResizeObserver((entries) => {
      const next = entries[0]?.contentRect.width ?? width;
      if (next !== width) {
        width = next;
        schedule();
      }
    });
    resize.observe(canvas);

    const visibility =
      typeof IntersectionObserver === "undefined"
        ? null
        : new IntersectionObserver((entries) => {
            onScreen = entries.some((e) => e.isIntersecting);
          });
    visibility?.observe(canvas);

    const onFocus = (event: FocusEvent) => {
      if (reduced || !onScreen) return;
      const target = event.target instanceof HTMLElement ? event.target : null;
      const tile = tileOf(target);
      if (!tile) return;
      const t = tile.getBoundingClientRect();
      const c = canvas.getBoundingClientRect();
      const x = t.left + t.width / 2 - c.left;
      const y = t.top + t.height / 2 - c.top;
      const dx = Math.max(0, -x, x - c.width);
      const dy = Math.max(0, -y, y - c.height);
      if (Math.hypot(dx, dy) > RIPPLE_RANGE) return;
      ripple = { x, y, start: performance.now() };
      schedule();
    };
    document.addEventListener("focusin", onFocus);

    schedule();
    return () => {
      cancelAnimationFrame(frame);
      resize.disconnect();
      visibility?.disconnect();
      document.removeEventListener("focusin", onFocus);
    };
  }, [display, reduced]);

  if (fallback) return <Dots text={text} unlit className={className} />;
  return (
    <canvas
      ref={canvasRef}
      className={className}
      aria-hidden="true"
      style={{ aspectRatio: `${display.columns} / ${DOT_ROWS}` }}
    />
  );
}

// ── Press Play: candidates as mosaics ────────────────────────────────────────

/** The mosaic's densities as the winner resolves: coarse, finer, finest, then the picture. */
const MOSAIC_STEPS = [24, 48, 96] as const;
const MOSAIC_ASPECT = 248 / 440;

/**
 * One candidate copy in the Press Play row: the real picture under a canvas
 * that shows it as a coarse dot mosaic. When this one wins, the dots refine
 * in two steps and give way to the picture. Without a canvas, or with reduced
 * motion, the winner is simply the picture and the rest stay as mosaics.
 */
export function MosaicCandidate({
  src,
  winner,
  resolve,
  started,
  reduced = false,
  children,
}: {
  /** The picture, as WebP: sampled for the mosaic and shown once resolved. */
  src: { avif: string; webp: string };
  winner: boolean;
  /** True once this one has been picked: resolve into the picture. */
  resolve: boolean;
  /** True once the row has started: load and sample the picture. */
  started: boolean;
  /** Reduced motion: the winner is the picture at once, with no steps between. */
  reduced?: boolean;
  children?: React.ReactNode;
}) {
  const canvasRef = useRef<HTMLCanvasElement>(null);
  const [noCanvas, setNoCanvas] = useState(false);
  const [resolved, setResolved] = useState(false);
  const samples = useRef<Map<number, Rgb[]> | null>(null);

  // Load and sample once, the first time the row runs.
  const [sampled, setSampled] = useState(false);
  useEffect(() => {
    if (!started || samples.current) return;
    const canvas = canvasRef.current;
    if (!canvas?.getContext("2d")) {
      setNoCanvas(true);
      return;
    }
    let cancelled = false;
    const image = new Image();
    image.decoding = "async";
    image.src = src.webp;
    image
      .decode()
      .then(() => {
        if (cancelled) return;
        samples.current = new Map(
          MOSAIC_STEPS.map((cols) => [cols, sampleMosaic(image, cols, Math.round(cols * MOSAIC_ASPECT))]),
        );
        setSampled(true);
      })
      .catch(() => setNoCanvas(true));
    return () => {
      cancelled = true;
    };
  }, [started, src.webp]);

  // Draw a density; the winner steps through them when it is picked.
  useEffect(() => {
    const canvas = canvasRef.current;
    const map = samples.current;
    if (!canvas || !map || !sampled) return;
    const draw = (cols: number) => {
      const colors = map.get(cols);
      const box = canvas.getBoundingClientRect();
      const ctx = fitCanvas(canvas, box.width, box.height);
      if (!ctx || !colors) return;
      drawMosaic(ctx, colors, cols, Math.round(cols * MOSAIC_ASPECT), box.width, box.height);
    };
    if (!(winner && resolve)) {
      setResolved(false);
      draw(MOSAIC_STEPS[0]);
      return;
    }
    if (reduced) {
      setResolved(true);
      return;
    }
    const timers = MOSAIC_STEPS.slice(1).map((cols, i) => window.setTimeout(() => draw(cols), (i + 1) * DURATION_FAST));
    timers.push(window.setTimeout(() => setResolved(true), MOSAIC_STEPS.length * DURATION_FAST));
    return () => timers.forEach(clearTimeout);
  }, [sampled, winner, resolve, reduced]);

  // Under reduced motion the winner is the picture at once, so the opaque
  // canvas gets out of its way even before the image has been sampled.
  const pictureWins = resolved || (reduced && winner);
  const showPicture = noCanvas ? winner || !started : pictureWins;
  return (
    <>
      <picture className={`landing-candidate-picture ${showPicture ? "is-shown" : ""}`}>
        <source srcSet={src.avif} type="image/avif" />
        <img src={src.webp} alt="" width={440} height={248} loading="lazy" decoding="async" />
      </picture>
      {!noCanvas && (
        <canvas ref={canvasRef} className={`landing-candidate-mosaic ${pictureWins ? "is-resolved" : ""}`} aria-hidden="true" />
      )}
      {children}
    </>
  );
}

/**
 * The Play button's reason line typing itself in, a character at a time,
 * once `active` turns on. Hidden from screen readers: the row says the same
 * thing as text. Reduced motion shows it whole.
 */
export function TypedLine({ text, active, reduced }: { text: string; active: boolean; reduced: boolean }) {
  const [shown, setShown] = useState(reduced ? text.length : 0);
  useEffect(() => {
    if (reduced) {
      setShown(text.length);
      return;
    }
    if (!active) {
      setShown(0);
      return;
    }
    // The whole line in twice the slow tier: quick enough to wait for.
    const step = (DURATION_SLOW * 2) / text.length;
    let count = 0;
    const timer = window.setInterval(() => {
      count += 1;
      setShown(count);
      if (count >= text.length) window.clearInterval(timer);
    }, step);
    return () => window.clearInterval(timer);
  }, [active, reduced, text]);
  return (
    <span className="landing-typed" aria-hidden="true">
      <span>{text.slice(0, shown)}</span>
      {/* The rest, invisible, holds the line's width so nothing shifts while it types. */}
      <span className="landing-typed-rest">{text.slice(shown)}</span>
    </span>
  );
}

// ── The travelling focus ring ────────────────────────────────────────────────

/**
 * One ring for the whole page that travels from tile to tile, as the TV's
 * focus does, instead of jumping. It follows keyboard focus (`:focus-visible`)
 * and hides for a click. Under reduced motion it moves without travelling.
 * While it runs, the tiles' own CSS ring is switched off (data-ring on root).
 */
export function TravellingRing({ rootRef }: { rootRef: RefObject<HTMLElement | null> }) {
  const ringRef = useRef<HTMLDivElement>(null);
  useEffect(() => {
    const root = rootRef.current;
    const ring = ringRef.current;
    if (!root || !ring) return;
    root.dataset.ring = "travel";
    let current: HTMLElement | null = null;

    const place = (instant: boolean) => {
      if (!current || !current.isConnected) {
        ring.dataset.shown = "false";
        return;
      }
      const r = current.getBoundingClientRect();
      const base = root.getBoundingClientRect();
      const gap = 6;
      const radius = parseFloat(getComputedStyle(current).borderTopLeftRadius) || 0;
      if (instant) ring.dataset.instant = "true";
      ring.style.transform = `translate(${r.left - base.left - gap}px, ${r.top - base.top - gap}px)`;
      ring.style.width = `${r.width + gap * 2}px`;
      ring.style.height = `${r.height + gap * 2}px`;
      ring.style.borderRadius = `${radius + gap}px`;
      ring.dataset.shown = "true";
      if (instant) {
        // Let the instant placement land before travel turns back on.
        requestAnimationFrame(() => delete ring.dataset.instant);
      }
    };

    const onFocusIn = (event: FocusEvent) => {
      const target = event.target instanceof HTMLElement ? event.target : null;
      const tile = tileOf(target);
      const keyboard = !!target && typeof target.matches === "function" && safeMatches(target, ":focus-visible");
      const wasShown = ring.dataset.shown === "true";
      current = tile && keyboard ? tile : null;
      // The first appearance doesn't fly in from wherever the ring last was.
      place(!wasShown);
    };
    const onFocusOut = (event: FocusEvent) => {
      const next = event.relatedTarget instanceof Node ? event.relatedTarget : null;
      if (!next || !root.contains(next)) {
        current = null;
        place(true);
      }
    };
    const onMove = () => place(true);
    // A tile that was still sliding in when focus reached it: follow it to
    // where it settled.
    const onSettled = (event: Event) => {
      const target = event.target instanceof Node ? event.target : null;
      if (current && target && (target === current || target.contains(current))) place(true);
    };
    root.addEventListener("transitionend", onSettled);
    // Layout settling under the ring (a web font arriving, a row wrapping)
    // moves the tile without any event; follow it.
    const layout = new ResizeObserver(() => place(true));
    layout.observe(root);
    void document.fonts?.ready.then(() => place(true));

    root.addEventListener("focusin", onFocusIn);
    root.addEventListener("focusout", onFocusOut);
    // A row scrolled sideways, or the window resized, moves the tile under the ring.
    root.addEventListener("scroll", onMove, true);
    window.addEventListener("resize", onMove);
    // Focus that arrived before this ran (the username field, on load).
    if (document.activeElement instanceof HTMLElement && root.contains(document.activeElement)) {
      onFocusIn({ target: document.activeElement } as unknown as FocusEvent);
    }
    return () => {
      layout.disconnect();
      root.removeEventListener("transitionend", onSettled);
      delete root.dataset.ring;
      root.removeEventListener("focusin", onFocusIn);
      root.removeEventListener("focusout", onFocusOut);
      root.removeEventListener("scroll", onMove, true);
      window.removeEventListener("resize", onMove);
    };
  }, [rootRef]);
  return <div ref={ringRef} className="landing-ring" aria-hidden="true" data-shown="false" />;
}

/** The tile a focused element belongs to: a field's whole tile, not the input inside it. */
function tileOf(target: HTMLElement | null): HTMLElement | null {
  return target?.closest<HTMLElement>(".landing-field") ?? target?.closest<HTMLElement>("[data-tile]") ?? null;
}

function safeMatches(el: Element, selector: string): boolean {
  try {
    return el.matches(selector);
  } catch {
    // A browser without :focus-visible: treat focus as keyboard focus.
    return true;
  }
}

// ── Rows arriving ────────────────────────────────────────────────────────────

/**
 * Rows below the first arrive the way the TV's rail does: their tiles slide a
 * short way in from the right and fade up, one after another, the first time
 * the row comes on screen. Nothing happens under reduced motion or without
 * IntersectionObserver; the rows are simply there.
 */
export function useRowEntrance(rootRef: RefObject<HTMLElement | null>, reduced: boolean) {
  useEffect(() => {
    const root = rootRef.current;
    if (!root || reduced || typeof IntersectionObserver === "undefined") return;
    const rows = [...root.querySelectorAll<HTMLElement>(".landing-row")];
    const timers: number[] = [];
    rows.forEach((row) => {
      row.dataset.enter = "pending";
      row.querySelectorAll<HTMLElement>("[data-tile], .landing-candidate, .landing-enter").forEach((tile, i) => {
        tile.style.setProperty("--i", String(i));
      });
    });
    const observer = new IntersectionObserver(
      (entries) => {
        entries.forEach((entry) => {
          if (!entry.isIntersecting) return;
          const row = entry.target as HTMLElement;
          observer.unobserve(row);
          row.dataset.enter = "in";
          const count = row.querySelectorAll("[data-tile], .landing-candidate, .landing-enter").length;
          // Once every tile is in, the entrance's transitions step aside for hover and focus.
          timers.push(window.setTimeout(() => (row.dataset.enter = "done"), DURATION_SLOW + count * (DURATION_FAST / 2)));
        });
      },
      { threshold: 0.12 },
    );
    rows.forEach((row) => observer.observe(row));
    return () => {
      observer.disconnect();
      timers.forEach(clearTimeout);
      rows.forEach((row) => delete row.dataset.enter);
    };
  }, [rootRef, reduced]);
}
