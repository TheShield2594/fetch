import { describe, expect, it } from "vitest";
import {
  ARGB_WHITE,
  HIDDEN_TITLES_FEATURE,
  MDBLIST_RATING_SOURCES,
  TV_SETTING_FIELDS,
  TV_SETTING_GROUPS,
  argbAlpha,
  argbToHex,
  argbToCss,
  encodePalette,
  hexToArgb,
  isFieldDefault,
  isFieldVisible,
  mdbListSettingLabel,
  platformTag,
  readField,
  readHiddenTitles,
  readMdbListRatingSettings,
  readPalette,
  readRankingRules,
  exportRankingRules,
  importRankingRules,
  storedRankingRules,
  DEFAULT_RANKING_RULES,
  visibleMdbListSources,
  withField,
  withFieldDefault,
  withGroupsDefault,
  withMdbListRatingSettings,
  withRankingRules,
  withRestoredTitle,
  readHeroCatalogKeys,
  readPinnedCatalogKeys,
  toggleHeroCatalogKey,
  togglePinnedCatalogKey,
  tvCatalogKey,
  withHeroCatalogKeys,
  withPinnedCatalogKeys,
  type TvSettingField,
  type TvSettingsDocument,
} from "./tv-settings.js";

const field = (key: string): TvSettingField => {
  const found = TV_SETTING_GROUPS.flatMap((group) => group.fields).find((f) => f.key === key);
  if (!found) throw new Error(`no field ${key}`);
  return found;
};

const TV_DOCUMENT: TvSettingsDocument = {
  version: 1,
  features: {
    player_settings: {
      stream_auto_play_mode: { type: "string", value: "MANUAL" },
      some_future_setting: { type: "boolean", value: true },
      stream_ranking_rules: {
        type: "string",
        value: JSON.stringify({ preferredResolution: "FHD_1080", maxPerSource: 3 }),
      },
    },
    trailer_settings: { autoplay: { type: "boolean", value: false } },
  },
  addedByANewerTv: { anything: 1 },
};

describe("reading and writing fields", () => {
  it("reads a stored value, and the default when it is absent or the wrong type", () => {
    expect(readField(TV_DOCUMENT, field("stream_auto_play_mode"))).toBe("MANUAL");
    expect(readField(TV_DOCUMENT, field("subtitle_size"))).toBe(100);
    expect(readField({ features: { player_settings: { subtitle_size: { type: "string", value: "x" } } } }, field("subtitle_size"))).toBe(100);
  });

  it("changes one key and carries every other key, feature and field through", () => {
    const next = withField(TV_DOCUMENT, field("stream_auto_play_mode"), "BEST_MATCH");
    expect(next.features?.player_settings?.stream_auto_play_mode).toEqual({ type: "string", value: "BEST_MATCH" });
    expect(next.features?.player_settings?.some_future_setting).toEqual({ type: "boolean", value: true });
    expect(next.features?.trailer_settings).toEqual(TV_DOCUMENT.features?.trailer_settings);
    expect(next.addedByANewerTv).toEqual({ anything: 1 });
    // The input is not modified.
    expect(TV_DOCUMENT.features?.player_settings?.stream_auto_play_mode).toEqual({ type: "string", value: "MANUAL" });
  });

  it("starts a document from nothing in the TV's shape", () => {
    expect(withField({}, field("mode"), "ADVANCED")).toEqual({
      version: 1,
      features: { experience_settings: { mode: { type: "string", value: "ADVANCED" } } },
    });
    expect(withField({}, field("subtitle_bold"), true).features?.player_settings?.subtitle_bold).toEqual({
      type: "boolean",
      value: true,
    });
  });
});

