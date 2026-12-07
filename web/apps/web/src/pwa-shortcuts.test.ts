import { existsSync, readFileSync } from "node:fs";
import { join } from "node:path";
import { describe, expect, it } from "vitest";
import { PWA_SHORTCUTS } from "./pwa-shortcuts";
import { MORE_NAV_ITEMS, PRIMARY_NAV_ITEMS } from "./components/MobileTabBar";

// Everything the bar reaches with one tap: the pill's four tabs.
const BAR_DESTINATIONS = PRIMARY_NAV_ITEMS;

// The shortcuts beyond the bar's tabs, each a real destination in More.
const EXTRA_SHORTCUTS = ["/calendar"];

const PUBLIC_DIR = join(__dirname, "..", "public");

// The shortcut list is duplicated out of MobileTabBar so that vite.config.ts can
// read it without pulling React into the config's module graph. These are the
// checks that keep the duplicate honest.
describe("PWA shortcuts", () => {
  it("points every shortcut at a route the nav actually has, under its own name", () => {
    const navRoutes = new Map([...BAR_DESTINATIONS, ...MORE_NAV_ITEMS].map((item) => [item.to, item.label]));

    for (const shortcut of PWA_SHORTCUTS) {
      expect(navRoutes.get(shortcut.url)).toBe(shortcut.label);
    }
  });

  it("covers every one-tap destination except the one start_url already opens, then the Calendar", () => {
    // A shortcut to "/" would be a long-press target for the page the icon
    // opens on a plain tap.
    expect(PWA_SHORTCUTS.map((shortcut) => shortcut.url)).toEqual([
      ...BAR_DESTINATIONS.filter((item) => item.to !== "/").map((item) => item.to),
      ...EXTRA_SHORTCUTS,
    ]);
  });

  // #1079: the launcher drew a blank circle beside every shortcut.
  it("gives every shortcut a 96px PNG icon that is in public/", () => {
    for (const shortcut of PWA_SHORTCUTS) {
      const file = join(PUBLIC_DIR, shortcut.icon);
      expect(existsSync(file), shortcut.icon).toBe(true);
      const png = readFileSync(file);
      // PNG signature, then the IHDR's width and height.
      expect(png.subarray(1, 4).toString("ascii")).toBe("PNG");
      expect([png.readUInt32BE(16), png.readUInt32BE(20)]).toEqual([96, 96]);
    }
  });
});
