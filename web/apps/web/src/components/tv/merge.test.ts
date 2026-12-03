import { describe, expect, it } from "vitest";
import type { TvSettingsDocument } from "@fetch/shared/tv-settings";
import type { Collection, HomeRow } from "../../api";
import { mergeCollections, mergeHomeLayout, mergeKeys, mergeOrder, mergeTvSettings, packName, sameValue } from "./merge";

describe("sameValue", () => {
  it("ignores the order object keys were written in, but not array order", () => {
    expect(sameValue({ a: 1, b: { c: 2, d: 3 } }, { b: { d: 3, c: 2 }, a: 1 })).toBe(true);
    expect(sameValue([1, 2], [2, 1])).toBe(false);
    expect(sameValue(undefined, undefined)).toBe(true);
    expect(sameValue(undefined, null)).toBe(false);
  });
});

describe("mergeKeys", () => {
  const base = { a: 1, b: 1, c: 1 };

  it("keeps their changes to keys I didn't touch and mine to keys they didn't", () => {
    const { merged, conflicts } = mergeKeys(base, { ...base, a: 2 }, { ...base, b: 3, d: 4 });
    expect(merged).toEqual({ a: 2, b: 3, c: 1, d: 4 });
    expect(conflicts).toEqual([]);
  });

  it("removes a key I removed, and adds one I added", () => {
    const { merged } = mergeKeys(base, { a: 1, b: 1, e: 5 }, { ...base, b: 2 });
    expect(merged).toEqual({ a: 1, b: 2, e: 5 });
  });

  it("isn't a conflict when both sides made the same change", () => {
    expect(mergeKeys(base, { ...base, a: 9 }, { ...base, a: 9 }).conflicts).toEqual([]);
  });

  it("reports a key both sides changed differently, taking the side asked for", () => {
    const mine = { ...base, a: 2 };
    const theirs = { ...base, a: 3 };
    expect(mergeKeys(base, mine, theirs, "theirs")).toEqual({ merged: { ...base, a: 3 }, conflicts: ["a"] });
    expect(mergeKeys(base, mine, theirs, "mine")).toEqual({ merged: { ...base, a: 2 }, conflicts: ["a"] });
  });

  it("treats removed on one side and changed on the other as a conflict", () => {
    const { merged, conflicts } = mergeKeys(base, { b: 1, c: 1 }, { ...base, a: 7 }, "mine");
    expect(conflicts).toEqual(["a"]);
    expect(merged).toEqual({ b: 1, c: 1 });
  });
});

describe("mergeOrder", () => {
  const base = ["a", "b", "c"];

  it("takes my order when only I moved things, with their new items after their neighbour", () => {
    const { order, conflict } = mergeOrder(base, ["c", "a", "b"], ["a", "b", "d", "c"], ["a", "b", "c", "d"]);
    expect(conflict).toBe(false);
    expect(order).toEqual(["c", "a", "b", "d"]);
  });

  it("takes their order when only they moved things", () => {
    expect(mergeOrder(base, base, ["b", "a", "c"], base)).toEqual({ order: ["b", "a", "c"], conflict: false });
  });

  it("doesn't count an item added or removed as a move", () => {
    expect(mergeOrder(base, ["a", "c"], ["a", "b", "c", "d"], ["a", "c", "d"]).conflict).toBe(false);
  });

  it("is a conflict when both moved things differently", () => {
    const mine = ["c", "a", "b"];
    const theirs = ["b", "a", "c"];
    expect(mergeOrder(base, mine, theirs, base, "theirs")).toEqual({ order: theirs, conflict: true });
    expect(mergeOrder(base, mine, theirs, base, "mine")).toEqual({ order: mine, conflict: true });
  });
});