describe("ranking rules", () => {
  it("reads the stored rules over the TV's defaults", () => {
    const rules = readRankingRules(TV_DOCUMENT);
    expect(rules.preferredResolution).toBe("FHD_1080");
    expect(rules.excludeCamAndTelesync).toBe(true);
    expect(rules.maxPerSource).toBe(3);
  });

  it("keeps rule fields it doesn't edit, and leaves out the no-cap size", () => {
    const next = withRankingRules(TV_DOCUMENT, { ...readRankingRules(TV_DOCUMENT), preferHdr: false });
    const entry = next.features?.player_settings?.stream_ranking_rules as { value: string };
    const stored = JSON.parse(entry.value) as Record<string, unknown>;
    expect(stored.preferHdr).toBe(false);
    expect(stored.maxPerSource).toBe(3);
    expect("maxSizeGb" in stored).toBe(false);
  });

  it("reads every field the TV has, and a field of the wrong type as its default", () => {
    const doc = {
      features: {
        player_settings: {
          stream_ranking_rules: {
            type: "string",
            value: JSON.stringify({ minResolution: "HD_720", excludedSources: ["CAM", "NEWER_SOURCE"], maxResults: "ten", exclude3d: false }),
          },
        },
      },
    };
    const rules = readRankingRules(doc);
    expect(rules.minResolution).toBe("HD_720");
    // A value a newer TV may know is kept rather than dropped on save.
    expect(rules.excludedSources).toEqual(["CAM", "NEWER_SOURCE"]);
    expect(rules.maxResults).toBe(0);
    expect(rules.exclude3d).toBe(false);
    expect(rules.preferOwnLibrary).toBe(true);
  });

  it("stores only what differs from the TV's defaults, as the TV does", () => {
    expect(storedRankingRules({ ...DEFAULT_RANKING_RULES })).toEqual({});
    expect(storedRankingRules({ ...DEFAULT_RANKING_RULES, excludedAudio: ["MP3"], maxPerSource: 2, future: 1 })).toEqual({
      excludedAudio: ["MP3"],
      maxPerSource: 2,
      future: 1,
    });
  });

  it("exports and imports the same rules", () => {
    const rules = { ...DEFAULT_RANKING_RULES, preferredReleaseGroups: ["FLUX"], requiredLanguages: ["ENGLISH"], minSizeGb: 1.5 };
    const result = importRankingRules(exportRankingRules(rules));
    expect(result).toEqual({ ok: true, rules, ignored: [] });
  });

  it("imports leave out what the TV couldn't read, and say so", () => {
    const result = importRankingRules(JSON.stringify({ preferredCodecs: ["HEVC", "BOGUS"], maxResults: -1, notARule: true, preferHdr: false }));
    expect(result.ok).toBe(true);
    if (!result.ok) return;
    expect(result.rules.preferredCodecs).toEqual(["HEVC"]);
    expect(result.rules.maxResults).toBe(0);
    expect(result.rules.preferHdr).toBe(false);
    expect(result.ignored.sort()).toEqual(["maxResults", "notARule", "preferredCodecs"]);
    expect("notARule" in result.rules).toBe(false);
    // A field cleaned up still counts as usable.
    expect(importRankingRules(JSON.stringify({ preferredCodecs: ["HEVC", "BOGUS"] }))).toMatchObject({
      ok: true,
      ignored: ["preferredCodecs"],
    });
  });

  it("imports the stored string form, and refuses what isn't rules", () => {
    expect(importRankingRules(JSON.stringify(JSON.stringify({ exclude3d: false }))).ok).toBe(true);
    expect(importRankingRules("[1]").ok).toBe(false);
    expect(importRankingRules("not json").ok).toBe(false);
    expect(importRankingRules(JSON.stringify({ nothing: 1 })).ok).toBe(false);
    // A list of values the TV doesn't know is nothing usable; an empty list on purpose is.
    expect(importRankingRules(JSON.stringify({ preferredCodecs: ["BOGUS"] })).ok).toBe(false);
    expect(importRankingRules(JSON.stringify({ preferredCodecs: [] })).ok).toBe(true);
  });

  it("falls back to the defaults when the stored rules aren't JSON", () => {
    const broken = { features: { player_settings: { stream_ranking_rules: { type: "string", value: "{" } } } };
    expect(readRankingRules(broken).preferHdr).toBe(true);
  });
});

describe("colours", () => {
  it("converts between ARGB ints and hex", () => {
    expect(argbToHex(ARGB_WHITE)).toBe("#ffffff");
    expect(argbAlpha(ARGB_WHITE)).toBe(255);
    expect(hexToArgb("#ffffff")).toBe(ARGB_WHITE);
    expect(hexToArgb("#000000", 0)).toBe(0);
    expect(argbToHex(hexToArgb("#12ab34", 128))).toBe("#12ab34");
    expect(argbAlpha(hexToArgb("#12ab34", 128))).toBe(128);
    expect(argbToCss(ARGB_WHITE)).toBe("rgba(255, 255, 255, 1)");
    expect(argbToCss(hexToArgb("#12ab34", 0))).toBe("rgba(18, 171, 52, 0)");
    expect(argbToCss(hexToArgb("#000000", 128))).toBe("rgba(0, 0, 0, 0.502)");
  });
});

