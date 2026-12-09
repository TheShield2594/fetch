import { describe, expect, it } from "vitest";
import type { TvAddon } from "../../api";
import { disagreesWithReport, failingMatcher } from "./HelpAddonsSection";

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

describe("disagreesWithReport", () => {
  const listed = (id: string, enabled: boolean) => ({ id, name: id, enabled }) as TvAddon;
  const report = (addons: { addonId?: string; enabled: boolean }[]) => ({
    rows: [],
    addons: addons.map((a) => ({ name: a.addonId ?? "x", status: "ok" as const, ...a })),
  });

  it("is true while the list has an addon the TV reports the other way", () => {
    expect(disagreesWithReport([listed("a", true)], report([{ addonId: "a", enabled: false }]))).toBe(true);
  });

  it("is false once they agree, for addons the report doesn't name by id, and with no report", () => {
    expect(disagreesWithReport([listed("a", false)], report([{ addonId: "a", enabled: false }]))).toBe(false);
    expect(disagreesWithReport([listed("a", true)], report([{ enabled: false }]))).toBe(false);
    expect(disagreesWithReport([listed("a", true)], report([{ addonId: "gone", enabled: false }]))).toBe(false);
    expect(disagreesWithReport([listed("a", true)], null)).toBe(false);
  });
});
