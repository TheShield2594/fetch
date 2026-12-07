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
 * A title picked for this viewer rather than for everyone — from "Because you
 * watched X" or the AI rails — with the line that says why (#1084).
 */
export type PersonalPick = { item: TrendingMeta; reason: string };

/**
 * A title in the lead. `pickReason` is set on a personal pick only: it is
 * carried on the title itself so the reason is frozen with the list, and a
 * "Because you watched" rail that moves on later can't re-label a slide the
 * viewer is already looking at.
 */
export type FeatureCandidate = TrendingMeta & { pickReason?: string | undefined };

/**
 * The trending titles the viewer has neither watched nor saved, those with a
 * backdrop to draw on first, at most `FEATURE_MAX` of them.
 *
 * Led by at most one personal pick when there is one the viewer hasn't
 * watched or saved (#1084): the first from `personal`, in its order, that has
 * a backdrop, else the first at all. The rest stay trending, without it.
 */
export function pickFeatureCandidates(
  trending: readonly TrendingMeta[],
  seen: ReadonlySet<string>,
  onWatchlist: ReadonlySet<string>,
  personal: readonly PersonalPick[] = [],
): FeatureCandidate[] {
  const isFresh = (m: TrendingMeta) => !seen.has(m.id) && !onWatchlist.has(m.id);
  const picks = personal.filter((p) => isFresh(p.item));
  const pick = picks.find((p) => p.item.background) ?? picks[0];
  const fresh = trending.filter((m) => isFresh(m) && m.id !== pick?.item.id);
  const lead: FeatureCandidate[] = pick ? [{ ...pick.item, pickReason: pick.reason }] : [];
  return [...lead, ...fresh.filter((m) => m.background), ...fresh.filter((m) => !m.background)].slice(0, FEATURE_MAX);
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