describe("MDBList rating settings", () => {
  it("reads the TV's defaults from an empty document: off, everything shown, the TV's order", () => {
    const settings = readMdbListRatingSettings({});
    expect(settings.enabled).toBe(false);
    expect(Object.values(settings.shown).every(Boolean)).toBe(true);
    expect(settings.order).toEqual([...MDBLIST_RATING_SOURCES]);
  });

  it("reads what the TV synced, keeping its order and dropping sources it doesn't know", () => {
    const settings = readMdbListRatingSettings({
      features: {
        mdblist_settings: {
          mdblist_enabled: { type: "boolean", value: true },
          mdblist_show_trakt: { type: "boolean", value: false },
          mdblist_rating_order: { type: "string", value: "tomatoes,imdb,future_source,imdb" },
        },
      },
    });
    expect(settings.enabled).toBe(true);
    expect(settings.shown.trakt).toBe(false);
    expect(settings.order.slice(0, 2)).toEqual(["tomatoes", "imdb"]);
    expect(settings.order).toHaveLength(MDBLIST_RATING_SOURCES.length);
    expect(visibleMdbListSources(settings)).not.toContain("trakt");
  });

  it("writes the TV's keys and types, leaving the rest of the feature alone", () => {
    const document: TvSettingsDocument = {
      features: { mdblist_settings: { mdblist_show_on_hero: { type: "boolean", value: true } } },
    };
    const settings = readMdbListRatingSettings(document);
    const next = withMdbListRatingSettings(document, {
      ...settings,
      enabled: true,
      shown: { ...settings.shown, mal: false },
      order: ["mal", ...settings.order.filter((source) => source !== "mal")],
    });
    const feature = next.features?.mdblist_settings;
    expect(feature?.mdblist_show_on_hero).toEqual({ type: "boolean", value: true });
    expect(feature?.mdblist_enabled).toEqual({ type: "boolean", value: true });
    expect(feature?.mdblist_show_mal).toEqual({ type: "boolean", value: false });
    expect(feature?.mdblist_rating_order).toEqual({
      type: "string",
      value: "mal,imdb,trakt,tmdb,tomatoes,audience,letterboxd,metacritic",
    });
    expect(readMdbListRatingSettings(next).order[0]).toBe("mal");
  });

  it("writes only the keys that changed, so defaults nobody chose stay unset", () => {
    const settings = readMdbListRatingSettings({});
    const next = withMdbListRatingSettings({}, { ...settings, enabled: true });
    expect(next.features?.mdblist_settings).toEqual({ mdblist_enabled: { type: "boolean", value: true } });
    expect(withMdbListRatingSettings({}, settings)).toEqual({});
  });

  it("puts back the loaded entry when a value is set back to it", () => {
    // As stored: a TV's document carries its schema version.
    const loaded: TvSettingsDocument = {
      version: 1,
      features: { mdblist_settings: { mdblist_enabled: { type: "boolean", value: true } } },
    };
    const settings = readMdbListRatingSettings(loaded);
    const off = withMdbListRatingSettings(loaded, { ...settings, shown: { ...settings.shown, imdb: false } }, loaded);
    const backOn = withMdbListRatingSettings(off, readMdbListRatingSettings(loaded), loaded);
    expect(backOn).toEqual(loaded);
  });

  it("an undo leaves no empty feature behind when the loaded document had none", () => {
    const loaded: TvSettingsDocument = { version: 1, features: {} };
    const settings = readMdbListRatingSettings(loaded);
    const on = withMdbListRatingSettings(loaded, { ...settings, enabled: true }, loaded);
    expect(withMdbListRatingSettings(on, settings, loaded)).toEqual(loaded);
  });

  it("an undo on an empty document gives back the empty document", () => {
    const loaded = {} as TvSettingsDocument;
    const settings = readMdbListRatingSettings(loaded);
    const on = withMdbListRatingSettings(loaded, { ...settings, enabled: true }, loaded);
    expect(withMdbListRatingSettings(on, settings, loaded)).toEqual(loaded);
  });

  it("an undo on a document loaded without features leaves none behind", () => {
    const loaded = { version: 1 } as TvSettingsDocument;
    const settings = readMdbListRatingSettings(loaded);
    const on = withMdbListRatingSettings(loaded, { ...settings, enabled: true }, loaded);
    expect(withMdbListRatingSettings(on, settings, loaded)).toEqual(loaded);
  });

  it("reads and writes Show on hero, off by default, only when it changes", () => {
    const settings = readMdbListRatingSettings({});
    expect(settings.showOnHero).toBe(false);
    const on = withMdbListRatingSettings({}, { ...settings, showOnHero: true });
    expect(on.features?.mdblist_settings).toEqual({ mdblist_show_on_hero: { type: "boolean", value: true } });
    expect(readMdbListRatingSettings(on).showOnHero).toBe(true);
    const off = withMdbListRatingSettings(on, { ...readMdbListRatingSettings(on), showOnHero: false });
    expect(off.features?.mdblist_settings?.mdblist_show_on_hero).toEqual({ type: "boolean", value: false });
    expect(readMdbListRatingSettings(off).showOnHero).toBe(false);
    // Undone against the loaded document, it is unset again.
    expect(withMdbListRatingSettings(on, settings, {})).toEqual({});
  });

  it("names each key for a conflict", () => {
    expect(mdbListSettingLabel("mdblist_enabled")).toBe("Show MDBList ratings");
    expect(mdbListSettingLabel("mdblist_show_tomatoes")).toBe("Whether Rotten Tomatoes is shown");
    expect(mdbListSettingLabel("mdblist_rating_order")).toBe("The order of the ratings");
    expect(mdbListSettingLabel("mdblist_show_on_hero")).toBe("Show ratings on the Home hero");
    expect(mdbListSettingLabel("mdblist_api_key")).toBeUndefined();
  });
});

