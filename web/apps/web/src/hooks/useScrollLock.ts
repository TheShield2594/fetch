import { useEffect } from "react";

let lockCount = 0;
let savedScrollY = 0;
let lockedPath = "";

/** Whether an overlay holds the page still: `window.scrollY` then reads 0, not the page's offset. */
export const isScrollLocked = () => lockCount > 0;

/**
 * Locks background scroll while active, ref-counted so nested/stacked modals
 * don't fight over restoring `overflow`. Uses `position: fixed` on the body
 * (rather than just `overflow: hidden`) because iOS Safari ignores
 * `overflow: hidden` and keeps scrolling the page behind a fixed overlay.
 *
 * Unlocking puts the page back where it was, unless the path changed while
 * locked: then the route's own scroll (useRouteScroll) stands.
 */
export function useScrollLock(active = true) {
  useEffect(() => {
    if (!active) return;

    if (lockCount === 0) {
      savedScrollY = window.scrollY;
      lockedPath = window.location.pathname;
      document.body.style.position = "fixed";
      document.body.style.top = `-${savedScrollY}px`;
      document.body.style.left = "0";
      document.body.style.right = "0";
      document.body.style.width = "100%";
    }
    lockCount += 1;

    return () => {
      lockCount -= 1;
      if (lockCount === 0) {
        document.body.style.position = "";
        document.body.style.top = "";
        document.body.style.left = "";
        document.body.style.right = "";
        document.body.style.width = "";
        // A sheet that navigated (the phone's More sheet) closes over a new
        // page, which opens at its own offset — not the one the old page had.
        if (window.location.pathname === lockedPath) window.scrollTo(0, savedScrollY);
      }
    };
  }, [active]);
}
