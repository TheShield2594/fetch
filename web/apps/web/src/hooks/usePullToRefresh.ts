import { useCallback, useEffect, useRef } from "react";

/** Asks a page's own loads again; the pull's spinner stays until it settles. */
export type RefreshHandler = () => Promise<unknown> | void;

// The page on screen registers; the gesture (components/PullToRefresh.tsx) asks
// whoever did last. A module rather than a context: the gesture is a chunk only
// the installed app loads, and nothing renders from this.
const handlers: { current: RefreshHandler }[] = [];

/** What a pull on the page now on screen should run; null where a pull does nothing. */
export const currentRefresh = (): RefreshHandler | null => handlers.at(-1)?.current ?? null;

/**
 * Offers `refresh` to the installed app's pull-to-refresh while this page is
 * mounted. `enabled: false` withdraws it, for a mode a refresh would disturb
 * (arranging a list).
 *
 * It must be a quiet reload: what is on screen stays until the answer lands.
 */
export function usePullToRefresh(refresh: RefreshHandler, enabled = true): void {
  const latest = useRef(refresh);
  useEffect(() => {
    latest.current = refresh;
  });
  useEffect(() => {
    if (!enabled) return;
    handlers.push(latest);
    return () => {
      handlers.splice(handlers.indexOf(latest), 1);
    };
  }, [enabled]);
}

/**
 * A promise for "`busy` has been true and is false again", for a page whose
 * loads run in effects and report a flag rather than return one. Ask for it in
 * the same handler that starts the load. Leaving the page settles it too.
 */
export function useWhenIdle(busy: boolean): () => Promise<void> {
  const waiting = useRef<(() => void)[]>([]);
  const release = useCallback(() => {
    for (const done of waiting.current.splice(0)) done();
  }, []);
  useEffect(() => {
    if (!busy) release();
  }, [busy, release]);
  useEffect(() => release, [release]);
  return useCallback(() => new Promise<void>((done) => waiting.current.push(done)), []);
}