describe("the wider settings catalogue", () => {
  const settingsField = (feature: string, key: string): TvSettingField => {
    const found = TV_SETTING_FIELDS.find((f) => f.feature === feature && f.key === key);
    if (!found) throw new Error(`no field ${feature}.${key}`);
    return found;
  };

  it("never offers a key twice, or one the TV keeps on the device", () => {
    const ids = TV_SETTING_FIELDS.map((f) => `${f.feature}.${f.key}`);
    expect(new Set(ids).size).toBe(ids.length);
    // `localOnlyPlayerProfileSettingsKeys` and friends in the TV's ProfileSettingsSyncService.
    for (const deviceOnly of ["player_settings.frame_rate_matching", "player_settings.player_preference", "trailer_settings.trailer_allow_4k"]) {
      expect(ids).not.toContain(deviceOnly);
    }
  });

  // #1026: the TV removed these (#780) and leaves them out of what it reads.
  it("offers nothing the TV removed, and says which one is the desktop's alone", () => {
    const ids = TV_SETTING_FIELDS.map((f) => `${f.feature}.${f.key}`);
    expect(ids).not.toContain("player_settings.subtitle_outline_width");
    const grouping = settingsField("player_settings", "subtitle_organization_mode");
    expect(grouping.platforms).toEqual(["desktop"]);
    expect(platformTag(grouping)).toBe("Desktop only");
  });

  it("points every visibleWhen at a field of the same feature", () => {
    for (const f of TV_SETTING_FIELDS.filter((f) => f.visibleWhen)) {
      expect(TV_SETTING_FIELDS.some((p) => p.feature === f.feature && p.key === f.visibleWhen?.key)).toBe(true);
    }
  });

  it("shows a dependent field only while its parent allows it", () => {
    const surfaces = settingsField("theme_settings", "amoled_surfaces_mode");
    expect(isFieldVisible({}, surfaces)).toBe(false);
    const amoled = withField({}, settingsField("theme_settings", "amoled_mode"), true);
    expect(isFieldVisible(amoled, surfaces)).toBe(true);
    // A parent at its default counts, so the regex field waits for the regex mode.
    expect(isFieldVisible({}, settingsField("player_settings", "stream_auto_play_regex"))).toBe(false);
    // The TV looks trailers up with TMDB metadata off too (#1730).
    expect(isFieldVisible({}, settingsField("tmdb_settings", "tmdb_use_trailers"))).toBe(true);
    expect(isFieldVisible({}, settingsField("tmdb_settings", "tmdb_use_episodes"))).toBe(false);
  });

  it("turns pure-black surfaces off with AMOLED, as the TV does", () => {
    let doc = withField({}, settingsField("theme_settings", "amoled_mode"), true);
    doc = withField(doc, settingsField("theme_settings", "amoled_surfaces_mode"), true);
    doc = withField(doc, settingsField("theme_settings", "amoled_mode"), false);
    expect(doc.features?.theme_settings?.amoled_surfaces_mode).toEqual({ type: "boolean", value: false });
  });

  it("keeps the poster height at 3:2 with the width", () => {
    const doc = withField({}, settingsField("layout_settings", "poster_card_width_dp"), 140);
    expect(doc.features?.layout_settings?.poster_card_width_dp).toEqual({ type: "int", value: 140 });
    expect(doc.features?.layout_settings?.poster_card_height_dp).toEqual({ type: "int", value: 210 });
  });

  it("stores thresholds as floats and segment sets as sorted string sets", () => {
    const minutes = withField({}, settingsField("player_settings", "next_episode_threshold_minutes_before_end_v2"), 1.5);
    expect(minutes.features?.player_settings?.next_episode_threshold_minutes_before_end_v2).toEqual({ type: "float", value: 1.5 });
    const skip = settingsField("player_settings", "auto_skip_segment_types");
    const doc = withField({}, skip, ["recap", "intro", "recap"]);
    expect(doc.features?.player_settings?.auto_skip_segment_types).toEqual({ type: "string_set", value: ["intro", "recap"] });
    expect(readField(doc, skip)).toEqual(["intro", "recap"]);
  });

  it("reads the TV's older int threshold keys when the v2 ones are absent, and writes v2", () => {
    const minutes = settingsField("player_settings", "next_episode_threshold_minutes_before_end_v2");
    const percent = settingsField("player_settings", "next_episode_threshold_percent_v2");
    const legacy: TvSettingsDocument = {
      features: {
        player_settings: {
          next_episode_threshold_minutes_before_end: { type: "int", value: 1 },
          next_episode_threshold_percent: { type: "int", value: 98 },
        },
      },
    };
    expect(readField(legacy, minutes)).toBe(1);
    expect(readField(legacy, percent)).toBe(98);
    expect(readField({}, minutes)).toBe(2);
    const edited = withField(legacy, minutes, 3);
    expect(edited.features?.player_settings?.next_episode_threshold_minutes_before_end_v2).toEqual({ type: "float", value: 3 });
    expect(readField(edited, minutes)).toBe(3);
  });

  it("removes a nullable language for None rather than storing an empty one", () => {
    const secondary = settingsField("player_settings", "subtitle_secondary_language");
    const set = withField(TV_DOCUMENT, secondary, "fr");
    expect(readField(set, secondary)).toBe("fr");
    const cleared = withField(set, secondary, "");
    expect(cleared.features?.player_settings && "subtitle_secondary_language" in cleared.features.player_settings).toBe(false);
    expect(cleared.features?.player_settings?.some_future_setting).toEqual({ type: "boolean", value: true });
  });

  it("removes the Home content filter for All, as the TV does", () => {
    const filter = settingsField("layout_settings", "home_content_filter");
    expect(readField({}, filter)).toBe("ALL");
    const movies = withField(TV_DOCUMENT, filter, "MOVIES");
    expect(movies.features?.layout_settings?.home_content_filter).toEqual({ type: "string", value: "MOVIES" });
    const all = withField(movies, filter, "ALL");
    expect(all.features?.layout_settings && "home_content_filter" in all.features.layout_settings).toBe(false);
  });

  it("stores the poster URL pattern trimmed, and removes it when blank", () => {
    const pattern = settingsField("layout_settings", "custom_poster_url_pattern");
    const set = withField(TV_DOCUMENT, pattern, "  https://posters.example/{imdb_id}.jpg ");
    expect(set.features?.layout_settings?.custom_poster_url_pattern).toEqual({
      type: "string",
      value: "https://posters.example/{imdb_id}.jpg",
    });
    for (const blank of ["", "   "]) {
      const cleared = withField(set, pattern, blank);
      expect(cleared.features?.layout_settings && "custom_poster_url_pattern" in cleared.features.layout_settings).toBe(false);
      expect(readField(cleared, pattern)).toBe("");
    }
    // Clearing a pattern that was never set changes nothing.
    expect(withField(TV_DOCUMENT, pattern, "")).toBe(TV_DOCUMENT);
  });

  it("writes Discover's desktop location as a string, and nothing legacy", () => {
    const discover = settingsField("layout_settings", "discover_location");
    expect(readField({}, discover)).toBe("IN_SEARCH");
    const next = withField({}, discover, "IN_SIDEBAR");
    expect(next.features?.layout_settings).toEqual({ discover_location: { type: "string", value: "IN_SIDEBAR" } });
    expect(JSON.stringify(next)).not.toContain("search_discover_enabled");
    expect(TV_SETTING_FIELDS.some((f) => f.key === "search_discover_enabled")).toBe(false);
  });

  it("shows a stored Discover location it doesn't offer as the default, and leaves it stored", () => {
    const discover = settingsField("layout_settings", "discover_location");
    const off: TvSettingsDocument = { features: { layout_settings: { discover_location: { type: "string", value: "OFF" } } } };
    expect(readField(off, discover)).toBe("IN_SEARCH");
    const edited = withField(off, settingsField("layout_settings", "search_system_keyboard"), true);
    expect(edited.features?.layout_settings?.discover_location).toEqual({ type: "string", value: "OFF" });
  });

  it("stores auto-play's addons as a set of names, and removes the key when none are ticked", () => {
    const addons = settingsField("player_settings", "stream_auto_play_selected_addons");
    expect(readField({}, addons)).toEqual([]);
    const some = withField(TV_DOCUMENT, addons, ["Torrentio", "Comet"]);
    expect(some.features?.player_settings?.stream_auto_play_selected_addons).toEqual({ type: "string_set", value: ["Comet", "Torrentio"] });
    const none = withField(some, addons, []);
    expect(none.features?.player_settings && "stream_auto_play_selected_addons" in none.features.player_settings).toBe(false);
    // Shown only while an auto-play mode is on.
    expect(isFieldVisible(TV_DOCUMENT, addons)).toBe(false);
    expect(isFieldVisible({}, addons)).toBe(true);
  });

  it("offers Anime Skip in its own feature, off by default", () => {
    const animeSkip = settingsField("animeskip_settings", "animeskip_enabled");
    expect(readField({}, animeSkip)).toBe(false);
    expect(withField({}, animeSkip, true).features?.animeskip_settings?.animeskip_enabled).toEqual({ type: "boolean", value: true });
  });

  it("reads and writes the custom theme in the TV's encoding", () => {
    expect(readPalette("#112233,#445566,#778899")).toEqual(["#112233", "#445566", "#778899"]);
    expect(readPalette("nonsense")).toEqual(["#b75aff", "#ec70a9", "#ffb37a"]);
    expect(encodePalette(["#aabbcc", "ddeeff", "#010203"])).toBe("#AABBCC,#DDEEFF,#010203");
  });
});

