import { describe, expect, it } from "vitest";
import { NAV_DESTINATIONS } from "./navDestinations";
import { SIDEBAR_MANAGE_ITEMS, SIDEBAR_NAV_ITEMS } from "./Sidebar";
import { MORE_NAV_ITEMS, PRIMARY_NAV_ITEMS } from "./MobileTabBar";

const canonical = NAV_DESTINATIONS.map((item) => item.to);
/** Whether `paths` come in the order NAV_DESTINATIONS lists them. */
const inCanonicalOrder = (paths: string[]) => {
  const at = paths.map((path) => canonical.indexOf(path));
  return at.every((index, i) => index >= 0 && (i === 0 || index > at[i - 1]!));
};

// #1072: the rail, the More sheet and the palette each listed Calendar, History
// and Stats in a different order. The palette's half is in CommandPalette.test.
describe("NAV_DESTINATIONS", () => {
  it("is the rail's order: the six places to look, then Lists, then TV and Settings", () => {
    expect(NAV_DESTINATIONS.map((item) => item.label)).toEqual([
      "Shelf", "Discover", "Search", "Calendar", "History", "Stats", "Lists", "TV", "Settings",
    ]);
  });

  it("orders the rail's rows", () => {
    expect(inCanonicalOrder([...SIDEBAR_NAV_ITEMS, ...SIDEBAR_MANAGE_ITEMS].map((item) => item.to))).toBe(true);
  });

  it("orders the tab bar and the More sheet, which between them hold every destination", () => {
    expect(inCanonicalOrder(PRIMARY_NAV_ITEMS.map((item) => item.to))).toBe(true);
    expect(MORE_NAV_ITEMS.map((item) => item.label)).toEqual(["Calendar", "History", "Stats", "TV", "Settings"]);
    expect([...PRIMARY_NAV_ITEMS, ...MORE_NAV_ITEMS]).toHaveLength(NAV_DESTINATIONS.length);
  });

  it("keeps only TV and Settings from a kids profile", () => {
    expect(NAV_DESTINATIONS.filter((item) => item.adultOnly).map((item) => item.to)).toEqual(["/tv", "/settings"]);
  });
});
