import { useCallback, useEffect, useRef, type MouseEvent, type PointerEvent } from "react";

/** How long a finger has to rest on a card before it counts as a long press. */
export const LONG_PRESS_MS = 500;
/** How far it can drift in that time and still be a press rather than a scroll. */
const MOVE_TOLERANCE_PX = 10;

/**
 * A long press, for touch: the gesture a phone uses where a pointer would hover.
 *
 * Only a touch or a pen starts the timer. A mouse already has hover and a
 * right-click of its own, and taking either over would be a surprise.
 *
 * The press that fires does not also count as a tap. Browsers disagree about
 * whether a click follows a long touch at all, so the click that may come next
 * is swallowed — wherever it lands, since the sheet may have opened under the
 * finger — rather than relied on not arriving. The card's own click handler
 * also asks `swallowClick` first. The native context menu a long touch raises on
 * Android (and the image callout on iOS, which the caller turns off with
 * `-webkit-touch-callout`) is cancelled for the same press.
 *
 * Moving more than a few pixels cancels it: a thumb resting on a card at the
 * start of a scroll is not asking for its menu.
 */
export function useLongPress(onLongPress: (() => void) | undefined) {
  const timer = useRef<ReturnType<typeof setTimeout> | null>(null);
  const start = useRef<{ x: number; y: number } | null>(null);
  const fired = useRef(false);
  const callback = useRef(onLongPress);
  useEffect(() => {
    callback.current = onLongPress;
  }, [onLongPress]);

  const cancel = useCallback(() => {
    if (timer.current) clearTimeout(timer.current);
    timer.current = null;
    start.current = null;
  }, []);

  useEffect(() => cancel, [cancel]);

  const onPointerDown = useCallback(
    (event: PointerEvent) => {
      fired.current = false;
      if (!callback.current || event.pointerType === "mouse") return;
      cancel();
      start.current = { x: event.clientX, y: event.clientY };
      timer.current = setTimeout(() => {
        timer.current = null;
        start.current = null;
        fired.current = true;
        // The click the lifting finger makes lands on whatever is under it by
        // then — the sheet that just opened over the card, as often as not,
        // which would press one of its rows. So the next click anywhere is
        // dropped — unless a new press starts first, which is a real tap.
        function stop() {
          document.removeEventListener("click", swallowNext, { capture: true });
          document.removeEventListener("pointerdown", stop, { capture: true });
        }
        function swallowNext(event: Event) {
          event.preventDefault();
          event.stopPropagation();
          stop();
        }
        document.addEventListener("click", swallowNext, { capture: true });
        document.addEventListener("pointerdown", stop, { capture: true });
        // A short buzz where the platform offers one: the menu is about to
        // cover the card, and the finger is still on it.
        if (typeof navigator !== "undefined" && typeof navigator.vibrate === "function") navigator.vibrate(10);
        callback.current?.();
      }, LONG_PRESS_MS);
    },
    [cancel]
  );

  const onPointerMove = useCallback(
    (event: PointerEvent) => {
      const from = start.current;
      if (!from) return;
      if (Math.hypot(event.clientX - from.x, event.clientY - from.y) > MOVE_TOLERANCE_PX) cancel();
    },
    [cancel]
  );

  const onContextMenu = useCallback((event: MouseEvent) => {
    // A long touch raises the context menu on Android; ours is already open.
    if (fired.current || timer.current) event.preventDefault();
  }, []);

  /**
   * Call first in the element's own click handler: true when this is the click
   * a long press left behind, which it has swallowed, and the handler stops.
   */
  const swallowClick = useCallback((event: MouseEvent) => {
    if (!fired.current) return false;
    fired.current = false;
    event.preventDefault();
    event.stopPropagation();
    return true;
  }, []);

  return {
    handlers: {
      onPointerDown,
      onPointerMove,
      onPointerUp: cancel,
      onPointerCancel: cancel,
      onPointerLeave: cancel,
      onContextMenu,
    },
    swallowClick,
  };
}
