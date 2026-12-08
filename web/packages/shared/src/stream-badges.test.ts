import { spawnSync } from "node:child_process";
import { fileURLToPath } from "node:url";
import { describe, expect, it } from "vitest";
import {
  CUSTOM_BADGE_PACK_URL,
  MAX_BADGE_FILTERS,
  addBadgeFilter,
  addBadgeGroup,
  copyBadgePackToCustom,
  customBadgePack,
  encodeBadgeRules,
  isReservedBadgePackUrl,
  removeBadgeFilter,
  updateBadgeFilter,
  STREAM_BADGE_IMPORT_MAX_STORED_BYTES,
  badgeColor,
  compileBadge,
  isBadgePackLimitReached,
  matchBadges,
  parseBadgePack,
  pastedBadgePackUrl,
  readBadgeRules,
  removeBadgePack,
  setActiveBadgePack,
  setBadgeEnabled,
  upsertBadgePack,
  withBadgeRules,
  type StreamBadgeFilter,
  type StreamBadgeImport,
  type StreamBadgeRules,
} from "./stream-badges.js";
import type { TvSettingsDocument } from "./tv-settings.js";

const filter = (name: string, pattern: string, extra: Partial<StreamBadgeFilter> = {}): StreamBadgeFilter => ({
  id: "",
  groupId: "",
  name,
  pattern,
  imageURL: "",
  isEnabled: true,
  tagColor: "",
  tagStyle: "",
  textColor: "",
  borderColor: "",
  ...extra,
});

const pack = (sourceUrl: string, filters: StreamBadgeFilter[], isActive = true): StreamBadgeImport => ({
  sourceUrl,
  filters,
  groups: [],
  isActive,
});

describe("parsing a pack", () => {
  it("keeps filters with a name and pattern, with the TV's defaults", () => {
    const result = parseBadgePack(" https://example.com/pack.json ", JSON.stringify({
      filters: [
        { name: " 4K ", pattern: "2160p", imageURL: "https://img/4k.png", type: "ignored" },
        { name: "", pattern: "x" },
        { name: "HDR", pattern: "HDR", isEnabled: false },
      ],
      groups: [{ id: "g", name: "Video" }],
    }));
    expect(result.ok).toBe(true);
    if (!result.ok) return;
    expect(result.pack.sourceUrl).toBe("https://example.com/pack.json");
    expect(result.pack.filters.map((f) => [f.name, f.isEnabled])).toEqual([["4K", true], ["HDR", false]]);
    expect(result.pack.groups).toEqual([{ id: "g", name: "Video", color: "", isExpanded: true }]);
  });

  it("refuses a file that isn't a pack, or has no usable badges", () => {
    expect(parseBadgePack("u", "nope").ok).toBe(false);
    expect(parseBadgePack("u", "[]").ok).toBe(false);
    expect(parseBadgePack("u", JSON.stringify({ filters: [{ name: "a" }] })).ok).toBe(false);
  });

  it("keeps at most the TV's filter cap, enabled ones first in line", () => {
    const filters = [
      ...Array.from({ length: 5 }, (_, i) => ({ name: `off${i}`, pattern: "x", isEnabled: false })),
      ...Array.from({ length: MAX_BADGE_FILTERS + 5 }, (_, i) => ({ name: `on${i}`, pattern: "x" })),
    ];
    const result = parseBadgePack("u", JSON.stringify({ filters }));
    expect(result.ok).toBe(true);
    if (!result.ok) return;
    expect(result.pack.filters.filter((f) => f.isEnabled)).toHaveLength(MAX_BADGE_FILTERS);
  });

  it("refuses a pack too large to sync", () => {
    const filters = Array.from({ length: 900 }, (_, i) => ({ name: `badge ${i}`, pattern: `"${"\\\\".repeat(60)}"${i}`, imageURL: `https://example.com/${"a".repeat(60)}/${i}.png` }));
    const result = parseBadgePack("u", JSON.stringify({ filters }));
    expect(result.ok).toBe(false);
    if (result.ok) return;
    expect(result.error).toContain(`${STREAM_BADGE_IMPORT_MAX_STORED_BYTES / 1024} KB`);
  });
});

