import { describe, expect, it } from "vitest";
import type { TvAddon } from "../../api";
import { failingMatcher } from "./HelpAddonsSection";

const addon = (id: string, name: string) => ({ id, name }) as TvAddon;

describe("failingMatcher", () => {
  it("judges an addon the report matched by id by that entry alone", () => {
    const isFailing = failingMatcher([
      { name: "Torrents", addonId: "a", enabled: true, status: "ok" },
      { name: "torrents ", enabled: true, status: "failing" },
    ]);
    expect(isFailing(addon("a", "Torrents"))).toBe(false);
    expect(isFailing(addon("b", "torrents"))).toBe(true);
  });

  it("matches a failing addon by id", () => {
    const isFailing = failingMatcher([{ name: "Subs", addonId: "s", enabled: true, status: "failing" }]);
    expect(isFailing(addon("s", "Renamed"))).toBe(true);
    expect(isFailing(addon("t", "Subs"))).toBe(false);
  });
});
