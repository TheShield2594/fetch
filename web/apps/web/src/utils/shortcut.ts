import { NAV_DESTINATIONS } from "../components/navDestinations";

/**
 * Whether this device labels its shortcuts with ⌘ (Apple platforms) rather
 * than Ctrl. The palette opens on either modifier (see useCommandPalette), so
 * this only decides what the hint says.
 */
export function isApplePlatform(nav: Navigator | undefined = typeof navigator === "undefined" ? undefined : navigator): boolean {
  if (!nav) return false;
  const uaData = (nav as Navigator & { userAgentData?: { platform?: string } }).userAgentData;
  const platform = uaData?.platform || nav.platform || nav.userAgent || "";
  return /mac|iphone|ipad|ipod/i.test(platform);
}

/** The visible hint for the palette shortcut: "⌘K" on Apple platforms, "Ctrl K" elsewhere. */
export function paletteShortcutHint(nav?: Navigator): string {
  return isApplePlatform(nav) ? "⌘K" : "Ctrl K";
}

/** True while typing, where a letter or "?" is a character rather than a command. */
export const isTyping = (target: EventTarget | null): boolean =>
  target instanceof HTMLElement &&
  (target.isContentEditable || /^(INPUT|TEXTAREA|SELECT)$/.test(target.tagName));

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
