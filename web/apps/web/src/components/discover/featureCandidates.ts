import { useEffect, useState } from "react";
import type { TrendingMeta } from "../../api";

/*
 * Which titles Discover's lead rotates through, and when that choice is made.
 *
 * The lead used to be recomputed whenever anything it was filtered by arrived:
 * trending first, then the watched titles, then the watchlist. Each landing
 * could pick a different title, and with no transition the headline, the copy
 * and the backdrop cut to another film a second after the page painted
 * (#1083). The list is now chosen once — when every source that can still
 * remove a title from it has answered (or failed), or after a short grace
 * period if one of them is slow — and kept for the life of the page.
 */

/** How many titles the lead rotates through. */
export const FEATURE_MAX = 5;

/**
 * How long the lead waits, once it has something to show, for the sources that
 * could still take a title out of it. Long enough for the usual case, where
 * they land together; short enough that a slow one doesn't hold the hero.
 */
export const FEATURE_GRACE_MS = 1200;

/**
 * The trending titles the viewer has neither watched nor saved, those with a
 * backdrop to draw on first, at most `FEATURE_MAX` of them.
 */
export function pickFeatureCandidates(
  trending: readonly TrendingMeta[],
  seen: ReadonlySet<string>,
  onWatchlist: ReadonlySet<string>,
): TrendingMeta[] {
  const fresh = trending.filter((m) => !seen.has(m.id) && !onWatchlist.has(m.id));
  return [...fresh.filter((m) => m.background), ...fresh.filter((m) => !m.background)].slice(0, FEATURE_MAX);
}

/**
 * `live` once it may be shown, and from then on that same list however `live`
 * changes — until `resetKey` (the profile) changes.
 *
 * Null while it is still waiting: nothing to show yet, or something to show but
 * a source that could still remove a title from it hasn't answered and the
 * grace period hasn't run out. A list is never shown and then replaced.
 */
export function useFrozenCandidates<T>(
  live: readonly T[],
  { settled, resetKey, graceMs = FEATURE_GRACE_MS }: { settled: boolean; resetKey: string; graceMs?: number },
): readonly T[] | null {
  const [frozen, setFrozen] = useState<{ key: string; items: readonly T[] } | null>(null);
  const [graceOverFor, setGraceOverFor] = useState<string | null>(null);

  const current = frozen && frozen.key === resetKey ? frozen.items : null;
  const hasLive = live.length > 0;
  const freezeNow = current === null && hasLive && (settled || graceOverFor === resetKey);
  // Set during render rather than in an effect, so the first frame that shows
  // the list is already the frozen one.
  if (freezeNow) setFrozen({ key: resetKey, items: live });

  const waiting = current === null && hasLive && !settled;
  useEffect(() => {
    if (!waiting) return;
    const id = window.setTimeout(() => setGraceOverFor(resetKey), graceMs);
    return () => window.clearTimeout(id);
  }, [waiting, resetKey, graceMs]);

  return current ?? (freezeNow ? live : null);
}