describe("keeping packs", () => {
  const a = pack("https://a/pack.json", [filter("A", "a")]);
  const b = pack("https://b/pack.json", [filter("B", "b")]);

  it("adds up to three, activates the new one, and replaces one from the same address", () => {
    let rules: StreamBadgeRules = { imports: [] };
    rules = upsertBadgePack(rules, a);
    rules = upsertBadgePack(rules, b);
    expect(rules.imports.map((p) => p.isActive)).toEqual([false, true]);
    rules = upsertBadgePack(rules, pack("HTTPS://A/pack.json", [filter("A2", "a")]));
    expect(rules.imports).toHaveLength(2);
    expect(rules.imports[0]!.filters[0]!.name).toBe("A2");
    expect(rules.imports[0]!.isActive).toBe(true);
    rules = upsertBadgePack(rules, pack("https://c", [filter("C", "c")]));
    expect(isBadgePackLimitReached(rules, "https://d")).toBe(true);
    expect(isBadgePackLimitReached(rules, "https://c")).toBe(false);
  });

  it("keeps which badges were switched off when a pack is downloaded again", () => {
    let rules = upsertBadgePack({ imports: [] }, pack("https://a/pack.json", [filter("A", "a"), filter("B", "b")]));
    rules = setBadgeEnabled(rules, "https://a/pack.json", 1, false);
    rules = upsertBadgePack(rules, pack("https://a/pack.json", [filter("B", "b"), filter("A", "a"), filter("C", "c")]));
    expect(rules.imports[0]!.filters.map((f) => [f.name, f.isEnabled])).toEqual([
      ["B", false],
      ["A", true],
      ["C", true],
    ]);

    // Two badges sharing an id are matched in turn, not both to the last one.
    let twins = upsertBadgePack({ imports: [] }, pack("https://t", [filter("X", "x", { id: "dup" }), filter("Y", "y", { id: "dup" })]));
    twins = setBadgeEnabled(twins, "https://t", 0, false);
    twins = upsertBadgePack(twins, pack("https://t", [filter("X", "x", { id: "dup" }), filter("Y", "y", { id: "dup" })]));
    expect(twins.imports[0]!.filters.map((f) => f.isEnabled)).toEqual([false, true]);
    // …and by name and pattern first, when the new download swaps them.
    twins = upsertBadgePack(twins, pack("https://t", [filter("Y", "y", { id: "dup" }), filter("X", "x", { id: "dup" })]));
    expect(twins.imports[0]!.filters.map((f) => [f.name, f.isEnabled])).toEqual([
      ["Y", true],
      ["X", false],
    ]);
  });

  it("switches the active pack, removes one, and toggles a badge", () => {
    let rules = upsertBadgePack(upsertBadgePack({ imports: [] }, a), b);
    rules = setActiveBadgePack(rules, "https://a/pack.json");
    expect(rules.imports.map((p) => p.isActive)).toEqual([true, false]);
    rules = setBadgeEnabled(rules, "https://a/pack.json", 0, false);
    expect(rules.imports[0]!.filters[0]!.isEnabled).toBe(false);
    rules = removeBadgePack(rules, "https://a/pack.json");
    expect(rules.imports.map((p) => [p.sourceUrl, p.isActive])).toEqual([["https://b/pack.json", true]]);
  });

  it("round-trips through the document as the TV writes it, and leaves no key for no packs", () => {
    const doc: TvSettingsDocument = { features: { stream_badge_settings: { show_addon_logo: { type: "boolean", value: false } } } };
    const rules = upsertBadgePack({ imports: [] }, pack("https://a/pack.json", [filter("A", "a", { imageURL: "https://i/a.png" })]));
    const next = withBadgeRules(doc, rules);
    const stored = (next.features?.stream_badge_settings?.stream_badge_rules as { value: string }).value;
    expect(JSON.parse(stored)).toEqual({
      imports: [{ sourceUrl: "https://a/pack.json", filters: [{ name: "A", pattern: "a", imageURL: "https://i/a.png" }], isActive: true }],
    });
    expect(readBadgeRules(next)).toEqual(rules);
    expect(next.features?.stream_badge_settings?.show_addon_logo).toEqual({ type: "boolean", value: false });
    const cleared = withBadgeRules(next, { imports: [] });
    expect(cleared.features?.stream_badge_settings && "stream_badge_rules" in cleared.features.stream_badge_settings).toBe(false);
  });

  it("names pasted packs so they don't collide", () => {
    expect(pastedBadgePackUrl({ imports: [] })).toBe("pasted:pack-1");
    expect(pastedBadgePackUrl({ imports: [pack("pasted:pack-1", [filter("A", "a")])] })).toBe("pasted:pack-2");
  });
});