describe("platform tags (#1043)", () => {
  it("marks TV-only and desktop-only fields, and leaves the rest untagged", () => {
    const byKey = (key: string) => TV_SETTING_FIELDS.find((f) => f.key === key)!;
    expect(platformTag(byKey("seek_forward_seconds"))).toBe("TV only");
    expect(platformTag(byKey("discover_location"))).toBe("Desktop only");
    expect(platformTag(byKey("stream_auto_play_mode"))).toBeNull();
    expect(platformTag({ platforms: ["tv", "desktop"] })).toBeNull();
    expect(platformTag({})).toBeNull();
  });
});

describe("resetting to defaults (#1047)", () => {
  const settingsField = (feature: string, key: string): TvSettingField => {
    const found = TV_SETTING_FIELDS.find((f) => f.feature === feature && f.key === key);
    if (!found) throw new Error(`no field ${feature}.${key}`);
    return found;
  };

  it("counts an absent key and a stored default as default, anything else as changed", () => {
    for (const f of TV_SETTING_FIELDS) {
      expect(isFieldDefault({}, f)).toBe(true);
      expect(isFieldDefault(withFieldDefault({}, f), f)).toBe(true);
    }
    const mode = field("stream_auto_play_mode");
    expect(isFieldDefault(TV_DOCUMENT, mode)).toBe(mode.defaultValue === "MANUAL");
    const width = settingsField("layout_settings", "poster_card_width_dp");
    expect(isFieldDefault(withField({}, width, 140), width)).toBe(false);
  });

  it("compares sets without regard to order", () => {
    const set: TvSettingField = { kind: "multi", feature: "player_settings", key: "a_set", label: "A set", options: [], defaultValue: ["a", "b"] };
    const stored = (value: string[]): TvSettingsDocument => ({ features: { player_settings: { a_set: { type: "string_set", value } } } });
    expect(isFieldDefault(stored(["b", "a"]), set)).toBe(true);
    expect(isFieldDefault(stored(["a"]), set)).toBe(false);
  });

  it("writes the default explicitly and keeps linked keys in step", () => {
    const width = settingsField("layout_settings", "poster_card_width_dp");
    const reset = withFieldDefault(withField({}, width, 140), width);
    expect(reset.features?.layout_settings?.poster_card_width_dp).toEqual({ type: "int", value: 126 });
    expect(reset.features?.layout_settings?.poster_card_height_dp).toEqual({ type: "int", value: 189 });
  });

  it("turns dependent toggles off with a toggle whose default is off", () => {
    const amoled = settingsField("theme_settings", "amoled_mode");
    let doc = withField({}, amoled, true);
    doc = withField(doc, settingsField("theme_settings", "amoled_surfaces_mode"), true);
    doc = withFieldDefault(doc, amoled);
    expect(doc.features?.theme_settings?.amoled_mode).toEqual({ type: "boolean", value: false });
    expect(doc.features?.theme_settings?.amoled_surfaces_mode).toEqual({ type: "boolean", value: false });
  });

  it("resets every field of the given groups and leaves the rest alone", () => {
    const playback = TV_SETTING_GROUPS.filter((group) => group.section === "playback");
    const width = settingsField("layout_settings", "poster_card_width_dp");
    const edited = withField(withField(TV_DOCUMENT, field("stream_auto_play_mode"), "BEST_MATCH"), width, 140);
    const reset = withGroupsDefault(edited, playback);
    for (const f of playback.flatMap((group) => group.fields)) expect(isFieldDefault(reset, f)).toBe(true);
    expect(readField(reset, width)).toBe(140);
    expect(reset.features?.player_settings?.some_future_setting).toEqual({ type: "boolean", value: true });
    expect(reset.addedByANewerTv).toEqual({ anything: 1 });
  });
});

