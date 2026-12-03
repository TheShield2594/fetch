import { useEffect, useLayoutEffect, useRef } from "react";
import { useLocation, useNavigationType } from "react-router";
import { isScrollLocked } from "./useScrollLock";

/** How long a Back keeps trying to reach its offset while the page's content loads in. */
const RESTORE_WINDOW_MS = 1500;

/** Where each history entry was scrolled to, by its `location.key`; kept for the tab's life. */
const offsets = new Map<string, number>();

/**
 * Scroll on route changes, as a browser does between documents: a new page
 * (a link, a redirect) opens at the top, and Back or Forward returns to where
 * that page was left. A plain `BrowserRouter` has no `<ScrollRestoration>`, so
 * without this the window kept whatever offset the last page had.
 *
 * A change of search params alone (filters, a sort) keeps the offset; only a
 * new path counts as a new page. A link to a `#hash` is left to the browser.
 */
export function useRouteScroll() {
  const location = useLocation();
  const navigationType = useNavigationType();
  const currentKey = useRef(location.key);
  const previousPath = useRef(location.pathname);

  // The browser's own restoration would fight this one on Back.
  useEffect(() => {
    if (!("scrollRestoration" in window.history)) return;
    const before = window.history.scrollRestoration;
    window.history.scrollRestoration = "manual";
    return () => {
      window.history.scrollRestoration = before;
    };
  }, []);

  // Recorded as it changes rather than at the moment of leaving: by the time a
  // route change is seen the new page has rendered, and the browser may already
  // have clamped the offset to its height.
  useEffect(() => {
    let frame = 0;
    const record = () => {
      if (frame) return;
      frame = requestAnimationFrame(() => {
        frame = 0;
        // A scroll lock pins the body at 0; the page's offset is the one before it.
        if (!isScrollLocked()) offsets.set(currentKey.current, window.scrollY);
      });
    };
    window.addEventListener("scroll", record, { passive: true });
    return () => {
      window.removeEventListener("scroll", record);
      cancelAnimationFrame(frame);
    };
  }, []);

  useLayoutEffect(() => {
    if (currentKey.current === location.key) return;
    currentKey.current = location.key;
    const pathChanged = previousPath.current !== location.pathname;
    previousPath.current = location.pathname;

    if (navigationType === "POP") {
      const target = offsets.get(location.key);
      if (target === undefined) {
        if (pathChanged) window.scrollTo(0, 0);
        return;
      }
      return restoreTo(target);
    }
    if (!pathChanged || location.hash) {
      // The page stays where it is, so this entry starts at that offset: a Back
      // to it after leaving without scrolling again returns here, not to the top.
      if (!isScrollLocked()) offsets.set(location.key, window.scrollY);
      return;
    }
    window.scrollTo(0, 0);
  }, [location.key, location.pathname, location.hash, navigationType]);
}

/**
 * Scrolls to `target`, trying again each frame while the page is still too
 * short to reach it (its data loading in), until it gets there, the window
 * runs out, or the person scrolls themselves.
 */
function restoreTo(target: number): () => void {
  const started = performance.now();
  let frame = 0;
  const stop = () => {
    cancelAnimationFrame(frame);
    for (const type of ["wheel", "touchstart", "keydown", "pointerdown"] as const) window.removeEventListener(type, stop);
  };
  const attempt = () => {
    window.scrollTo(0, target);
    if (Math.abs(window.scrollY - target) <= 1 || performance.now() - started > RESTORE_WINDOW_MS) {
      stop();
      return;
    }
    frame = requestAnimationFrame(attempt);
  };
  for (const type of ["wheel", "touchstart", "keydown", "pointerdown"] as const) {
    window.addEventListener(type, stop, { passive: true });
  }
  attempt();
  return stop;
}
