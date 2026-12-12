import { useSyncExternalStore } from "react";
import { storageKeys } from "./cacheKeys";

/**
 * The day of the week the calendar's month grid starts on.
 *
 * The grid used to be hardcoded Sunday-first, which reads as a bug to anyone
 * whose week starts on another day (#1127). The default now follows the
 * browser's locale through `Intl.Locale#getWeekInfo`, with a device-local
 * override for readers who want a different day no matter the locale.
 *
 * The override is a device choice, not a profile one: it is stored in
 * localStorage under the same `fetch_*` convention as the runtime keys in
 * `api/runtime.ts`, so it survives reloads, costs nothing to read, and does
 * not move when the user switches profiles.
 *
 * `setWeekStartOverride` raises `WEEK_START_EVENT` — the same bare
 * window-event idiom as `fetch:watch-state-stale` (see api/runtime.ts) — so
 * a calendar already on screen re-renders with the new day instead of
 * waiting for a reload. Only the calendar listens, and it is never an
 * ancestor of the settings page that writes, which is exactly the shape that
 * idiom exists for.
 */

export type WeekStartOverride = "locale" | "sunday" | "monday" | "saturday";

const WEEK_START_KEY = storageKeys.weekStart;

/** Fired by `setWeekStartOverride`; `useWeekStartOverride` listens for it. */
export const WEEK_START_EVENT = "fetch:week-start";

/** The select's options, in the order the issue spells them out (#1127). */
export const WEEK_START_OPTIONS: { value: WeekStartOverride; label: string }[] = [
  { value: "locale", label: "Locale default" },
  { value: "sunday", label: "Sunday" },
  { value: "monday", label: "Monday" },
  { value: "saturday", label: "Saturday" },
];

const OVERRIDES: WeekStartOverride[] = ["locale", "sunday", "monday", "saturday"];

/**
 * Reads the stored override, falling back to "locale" when nothing (or
 * something a future version stopped understanding) is stored. Storage can be
 * blocked outright (#1064), so a read that throws is a reader with defaults.
 */
export function weekStartOverride(): WeekStartOverride {
  try {
    const stored = window.localStorage.getItem(WEEK_START_KEY);
    return OVERRIDES.includes(stored as WeekStartOverride) ? (stored as WeekStartOverride) : "locale";
  } catch {
    return "locale";
  }
}

/** Stores the override and tells any mounted calendar about it. */
export function setWeekStartOverride(override: WeekStartOverride): void {
  window.localStorage.setItem(WEEK_START_KEY, override);
  window.dispatchEvent(new Event(WEEK_START_EVENT));
}

/**
 * Subscribes to override changes. Returns an unsubscribe function, the shape
 * `useSyncExternalStore` expects.
 */
export function subscribeWeekStart(onChange: () => void): () => void {
  window.addEventListener(WEEK_START_EVENT, onChange);
  return () => window.removeEventListener(WEEK_START_EVENT, onChange);
}

/** The override as a live value: changes apply without a reload. */
export function useWeekStartOverride(): WeekStartOverride {
  return useSyncExternalStore(subscribeWeekStart, weekStartOverride);
}

/**
 * `Intl.Locale#weekInfo` was dropped from the spec before shipping; the
 * replacement is `getWeekInfo`, which older browsers lack. Both are reached
 * through this narrow shape so typecheck passes either way, and both report
 * `firstDay` as 1 (Monday) … 7 (Sunday).
 */
type WeekInfoLocale = Intl.Locale & {
  getWeekInfo?: () => { firstDay: number };
  weekInfo?: { firstDay: number };
};

/**
 * The locale's first day of the week, as `Date.getDay()` counts it:
 * 0 (Sunday) … 6 (Saturday). Falls back to Sunday when the locale's week
 * info cannot be read at all, which is the least surprising grid for a
 * browser that will not say.
 */
export function localeFirstDay(): number {
  try {
    const locale = new Intl.Locale(navigator.language) as WeekInfoLocale;
    const firstDay = locale.getWeekInfo?.().firstDay ?? locale.weekInfo?.firstDay ?? 7;
    return firstDay % 7;
  } catch {
    return 0;
  }
}

/**
 * The day the month grid's weeks start on, resolved from an override (or the
 * stored one when called without one): 0 (Sunday) … 6 (Saturday).
 */
export function firstDayOfWeek(override: WeekStartOverride = weekStartOverride()): number {
  switch (override) {
    case "sunday":
      return 0;
    case "monday":
      return 1;
    case "saturday":
      return 6;
    default:
      return localeFirstDay();
  }
}