describe("hidden titles (#650)", () => {
  const entry = (ids: string[], hiddenAt: number, name = ids[0]) => ({
    type: "string" as const,
    value: JSON.stringify({ ids, type: "movie", name, hiddenAt }),
  });
  const document: TvSettingsDocument = {
    version: 1,
    features: {
      [HIDDEN_TITLES_FEATURE]: {
        hide_watched: { type: "boolean", value: true },
        "title:movie:tt1": entry(["tt1", "tmdb:1"], 1, "Older"),
        "title:movie:tt2": entry(["tt2"], 2, "Newer"),
        "title:movie:broken": { type: "string", value: "{" },
        "title:movie:noids": entry([], 3),
      },
      player_settings: { subtitle_size: { type: "int", value: 120 } },
    },
  };

  it("reads the titles the TV synced, newest first, skipping damaged entries", () => {
    expect(readHiddenTitles(document).map((t) => [t.key, t.name, t.ids])).toEqual([
      ["title:movie:tt2", "Newer", ["tt2"]],
      ["title:movie:tt1", "Older", ["tt1", "tmdb:1"]],
    ]);
    expect(readHiddenTitles({})).toEqual([]);
  });

  it("restores one title and leaves everything else alone", () => {
    const next = withRestoredTitle(document, "title:movie:tt1");
    expect(readHiddenTitles(next).map((t) => t.key)).toEqual(["title:movie:tt2"]);
    expect(next.features?.player_settings).toEqual(document.features?.player_settings);
    expect(next.features?.[HIDDEN_TITLES_FEATURE]?.hide_watched).toEqual({ type: "boolean", value: true });
  });

  it("offers Hide watched as a toggle, off by default", () => {
    const hideWatched = field("hide_watched");
    expect(hideWatched.feature).toBe(HIDDEN_TITLES_FEATURE);
    expect(readField({}, hideWatched)).toBe(false);
    expect(readField(document, hideWatched)).toBe(true);
    expect(withField({}, hideWatched, true).features?.[HIDDEN_TITLES_FEATURE]?.hide_watched).toEqual({ type: "boolean", value: true });
  });
});

