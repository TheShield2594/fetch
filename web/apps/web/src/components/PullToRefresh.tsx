import { useEffect, useRef, useState } from "react";
import { DotSpinner } from "./DotSpinner";
import { currentRefresh } from "../hooks/usePullToRefresh";
import { isScrollLocked } from "../hooks/useScrollLock";

/** How far a finger moves before the drag is read as a pull or let go. */
const SLOP_PX = 10;
/** The disc's travel at which letting go refreshes. */
const TRIGGER_PX = 64;
const MAX_PX = 88;
/** Finger distance to disc distance: it lags the finger, as a pulled thing does. */
const RESISTANCE = 0.45;
/** Long enough to be seen: an answer in 40ms would flash the spinner like a fault. */
const MIN_BUSY_MS = 600;

/** Where the disc rests, out of sight under the header. */
const at = (px: number) => `translate(-50%, ${px - 48}px)`;

/**
 * Pull down from the top to ask the page again, in the installed app.
 *
 * The app turns the browser's own pull-to-refresh off (`overscroll-behavior`
 * in index.css: it reloaded the whole app off a stray swipe along a poster
 * row), and installed there is no reload button either, so a page someone
 * wanted a fresh answer from could only be left and come back to. This asks the
 * page's own loads again, in place: no reload, no lost filters or position.
 *
 * Only a pull that starts at the very top, with one finger, more down than
 * across and outside any overlay counts, so a carousel swipe or a sheet drag
 * is never one. Listeners are passive: with overscroll off, a downward drag at
 * the top scrolls nothing, so there is nothing to prevent.
 */
export function PullToRefresh() {
  const discRef = useRef<HTMLDivElement>(null);
  const [busy, setBusy] = useState(false);
  const busyRef = useRef(false);

  useEffect(() => {
    let start: { x: number; y: number } | null = null;
    let pulling = false;
    let travel = 0;
    let live = true;

    const place = (px: number, settle: boolean) => {
      const disc = discRef.current;
      if (!disc) return;
      travel = px;
      disc.style.transition = settle
        ? "transform var(--duration-base) var(--ease-settle), opacity var(--duration-base) ease-out"
        : "none";
      disc.style.transform = at(px);
      disc.style.opacity = `${Math.min(1, px / (TRIGGER_PX * 0.6))}`;
      disc.dataset.armed = px >= TRIGGER_PX ? "true" : "false";
    };

    const letGo = () => {
      start = null;
      pulling = false;
    };

    const onStart = (event: TouchEvent) => {
      // A second finger ends a pull under way: put its disc away with it.
      if (pulling) place(0, true);
      letGo();
      const touch = event.touches[0];
      if (!touch || event.touches.length > 1 || busyRef.current || window.scrollY > 0) return;
      if (isScrollLocked() || currentRefresh() === null) return;
      // Pinched in, a drag pans the zoomed view, and scrollY stays 0 while it does.
      if ((window.visualViewport?.scale ?? 1) > 1.01) return;
      // The page itself, not an overlay, the header or the tab bar over it.
      if (!(event.target instanceof Element) || !event.target.closest("#main-content")) return;
      start = { x: touch.clientX, y: touch.clientY };
    };

    const onMove = (event: TouchEvent) => {
      const touch = event.touches[0];
      if (!start || !touch) return;
      const dx = touch.clientX - start.x;
      const dy = touch.clientY - start.y;
      if (!pulling) {
        if (Math.abs(dx) < SLOP_PX && Math.abs(dy) < SLOP_PX) return;
        if (event.touches.length > 1 || dy < SLOP_PX || Math.abs(dx) > dy || window.scrollY > 0) return letGo();
        pulling = true;
      }
      place(Math.min(MAX_PX, Math.max(0, (dy - SLOP_PX) * RESISTANCE)), false);
    };

    const onEnd = () => {
      if (!pulling) return letGo();
      const refresh = travel >= TRIGGER_PX ? currentRefresh() : null;
      letGo();
      if (!refresh) return place(0, true);
      busyRef.current = true;
      setBusy(true);
      place(TRIGGER_PX, true);
      // The page says what went wrong itself; the disc only knows it is over.
      void Promise.allSettled([
        Promise.resolve().then(refresh),
        new Promise((done) => setTimeout(done, MIN_BUSY_MS)),
      ]).then(() => {
        busyRef.current = false;
        if (!live) return;
        setBusy(false);
        place(0, true);
      });
    };

    const onCancel = () => {
      if (pulling) place(0, true);
      letGo();
    };

    document.addEventListener("touchstart", onStart, { passive: true });
    document.addEventListener("touchmove", onMove, { passive: true });
    document.addEventListener("touchend", onEnd, { passive: true });
    document.addEventListener("touchcancel", onCancel, { passive: true });
    return () => {
      live = false;
      document.removeEventListener("touchstart", onStart);
      document.removeEventListener("touchmove", onMove);
      document.removeEventListener("touchend", onEnd);
      document.removeEventListener("touchcancel", onCancel);
    };
  }, []);

  return (
    <>
      <div
        ref={discRef}
        data-testid="pull-to-refresh"
        data-busy={busy || undefined}
        className="pull-disc pointer-events-none fixed left-1/2 z-sticky flex h-10 w-10 items-center justify-center rounded-full border border-line-strong bg-page-1 text-ink-dim shadow-e2"
        style={{ top: "var(--header-h)", transform: at(0), opacity: 0 }}
      >
        <DotSpinner size={18} />
      </div>
      <span role="status" className="sr-only">
        {busy ? "Refreshing" : ""}
      </span>
    </>
  );
}
