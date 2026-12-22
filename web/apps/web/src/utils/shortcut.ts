import { storageKeys } from "./cacheKeys";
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

/** The choice for this visit, when the browser wouldn't store it. */
let unsaved: boolean | null = null;

/**
 * Whether "/", "?" and G-then-a-letter act, per browser. They can be turned
 * off (WCAG 2.1.4): speech input types stray characters that would fire them.
 * A focused card's own keys are not covered: they need the card's focus.
 */
export function singleKeyShortcutsOn(): boolean {
  if (unsaved !== null) return unsaved;
  try {
    return window.localStorage.getItem(storageKeys.singleKeyShortcuts) !== "off";
  } catch {
    return true;
  }
}

export function setSingleKeyShortcuts(on: boolean): void {
  try {
    if (on) window.localStorage.removeItem(storageKeys.singleKeyShortcuts);
    else window.localStorage.setItem(storageKeys.singleKeyShortcuts, "off");
    unsaved = null;
  } catch {
    unsaved = on;
  }
}