describe("hero catalogs and pinned Home rows (#1286)", () => {
  it("builds the TV's key for addon and folder rows, and none for others", () => {
    expect(tvCatalogKey({ key: "addon:com.cinemeta:movie:top" })).toBe("com.cinemeta_movie_top");
    // Parts are decoded; an addon id with `_` and a catalog id with `:` stay whole.
    expect(tvCatalogKey({ key: "addon:org.my_addon:Series:top%3Aweek" })).toBe("org.my_addon_series_top:week");
    expect(tvCatalogKey({ key: "addon:a:anime:b" })).toBe("a_anime_b");
    expect(tvCatalogKey({ key: "collection:c%201" })).toBe("collection_c 1");
    expect(tvCatalogKey({ key: "list:l1" })).toBeNull();
    expect(tvCatalogKey({ key: "builtin:continue_watching" })).toBeNull();
    expect(tvCatalogKey({ key: "addon:only:two" })).toBeNull();
    expect(tvCatalogKey({ key: "addon:bad%E0:movie:x" })).toBeNull();
  });

  const layout = (entries: Record<string, unknown>): TvSettingsDocument => ({ version: 1, features: { layout_settings: entries } });

  it("pins below the rows already pinned and unpins one, keeping keys it can't map", () => {
    let doc = layout({ pinned_home_catalog_keys: { type: "string", value: '["tv_only_row"]' } });
    doc = togglePinnedCatalogKey(doc, "a_movie_b");
    doc = togglePinnedCatalogKey(doc, "collection_1");
    expect(readPinnedCatalogKeys(doc)).toEqual(["tv_only_row", "a_movie_b", "collection_1"]);
    doc = togglePinnedCatalogKey(doc, "a_movie_b");
    expect(doc.features?.layout_settings?.pinned_home_catalog_keys).toEqual({
      type: "string",
      value: '["tv_only_row","collection_1"]',
    });
    expect(withPinnedCatalogKeys(doc, []).features?.layout_settings).toEqual({});
  });

  it("reads bad JSON as nothing pinned", () => {
    expect(readPinnedCatalogKeys(layout({ pinned_home_catalog_keys: { type: "string", value: "[" } }))).toEqual([]);
    expect(readPinnedCatalogKeys(layout({ pinned_home_catalog_keys: { type: "string", value: '{"a":1}' } }))).toEqual([]);
    expect(readPinnedCatalogKeys(layout({ pinned_home_catalog_keys: { type: "string", value: '[" a ","a",2,""]' } }))).toEqual(["a"]);
  });

  it("falls back to the older single hero key, and writes only the list", () => {
    const legacy = layout({ hero_catalog_key: { type: "string", value: " a_movie_b " } });
    expect(readHeroCatalogKeys(legacy)).toEqual(["a_movie_b"]);
    const next = withHeroCatalogKeys(legacy, ["a_movie_b", "c_series_d"]);
    expect(next.features?.layout_settings).toEqual({
      hero_catalog_key: { type: "string", value: " a_movie_b " },
      hero_catalog_keys: { type: "string", value: '["a_movie_b","c_series_d"]' },
    });
    // The list wins over the older key once it has something in it.
    expect(readHeroCatalogKeys(withHeroCatalogKeys(legacy, ["c_series_d"]))).toEqual(["c_series_d"]);
    expect(readHeroCatalogKeys(layout({ hero_catalog_keys: { type: "string", value: "nope" } }))).toEqual([]);
    expect(toggleHeroCatalogKey(layout({ hero_catalog_keys: { type: "string", value: '["x"]' } }), "x").features?.layout_settings).toEqual({});
  });
});