describe("mergeTvSettings", () => {
  const pref = (value: string) => ({ type: "string", value });
  const base: TvSettingsDocument = {
    version: 1,
    features: { player_settings: { stream_auto_play_mode: pref("MANUAL"), subtitle_language: pref("en") } },
    track_preference: { a: 1 },
  };

  it("keeps the TV's queue and other keys while putting my edited key back", () => {
    const mine: TvSettingsDocument = {
      ...base,
      features: { player_settings: { ...base.features!.player_settings, stream_auto_play_mode: pref("BEST_MATCH") } },
    };
    const theirs: TvSettingsDocument = {
      ...base,
      features: {
        player_settings: { ...base.features!.player_settings, subtitle_language: pref("fr") },
        hidden_titles: {},
      },
      track_preference: { a: 2 },
      episode_queue: ["x"],
    };

    const { merged, conflicts } = mergeTvSettings(base, mine, theirs);

    expect(conflicts).toEqual([]);
    expect(merged).toEqual({
      version: 1,
      features: {
        player_settings: { stream_auto_play_mode: pref("BEST_MATCH"), subtitle_language: pref("fr") },
        hidden_titles: {},
      },
      track_preference: { a: 2 },
      episode_queue: ["x"],
    });
  });

  it("names a setting both sides changed by its label", () => {
    const at = (mode: string): TvSettingsDocument => ({
      ...base,
      features: { player_settings: { ...base.features!.player_settings, stream_auto_play_mode: pref(mode) } },
    });
    const result = mergeTvSettings(base, at("BEST_MATCH"), at("FIRST_STREAM"), "mine");
    expect(result.conflicts).toEqual(["When you pick a title"]);
    expect((result.merged.features!.player_settings as Record<string, unknown>).stream_auto_play_mode).toEqual(pref("BEST_MATCH"));
  });

  it("names a key it has no form for by its path", () => {
    const at = (value: string): TvSettingsDocument => ({ ...base, features: { other: { thing: pref(value) } } });
    expect(mergeTvSettings(at("a"), at("b"), at("c")).conflicts).toEqual(["other.thing"]);
  });
});

