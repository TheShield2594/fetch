import { NAV_DESTINATIONS } from "../components/navDestinations";

const label = (to: string) => NAV_DESTINATIONS.find((item) => item.to === to)?.label ?? to;

/**
 * G, then a letter: the pages a keyboard can go to from anywhere (#1074). TV
 * and Settings are left out, since a kids profile is kept from both.
 */
export const GO_TO_SHORTCUTS: readonly { key: string; to: string; label: string }[] = [
  { key: "h", to: "/" },
  { key: "d", to: "/discover" },
  { key: "s", to: "/search" },
  { key: "l", to: "/lists" },
  { key: "c", to: "/calendar" },
  { key: "y", to: "/history" },
  { key: "t", to: "/stats" },
].map((shortcut) => ({ ...shortcut, label: label(shortcut.to) }));
