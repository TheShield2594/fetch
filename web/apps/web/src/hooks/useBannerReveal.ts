import { useEffect, useState, type TransitionEvent } from "react";

// A shade over --duration-base. A move is ended by transitionend; this
// backstops a browser that drops the transition, and jsdom, which runs none.
const SETTLE_FALLBACK_MS = 500;

/**
 * Drives a `.banner-reveal` wrapper (index.css), which opens and closes an
 * in-flow banner by its height so the page below eases down or up instead of
 * jumping (#1080).
 *
 * - `open` goes on the wrapper as `data-open`.
 * - `instant` goes on it as `data-instant`: true while the banner is still as
 *   it was on the first render, so one already showing when the page loads is
 *   drawn open, not slid open.
 * - `moving` goes on it as `data-moving` while it opens or closes: the content
 *   is clipped only then, so a settled banner keeps its shadow.
 * - `rendered` says whether the banner's content belongs in the tree: it stays
 *   while the wrapper collapses, so the banner closes rather than vanishing.
 * - `onTransitionEnd` goes on the wrapper.
 */
export function useBannerReveal(open: boolean) {
  const [prevOpen, setPrevOpen] = useState(open);
  const [instant, setInstant] = useState(open);
  const [moving, setMoving] = useState(false);

  // Derived while rendering, not in an effect, so the frame that flips `open`
  // is already the first frame of the transition.
  if (open !== prevOpen) {
    setPrevOpen(open);
    setInstant(false);
    setMoving(true);
  }

  useEffect(() => {
    if (!moving) return;
    const timer = setTimeout(() => setMoving(false), SETTLE_FALLBACK_MS);
    return () => clearTimeout(timer);
  }, [moving, open]);

  const onTransitionEnd = (event: TransitionEvent<HTMLElement>) => {
    if (event.target === event.currentTarget && event.propertyName === "grid-template-rows") setMoving(false);
  };

  return { open, instant, moving, rendered: open || moving, onTransitionEnd };
}
