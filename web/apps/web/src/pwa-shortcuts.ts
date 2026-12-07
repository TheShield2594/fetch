/**
 * The routes offered as long-press shortcuts on the installed app's icon.
 *
 * Everything the tab bar reaches directly — its four tabs — minus the Shelf,
 * which is start_url and would be a long-press target for the page a plain tap
 * already opens; plus the Calendar, the one page people come back to on a
 * schedule rather than when they think of it (#1079).
 *
 * Each has a 96px icon in public/icons, drawn by scripts/generate-icons.mjs:
 * the page's own nav glyph on the app icon's tile.
 *
 * It cannot import components/MobileTabBar.tsx directly: this is read by
 * vite.config.ts while the config is being loaded, and that module pulls in
 * React and lucide-react, neither of which belongs in a Vite config's module
 * graph. pwa-shortcuts.test.ts asserts the two agree, so a renamed or moved tab
 * fails the build rather than leaving a shortcut pointing at a dead route.
 */
export const PWA_SHORTCUTS: { label: string; url: string; icon: string }[] = [
  { label: "Discover", url: "/discover", icon: "/icons/shortcut-discover.png" },
  { label: "Search", url: "/search", icon: "/icons/shortcut-search.png" },
  { label: "Lists", url: "/lists", icon: "/icons/shortcut-lists.png" },
  { label: "Calendar", url: "/calendar", icon: "/icons/shortcut-calendar.png" },
];