describe("mergeTvSettings: ranking rules and badge packs, field by field", () => {
  const rules = (value: Record<string, unknown>): TvSettingsDocument => ({
    features: { player_settings: { stream_ranking_rules: { type: "string", value: JSON.stringify(value) } } },
  });
  const ranking = (doc: TvSettingsDocument) =>
    JSON.parse((doc.features!.player_settings as Record<string, { value: string }>).stream_ranking_rules!.value) as Record<string, unknown>;

  it("keeps a ranking edit from each side when they touch different fields", () => {
    const base = rules({ maxPerSource: 2 });
    const { merged, conflicts } = mergeTvSettings(
      base,
      rules({ maxPerSource: 2, excludedAudio: ["MP3"] }),
      rules({ maxPerSource: 2, preferredReleaseGroups: ["FLUX"] })
    );
    expect(conflicts).toEqual([]);
    expect(ranking(merged)).toEqual({ maxPerSource: 2, excludedAudio: ["MP3"], preferredReleaseGroups: ["FLUX"] });
  });

  it("merges list fields as sets and reports a field both changed", () => {
    const base = rules({ excludedKeywords: ["HC"], maxResults: 5 });
    const { merged, conflicts } = mergeTvSettings(
      base,
      rules({ excludedKeywords: ["HC", "KORSUB"], maxResults: 10 }),
      rules({ excludedKeywords: [], maxResults: 20 }),
      "mine"
    );
    expect(conflicts).toEqual(["Best match ranking"]);
    expect(ranking(merged)).toEqual({ excludedKeywords: ["KORSUB"], maxResults: 10 });
  });

  it("merges badge packs by address, and drops the key when none are left", () => {
    const packs = (...imports: Record<string, unknown>[]): TvSettingsDocument => ({
      features: { stream_badge_settings: { stream_badge_rules: { type: "string", value: JSON.stringify({ imports }) } } },
    });
    const a = { sourceUrl: "https://a", filters: [{ name: "A", pattern: "a" }], isActive: true };
    const b = { sourceUrl: "https://b", filters: [{ name: "B", pattern: "b" }], isActive: false };
    const aOff = { ...a, filters: [{ name: "A", pattern: "a", isEnabled: false }] };
    // I turned a badge off; the TV added a pack.
    const { merged, conflicts } = mergeTvSettings(packs(a), packs(aOff), packs(a, b));
    expect(conflicts).toEqual([]);
    const stored = (merged.features!.stream_badge_settings as Record<string, { value: string }>).stream_badge_rules!.value;
    expect(JSON.parse(stored)).toEqual({ imports: [aOff, b] });

    // Each side switched off a different badge of a pack whose badges have no ids: both stand.
    const two = { sourceUrl: "https://a", filters: [{ name: "A", pattern: "a" }, { name: "B", pattern: "b" }], isActive: true };
    const switched = mergeTvSettings(
      packs(two),
      packs({ ...two, filters: [{ name: "A", pattern: "a", isEnabled: false }, { name: "B", pattern: "b" }] }),
      packs({ ...two, filters: [{ name: "A", pattern: "a" }, { name: "B", pattern: "b", isEnabled: false }] })
    );
    expect(switched.conflicts).toEqual([]);
    const switchedStored = (switched.merged.features!.stream_badge_settings as Record<string, { value: string }>).stream_badge_rules!.value;
    expect((JSON.parse(switchedStored) as { imports: { filters: { isEnabled?: boolean }[] }[] }).imports[0]!.filters.map((f) => f.isEnabled)).toEqual([false, false]);

    // Packs added on both sides past the TV's three: one in use, the extra one left out and said so.
    const c = { sourceUrl: "https://c", filters: [{ name: "C", pattern: "c" }], isActive: true };
    const d = { sourceUrl: "https://d", filters: [{ name: "D", pattern: "d" }], isActive: true };
    const capped = mergeTvSettings(packs(a, b), packs(a, b, c), packs(a, b, d));
    const kept = JSON.parse((capped.merged.features!.stream_badge_settings as Record<string, { value: string }>).stream_badge_rules!.value) as {
      imports: { sourceUrl: string; isActive: boolean }[];
    };
    expect(kept.imports).toHaveLength(3);
    expect(kept.imports.filter((pack) => pack.isActive)).toHaveLength(1);
    // The pack left out is named in the notice, so it can be added again.
    expect(capped.conflicts.some((label) => /^Stream badges: “[cd]” left out/.test(label))).toBe(true);

    // Packs that differ only in a query get different names, and the query isn't shown.
    const q = (query: string) => ({ sourceUrl: `https://example.com/badges.json?${query}`, filters: [{ name: query, pattern: query }], isActive: false });
    const twoDropped = mergeTvSettings(packs(a, b), packs(a, b, q("pack=x&token=s1")), packs(a, b, q("pack=y&token=s2")));
    const dropLabels = twoDropped.conflicts.filter((label) => label.includes("left out"));
    expect(new Set(dropLabels).size).toBe(dropLabels.length);
    expect(dropLabels.join(" ")).not.toContain("token");
    // Each dropped pack is told apart by its whole address, whatever its label reads (#1229).
    const dropIds = (twoDropped.conflictIds ?? []).filter((id) => id.includes("dropped"));
    expect(dropIds).toHaveLength(dropLabels.length);
    expect(new Set(dropIds).size).toBe(dropIds.length);
    expect(dropIds.every((id) => id.includes("token="))).toBe(true);
    expect(twoDropped.conflictIds).toHaveLength(twoDropped.conflicts.length);
    // Two queries a four-digit hash would have named alike.
    expect(packName("https://example.com/badges.json?pack=95")).not.toBe(packName("https://example.com/badges.json?pack=530"));

    // One side edited a pack the other removed: the edit stands.
    const edited = mergeTvSettings(packs(a, b), packs(aOff, b), packs(b));
    const editedStored = (edited.merged.features!.stream_badge_settings as Record<string, { value: string }>).stream_badge_rules!.value;
    expect((JSON.parse(editedStored) as { imports: { sourceUrl: string }[] }).imports.map((pack) => pack.sourceUrl)).toContain("https://a");

    // I removed the only pack while the TV changed nothing in it.
    const removed = mergeTvSettings(packs(a), { features: { stream_badge_settings: {} } }, packs(a));
    expect((removed.merged.features?.stream_badge_settings as Record<string, unknown> | undefined)?.stream_badge_rules).toBeUndefined();

    // Both sides changed the packs, and between them took every one out.
    const emptied = mergeTvSettings(packs(a, b), packs(b), packs(a));
    expect((emptied.merged.features?.stream_badge_settings as Record<string, unknown> | undefined)?.stream_badge_rules).toBeUndefined();
  });
});