describe("matching for the preview", () => {
  it("matches the active pack's enabled badges, once per picture", () => {
    const rules = upsertBadgePack({ imports: [] }, pack("u", [
      filter("4K", "2160p", { imageURL: "https://i/4k.png" }),
      filter("UHD", "UHD", { imageURL: "https://i/4k.png" }),
      filter("HDR", "HDR", { isEnabled: false }),
      filter("Atmos", "(?i)atmos"),
    ]));
    expect(matchBadges(rules, "Film.2160p.UHD.HDR.ATMOS").map((b) => b.name)).toEqual(["4K", "Atmos"]);
  });

  it("matches as the TV's RE2 does: case-sensitive unless (?i), and skipping what RE2 can't compile", () => {
    expect(compileBadge(filter("x", "hdr")).test?.("HDR")).toBe(false);
    expect(compileBadge(filter("x", "(?i)hdr")).test?.("HDR")).toBe(true);
    expect(compileBadge(filter("x", "(?=a)b")).issue).toBe("tv-skips");
    expect(compileBadge(filter("x", "(a)\\1")).issue).toBe("tv-skips");
    expect(compileBadge(filter("x", "a".repeat(1_001))).issue).toBe("tv-skips");
    expect(compileBadge(filter("x", "\\b(?:DV|DoVi|Dolby.?Vision)\\b")).test?.("Film.DoVi.mkv")).toBe(true);
  });

  it("never stalls on a pattern built to backtrack", () => {
    // Run in a child process the test kills after a deadline, so a matcher that
    // did hang fails this test instead of hanging the whole run. Both patterns
    // take seconds or more in a backtracking engine at these lengths.
    const script = `
      const { matchBadges, upsertBadgePack } = await import(${JSON.stringify(fileURLToPath(new URL("./stream-badges.ts", import.meta.url)))});
      const filter = (name, pattern) => ({ id: "", groupId: "", name, pattern, imageURL: "", isEnabled: true, tagColor: "", tagStyle: "", textColor: "", borderColor: "" });
      const patterns = ["^(a+(b)?)+$", "^" + "a?".repeat(28) + "a".repeat(28) + "b$"];
      const rules = upsertBadgePack({ imports: [] }, { sourceUrl: "u", groups: [], isActive: true, filters: [...patterns.map((p, i) => filter("Bad" + i, p)), filter("A", "a")] });
      process.stdout.write(JSON.stringify(matchBadges(rules, "a".repeat(120) + "!").map((b) => b.name)));
    `;
    const child = spawnSync(process.execPath, ["--import", "tsx", "--input-type=module", "-e", script], {
      cwd: fileURLToPath(new URL("../../..", import.meta.url)),
      timeout: 10_000,
      encoding: "utf8",
    });
    expect(child.error, child.stderr).toBeUndefined();
    expect(child.signal).toBeNull();
    expect(JSON.parse(child.stdout)).toEqual(["A"]);
  });

  it("reads colours the way the TV does", () => {
    expect(badgeColor("#FF112233")).toBe("#112233ff");
    expect(badgeColor("112233")).toBe("#112233");
    expect(badgeColor("red")).toBeNull();
    expect(badgeColor("#123")).toBeNull();
  });
});

