import { useEffect, useRef } from "react";

/**
 * How often a page showing watch state asks again while it is on screen: a
 * minute's polling on the TV and half that here keep an episode finished on
 * the TV from waiting longer than that to move Up next.
 */
export const WATCH_STATE_REFRESH_MS = 30_000;

/**
 * Runs `refresh` every `intervalMs` while the page is shown and online, so a
 * Shelf or Discover left open beside the TV follows what is watched on it
 * without being touched. `useRefreshOnReturn` covers coming back to a hidden
 * page; this covers one that never stopped being on screen. Nothing runs
 * while hidden or offline: those catch up through `useRefreshOnReturn`.
 */
export function useRefreshWhileVisible(refresh: () => void, intervalMs: number = WATCH_STATE_REFRESH_MS): void {
  const latest = useRef(refresh);
  useEffect(() => {
    latest.current = refresh;
  });

  useEffect(() => {
    const timer = window.setInterval(() => {
      if (document.visibilityState !== "visible") return;
      if (typeof navigator !== "undefined" && navigator.onLine === false) return;
      latest.current();
    }, intervalMs);
    return () => window.clearInterval(timer);
  }, [intervalMs]);
}