describe("mergeHomeLayout", () => {
  const row = (key: string, hidden = false): HomeRow => ({
    key,
    title: key.toUpperCase(),
    defaultTitle: key.toUpperCase(),
    hidden,
    source: "builtin",
    addonName: null,
    type: null,
    available: true,
  });
  const base = [row("a"), row("b"), row("c")];

  it("merges a hide here with a move on the TV, and keeps a row the TV added", () => {
    const mine = [row("a"), row("b", true), row("c")];
    const theirs = [row("c"), row("a"), row("b"), row("d")];
    const { merged, conflicts } = mergeHomeLayout(base, mine, theirs);
    expect(conflicts).toEqual([]);
    expect(merged.map((r) => [r.key, r.hidden])).toEqual([
      ["c", false],
      ["a", false],
      ["b", true],
      ["d", false],
    ]);
  });

  it("drops a row that has gone since loading", () => {
    const { merged } = mergeHomeLayout(base, [row("c"), row("a"), row("b")], [row("a"), row("c")]);
    expect(merged.map((r) => r.key)).toEqual(["c", "a"]);
  });

  it("isn't a conflict when only one side changed whether a row shows, or both made the same change", () => {
    const hiddenBase = [row("a", true), row("b")];
    const { conflicts } = mergeHomeLayout(hiddenBase, [row("a", false), row("b")], [row("a", true), row("b", true)]);
    expect(conflicts).toEqual([]);
    const both = mergeHomeLayout(base, [row("a", true), row("b"), row("c")], [row("a"), row("b"), row("c")]);
    expect(both.conflicts).toEqual([]);
  });

  it("isn't a conflict to hide or rename a row that has gone since loading", () => {
    const renamed = { ...row("a", true), title: "Mine" };
    const { merged, conflicts } = mergeHomeLayout(base, [renamed, row("b"), row("c")], [row("b"), row("c")]);
    expect(conflicts).toEqual([]);
    expect(merged.map((r) => r.key)).toEqual(["b", "c"]);
  });

  it("keeps a reset name reset when the catalog's own name changed meanwhile", () => {
    const renamedBase = [{ ...row("a"), title: "Films" }, row("b"), row("c")];
    const reset = [row("a"), row("b"), row("c")];
    const theirs = [{ ...row("a"), title: "Films", defaultTitle: "Popular" }, row("b"), row("c")];
    // The server's own name moved on; the rename made before is still there.
    const { merged, conflicts } = mergeHomeLayout(renamedBase, reset, theirs);
    expect(conflicts).toEqual([]);
    expect(merged[0]).toMatchObject({ title: "Popular", defaultTitle: "Popular" });
  });

  it("keeps a rename made here when the catalog's own name changed meanwhile", () => {
    const renamed = [{ ...row("a"), title: "Films" }, row("b"), row("c")];
    const theirs = [{ ...row("a"), title: "Popular", defaultTitle: "Popular" }, row("b"), row("c")];
    const { merged } = mergeHomeLayout(base, renamed, theirs);
    expect(merged[0]).toMatchObject({ title: "Films", defaultTitle: "Popular" });
  });

  it("reports the order when both sides moved rows differently", () => {
    const { conflicts } = mergeHomeLayout(base, [row("b"), row("a"), row("c")], [row("c"), row("b"), row("a")]);
    expect(conflicts).toEqual(["The order of the rows"]);
  });
});

describe("mergeCollections", () => {
  const collection = (id: string, title = id): Collection => ({ id, title, folders: [] });
  const base = [collection("a"), collection("b")];

  it("keeps a row added here and one added on the TV", () => {
    const { merged, conflicts } = mergeCollections(base, [...base, collection("mine")], [...base, collection("tv")]);
    expect(conflicts).toEqual([]);
    expect(merged.map((c) => c.id)).toEqual(["a", "b", "mine", "tv"]);
  });

  it("takes my edit to one row and the TV's to another", () => {
    const { merged, conflicts } = mergeCollections(
      base,
      [collection("a", "Mine"), collection("b")],
      [collection("a"), collection("b", "TV's")]
    );
    expect(conflicts).toEqual([]);
    expect(merged).toEqual([collection("a", "Mine"), collection("b", "TV's")]);
  });

  it("reports a row edited on both sides by its title, or removed here and edited there", () => {
    expect(mergeCollections(base, [collection("a", "Mine"), collection("b")], [collection("a", "TV's"), collection("b")]).conflicts).toEqual([
      'The folder row "Mine"',
    ]);
    const removed = mergeCollections(base, [collection("b")], [collection("a", "TV's"), collection("b")], "mine");
    expect(removed.conflicts).toEqual(['The folder row "TV\'s"']);
    expect(removed.merged).toEqual([collection("b")]);
  });
});