describe("badges made on the website (#1037)", () => {
  const ok = (result: { ok: true; rules: StreamBadgeRules } | { ok: false; error: string }): StreamBadgeRules => {
    if (!result.ok) throw new Error(result.error);
    return result.rules;
  };

  it("creates the custom pack on the first badge, and round-trips it through the document unchanged", () => {
    const rules = ok(addBadgeFilter({ imports: [] }, { name: "Remux", pattern: "(?i)remux", tagColor: "#336699", textColor: "#ffffff", newGroupName: "Source" }));
    const custom = customBadgePack(rules)!;
    expect(custom.sourceUrl).toBe(CUSTOM_BADGE_PACK_URL);
    expect(custom.isActive).toBe(true);
    expect(custom.filters).toEqual([
      expect.objectContaining({ id: "custom-1", name: "Remux", pattern: "(?i)remux", tagColor: "#336699", tagStyle: "filled", groupId: "custom-group-1" }),
    ]);
    expect(custom.groups).toEqual([{ id: "custom-group-1", name: "Source", color: "", isExpanded: true }]);
    const reread = readBadgeRules(withBadgeRules({}, rules));
    expect(reread).toEqual(rules);
    expect(encodeBadgeRules(reread)).toBe(encodeBadgeRules(rules));
    expect(matchBadges(rules, "Film.2024.REMUX.mkv").map((badge) => badge.name)).toEqual(["Remux"]);
  });

  it("refuses a pattern the TV can't compile, a blank one and a too-long one", () => {
    for (const pattern of ["(unclosed", "(?=lookahead)", "", "a".repeat(1_001)]) {
      const result = addBadgeFilter({ imports: [] }, { name: "Bad", pattern });
      expect(result.ok).toBe(false);
    }
    expect(addBadgeFilter({ imports: [] }, { name: "", pattern: "x" }).ok).toBe(false);
    expect(addBadgeFilter({ imports: [] }, { name: "X", pattern: "x", tagColor: "red" }).ok).toBe(false);
  });

  it("doesn't put a new custom pack in use over an imported one, and counts it towards the limit", () => {
    const imported = { imports: [pack("https://a.example/badges.json", [filter("4K", "2160p")])] };
    const rules = ok(addBadgeFilter(imported, { name: "Remux", pattern: "REMUX" }));
    expect(rules.imports.map((p) => [p.sourceUrl, p.isActive])).toEqual([
      ["https://a.example/badges.json", true],
      [CUSTOM_BADGE_PACK_URL, false],
    ]);
    const full = {
      imports: ["a", "b", "c"].map((host, i) => pack(`https://${host}.example/b.json`, [filter("4K", "2160p")], i === 0)),
    };
    expect(addBadgeFilter(full, { name: "Remux", pattern: "REMUX" })).toEqual({ ok: false, error: "The TV keeps 3 packs. Delete one first." });
  });

  it("edits and deletes a badge, keeping its switch, and drops the pack with its last badge", () => {
    let rules = ok(addBadgeFilter({ imports: [] }, { name: "Remux", pattern: "REMUX" }));
    rules = ok(addBadgeFilter(rules, { name: "Atmos", pattern: "Atmos" }));
    rules = setBadgeEnabled(rules, CUSTOM_BADGE_PACK_URL, 0, false);
    rules = ok(updateBadgeFilter(rules, "custom-1", { name: "REMUX", pattern: "(?i)remux", imageURL: " https://img.example/remux.png " }));
    expect(customBadgePack(rules)!.filters[0]).toEqual(
      expect.objectContaining({ id: "custom-1", name: "REMUX", pattern: "(?i)remux", imageURL: "https://img.example/remux.png", isEnabled: false })
    );
    expect(updateBadgeFilter(rules, "custom-1", { name: "REMUX", pattern: "(" }).ok).toBe(false);
    rules = removeBadgeFilter(rules, "custom-1");
    expect(customBadgePack(rules)!.filters.map((f) => f.id)).toEqual(["custom-2"]);
    rules = removeBadgeFilter(rules, "custom-2");
    expect(rules.imports).toEqual([]);
  });

  it("adds a group to the custom pack, reusing one of the same name", () => {
    expect(addBadgeGroup({ imports: [] }, "Audio").ok).toBe(false);
    const rules = ok(addBadgeFilter({ imports: [] }, { name: "Remux", pattern: "REMUX" }));
    const first = addBadgeGroup(rules, "Audio");
    if (!first.ok) throw new Error(first.error);
    const again = addBadgeGroup(first.rules, " audio ");
    if (!again.ok) throw new Error(again.error);
    expect(again.groupId).toBe(first.groupId);
    expect(customBadgePack(again.rules)!.groups).toHaveLength(1);
  });

  it("starts the custom pack from a copy of an imported one, with ids of its own", () => {
    const imported = { imports: [pack("https://a.example/badges.json", [filter("4K", "2160p"), filter("HDR", "HDR", { id: "x" }), filter("DV", "DV", { id: "x" })])] };
    const rules = ok(copyBadgePackToCustom(imported, "https://a.example/badges.json"));
    const ids = customBadgePack(rules)!.filters.map((f) => f.id);
    expect(new Set(ids).size).toBe(3);
    expect(ids.every((id) => id !== "")).toBe(true);
    expect(copyBadgePackToCustom(rules, "https://a.example/badges.json").ok).toBe(false);
  });

  it("refuses an import from the reserved fetch:// addresses", () => {
    expect(isReservedBadgePackUrl("FETCH://custom")).toBe(true);
    expect(isReservedBadgePackUrl("https://fetch.example/x.json")).toBe(false);
    expect(parseBadgePack("fetch://custom", JSON.stringify({ filters: [{ name: "4K", pattern: "2160p" }] })).ok).toBe(false);
  });
});
