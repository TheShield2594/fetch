/*
 * Installed-PWA detection, and `data-display-mode` on <html>, which carries it
 * into CSS (see the touch block in index.css).
 *
 * The installed app used to block pinch-zoom as well, to keep a stray gesture
 * from leaving it zoomed with no browser chrome around it. That fails WCAG
 * 1.4.4: Fetch's own text size stops at 125%, so pinching is the way to 200%.
 * The viewport meta is index.html's in both modes; don't add a zoom limit.
 */

type LegacyNavigator = Navigator & { standalone?: boolean };

// `display-mode` reflects the manifest's `display`, which is `standalone` here.
// The other two installed modes are matched anyway so that a launcher which
// downgrades the mode — or a later manifest change — doesn't quietly
// stop counting as installed.
const INSTALLED_MODES = ["standalone", "fullscreen", "minimal-ui"] as const;

export function isStandalone(): boolean {
  if (typeof window === "undefined") return false;
  const matchesMode = INSTALLED_MODES.some((mode) => window.matchMedia?.(`(display-mode: ${mode})`)?.matches);
  // iOS only started reporting `display-mode` for home-screen apps in 16.4;
  // `navigator.standalone` is the signal on everything older.
  return Boolean(matchesMode) || Boolean((window.navigator as LegacyNavigator).standalone);
}

/** Reflect the current display mode into <html>. */
export function applyDisplayMode(): boolean {
  const installed = isStandalone();
  document.documentElement.dataset.displayMode = installed ? "standalone" : "browser";
  return installed;
}

/**
 * Subscribe to installed/browser transitions, returning an unsubscribe.
 *
 * Launching from the home screen is a fresh document, so most of the time the
 * mode is settled before anything runs. The exception is installing from an
 * open tab: Chrome moves the live document into the installed window without
 * reloading it, so anything that reads the mode has to be told, rather than
 * waiting for a next load that never comes.
 */
export function onDisplayModeChange(handler: () => void): () => void {
  const query = window.matchMedia?.("(display-mode: browser)");
  query?.addEventListener?.("change", handler);
  return () => query?.removeEventListener?.("change", handler);
}

/** Apply the mode now, and keep it applied across those transitions. */
export function watchDisplayMode(): () => void {
  applyDisplayMode();
  return onDisplayModeChange(() => {
    applyDisplayMode();
  });
}
