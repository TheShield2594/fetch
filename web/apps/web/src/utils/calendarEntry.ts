import type { CalendarEntry } from "../api";
import { localDateFromIsoDate } from "./calendarDate";

/** A stable key for an entry: a film by its id, an episode by its number too. */
export function calendarEntryKey(entry: CalendarEntry): string {
  return entry.kind === "movie"
    ? `${entry.seriesImdbId}-film`
    : `${entry.seriesImdbId}-s${entry.season}e${entry.episode}`;
}

/**
 * What a calendar entry is, in the words its card leads with: "S2 E5 · The
 * Name", "Season 3 premiere", "Series premiere" or "Film release".
 */
export function calendarEntryLabel(entry: CalendarEntry, { withName = true } = {}): string {
  if (entry.kind === "movie") return "Film release";
  if (entry.kind === "premiere") return entry.season === 1 ? "Series premiere" : `Season ${entry.season} premiere`;
  const number = `S${entry.season} E${entry.episode}`;
  return withName && entry.episodeName ? `${number} · ${entry.episodeName}` : number;
}

/**
 * The badge an entry carries when its episode opens or ends something:
 * "Series finale", "Season finale", "Mid-season finale" or "Premiere", else
 * null. One badge: a finale ahead of a premiere, as on the TV app, since a
 * one-episode season's only episode is both and its end is the news.
 */
export function calendarEntryBadge(entry: CalendarEntry): string | null {
  if (entry.kind === "movie") return null;
  switch (entry.finale) {
    case "series":
      return "Series finale";
    case "season":
      return "Season finale";
    case "mid_season":
      return "Mid-season finale";
    default:
      return entry.kind === "premiere" ? "Premiere" : null;
  }
}

/**
 * The local day an entry falls on: the day of its air instant where a source
 * knew one (a 9pm Eastern episode is the next morning in Europe), else the day
 * it was dated. Midnight local time either way. An unreadable date stays an
 * Invalid Date, which groups on its own rather than vanishing.
 */
export function calendarEntryDay(entry: CalendarEntry): Date {
  if (entry.airsAt) {
    const at = new Date(entry.airsAt);
    if (!Number.isNaN(at.getTime())) return new Date(at.getFullYear(), at.getMonth(), at.getDate());
  }
  return localDateFromIsoDate(entry.airDate) ?? new Date(NaN);
}

/** "9:00 PM" in the reader's own clock, or null when only the day is known. */
export function calendarEntryTime(entry: CalendarEntry): string | null {
  if (!entry.airsAt) return null;
  const at = new Date(entry.airsAt);
  return Number.isNaN(at.getTime()) ? null : at.toLocaleTimeString(undefined, { hour: "numeric", minute: "2-digit" });
}

/** "Today", "Tomorrow", or the weekday and date. */
export function calendarDayLabel(day: Date, now = new Date()): string {
  const today = new Date(now.getFullYear(), now.getMonth(), now.getDate());
  const diff = Math.round((day.getTime() - today.getTime()) / 86_400_000);
  if (diff === 0) return "Today";
  if (diff === 1) return "Tomorrow";
  if (Number.isNaN(diff)) return "Date unknown";
  return day.toLocaleDateString(undefined, { weekday: "short", month: "short", day: "numeric" });
}

/**
 * The next thing on the calendar not yet watched, from today on, or null —
 * the Shelf's lead when nothing is in progress and the watchlist is empty.
 */
export function nextAiring(entries: readonly CalendarEntry[], now = new Date()): CalendarEntry | null {
  const startOfToday = new Date(now.getFullYear(), now.getMonth(), now.getDate()).getTime();
  let best: { entry: CalendarEntry; time: number } | null = null;
  for (const entry of entries) {
    if (entry.watched) continue;
    const day = calendarEntryDay(entry).getTime();
    if (Number.isNaN(day) || day < startOfToday) continue;
    // The instant where one is known, so two the same day keep their order.
    const at = entry.airsAt ? new Date(entry.airsAt).getTime() : day;
    const time = Number.isNaN(at) ? day : at;
    if (!best || time < best.time) best = { entry, time };
  }
  return best?.entry ?? null;
}
