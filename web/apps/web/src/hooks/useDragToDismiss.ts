import { useEffect, useRef, type RefObject } from "react";
import { prefersReducedMotion } from "../utils/viewTransition";

/** How far a finger moves before it is a drag rather than a tap. */
const SLOP_PX = 8;
/** How much of the sheet's height a drag has to cover to dismiss it. */
const DISTANCE_FRACTION = 0.25;
/** Or how fast it has to be going when the finger lifts, in px/ms. */
const FLICK_SPEED = 0.5;
/** The stretch of the drag its release speed is measured over. */
const SPEED_WINDOW_MS = 100;

type Options = {
  enabled?: boolean;
  /** Asked as a downward drag begins; false leaves the gesture to scrolling. */
  canStart?: () => boolean;
};

/**
 * Drag down to dismiss, for a sheet under a finger (#1077).
 *
 * A touch or pen drag that sets off downward, more down than across, moves
 * the element with the finger; let go past a quarter of its height, or with a
 * flick, and `onDismiss` runs — the element stays where the finger left it, so
 * the exit animation (`overlay-sheet-out`, which has no `from`) carries on from
 * there. Short of that it settles back. A mouse is left alone: it has buttons.
 *
 * Under reduced motion the element does not follow the finger; the same
 * distance or speed on release still dismisses it.
 */
export function useDragToDismiss<T extends HTMLElement>(
  ref: RefObject<T | null>,
  onDismiss: () => void,
  { enabled = true, canStart }: Options = {}
) {
  const latest = useRef({ onDismiss, canStart });
  useEffect(() => {
    latest.current = { onDismiss, canStart };
  });

  useEffect(() => {
    const el = ref.current;
    if (!enabled || !el) return;

    let pointerId: number | null = null;
    let startX = 0;
    let startY = 0;
    let dragging = false;
    let follow = true;
    let samples: { dy: number; t: number }[] = [];

    const reset = () => {
      pointerId = null;
      dragging = false;
      samples = [];
    };

    const settle = () => {
      if (!follow) return;
      el.style.transition = "transform var(--duration-base) var(--ease-settle)";
      el.style.transform = "";
      const done = () => {
        el.style.transition = "";
        el.removeEventListener("transitionend", done);
      };
      el.addEventListener("transitionend", done);
    };

    // The finger lifting off a drag would otherwise click whatever it started
    // on — a More row, say — as well as dismissing the sheet.
    const swallowClick = () => {
      const swallow = (e: Event) => {
        e.stopPropagation();
        e.preventDefault();
      };
      window.addEventListener("click", swallow, { capture: true, once: true });
      setTimeout(() => window.removeEventListener("click", swallow, { capture: true }), 0);
    };

    const onPointerDown = (e: PointerEvent) => {
      if (e.pointerType === "mouse" || !e.isPrimary) return;
      pointerId = e.pointerId;
      startX = e.clientX;
      startY = e.clientY;
      dragging = false;
      samples = [];
    };

    const onPointerMove = (e: PointerEvent) => {
      if (e.pointerId !== pointerId) return;
      const dx = e.clientX - startX;
      const dy = e.clientY - startY;
      if (!dragging) {
        if (Math.abs(dx) < SLOP_PX && Math.abs(dy) < SLOP_PX) return;
        // Up, or more across than down, or the content wants it: not ours.
        if (dy < SLOP_PX || Math.abs(dx) > dy || latest.current.canStart?.() === false) {
          reset();
          return;
        }
        dragging = true;
        follow = !prefersReducedMotion();
        if (follow) el.style.transition = "none";
      }
      const offset = Math.max(0, dy);
      samples.push({ dy: offset, t: performance.now() });
      if (follow) el.style.transform = `translateY(${offset}px)`;
    };

    const onPointerUp = (e: PointerEvent) => {
      if (e.pointerId !== pointerId) return;
      const wasDragging = dragging;
      const last = samples.at(-1);
      const now = performance.now();
      const from = samples.find((s) => now - s.t <= SPEED_WINDOW_MS) ?? last;
      reset();
      if (!wasDragging || !last) return;
      swallowClick();
      const speed = from && now > from.t ? (last.dy - from.dy) / (now - from.t) : 0;
      if (last.dy > el.getBoundingClientRect().height * DISTANCE_FRACTION || speed > FLICK_SPEED) {
        latest.current.onDismiss();
      } else {
        settle();
      }
    };

    const onPointerCancel = (e: PointerEvent) => {
      if (e.pointerId !== pointerId) return;
      const wasDragging = dragging;
      reset();
      if (wasDragging) settle();
    };

    // Once the drag is ours, the page must not scroll or pull-to-refresh
    // under it — which the browser would follow with a pointercancel.
    const onTouchMove = (e: TouchEvent) => {
      if (dragging && e.cancelable) e.preventDefault();
    };

    el.addEventListener("pointerdown", onPointerDown);
    el.addEventListener("pointermove", onPointerMove);
    el.addEventListener("pointerup", onPointerUp);
    el.addEventListener("pointercancel", onPointerCancel);
    el.addEventListener("touchmove", onTouchMove, { passive: false });
    return () => {
      el.removeEventListener("pointerdown", onPointerDown);
      el.removeEventListener("pointermove", onPointerMove);
      el.removeEventListener("pointerup", onPointerUp);
      el.removeEventListener("pointercancel", onPointerCancel);
      el.removeEventListener("touchmove", onTouchMove);
    };
  }, [ref, enabled]);
}
