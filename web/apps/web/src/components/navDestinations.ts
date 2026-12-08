import { BarChart3, CalendarDays, Compass, History, Library, List, Search, Settings, Tv, type LucideIcon } from "lucide-react";

export type NavDestination = {
  to: string;
  label: string;
  /**
   * The name's key in the shell catalogue (src/i18n/en.json), which the rail
   * and the tab bar render (#1175). `label` stays for the surfaces not moved
   * over yet (the More sheet, the palette).
   */
  labelKey: string;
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
  { to: "/", label: "Shelf", labelKey: "shell.nav.shelf", icon: Library, end: true },
  { to: "/discover", label: "Discover", labelKey: "shell.nav.discover", icon: Compass },
  { to: "/search", label: "Search", labelKey: "shell.nav.search", icon: Search },
  { to: "/calendar", label: "Calendar", labelKey: "shell.nav.calendar", icon: CalendarDays },
  { to: "/history", label: "History", labelKey: "shell.nav.history", icon: History },
  { to: "/stats", label: "Stats", labelKey: "shell.nav.stats", icon: BarChart3 },
  { to: "/lists", label: "Lists", labelKey: "shell.nav.lists", icon: List },
  { to: "/tv", label: "TV", labelKey: "shell.nav.tv", icon: Tv, adultOnly: true },
  { to: "/settings", label: "Settings", labelKey: "shell.nav.settings", icon: Settings, adultOnly: true },
];

/** The destinations at these paths, in canonical order. */
export const destinationsAt = (paths: readonly string[]): NavDestination[] =>
  NAV_DESTINATIONS.filter((item) => paths.includes(item.to));

/*
 * The phone's tab bar (MobileTabBar) and the More sheet behind its fifth slot.
 *
 * Five tabs is the platform convention, and the practical ceiling: with eight,
 * the bar's labels could not shrink below their own width, so at 320px it
 * overflowed by 24px. Everything past the fifth slot lives behind "More".
 *
 * The four are what the product is for: what you have (Shelf), what you might
 * want (Discover), finding a title (Search), and the lists you keep (Lists).
 * Search was a circle of its own beside the pill for a while, which left the
 * pill five tabs in a narrower space — at 375px "Discover" and "Calendar" ran
 * together — and gave its slot to Stats, a page most people open now and then.
 * Calendar, History, Stats, the TV and Settings are a tap further, in More.
 */
export const PRIMARY_NAV_ITEMS: NavDestination[] = destinationsAt(["/", "/discover", "/search", "/lists"]);

/** Everything else, in the order the rail and the palette list it (#1072). */
export const MORE_NAV_ITEMS: NavDestination[] = NAV_DESTINATIONS.filter((item) => !PRIMARY_NAV_ITEMS.includes(item));

/** Whether `item` is the page at `pathname`, for the tab bar and the More sheet. */
export const isNavItemActive = (item: NavDestination, pathname: string) =>
  (item.end ? pathname === item.to : pathname.startsWith(item.to)) ||
  // Signing in a TV is part of the TV's section, though it has its own address.
  (item.to === "/tv" && pathname === "/pair");
