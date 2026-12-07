import { BarChart3, CalendarDays, Compass, History, Library, List, Search, Settings, Tv, type LucideIcon } from "lucide-react";

export type NavDestination = {
  to: string;
  label: string;
  icon: LucideIcon;
  /** Current only on this exact path (the Shelf, at `/`). */
  end?: boolean;
  /** Kept from a kids profile, as KidsGate keeps the routes. */
  adultOnly?: boolean;
};

/**
 * Every destination, in the one order the app lists them (#1072).
 *
 * The rail, the phone's More sheet and the ⌘K palette each read this, so
 * Calendar, History and Stats come in the same order wherever they are listed.
 * The rail's order is the canonical one: the six places to look at what you
 * watch, then Lists, then the two places you change things.
 */
export const NAV_DESTINATIONS: readonly NavDestination[] = [
  { to: "/", label: "Shelf", icon: Library, end: true },
  { to: "/discover", label: "Discover", icon: Compass },
  { to: "/search", label: "Search", icon: Search },
  { to: "/calendar", label: "Calendar", icon: CalendarDays },
  { to: "/history", label: "History", icon: History },
  { to: "/stats", label: "Stats", icon: BarChart3 },
  { to: "/lists", label: "Lists", icon: List },
  { to: "/tv", label: "TV", icon: Tv, adultOnly: true },
  { to: "/settings", label: "Settings", icon: Settings, adultOnly: true },
];

/** The destinations at these paths, in canonical order. */
export const destinationsAt = (paths: readonly string[]): NavDestination[] =>
  NAV_DESTINATIONS.filter((item) => paths.includes(item.to));
