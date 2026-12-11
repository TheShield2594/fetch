import { describe, expect, it } from "vitest";
import { TV_SYNC_SCHEMA, type TvSyncKeyType, type TvSyncRankingField } from "./tv-sync-schema";
import {
  ANY_RESOLUTION,
  AUDIO_FORMATS,
  DEFAULT_RANKING_RULES,
  MDBLIST_FEATURE,
  MDBLIST_RATING_SOURCES,
  RANKING_RULES_KEY,
  RELEASE_SOURCES,
  STREAM_LANGUAGES,
  STREAM_RESOLUTIONS,
  TV_SETTING_FIELDS,
  VIDEO_CODECS,
  type TvSettingField,
} from "./tv-settings";

/*
 * The website's copy of the TV's synced settings, checked against the schema
 * the TV app generates from its own code (#1049). A key the TV doesn't have, a
 * type it doesn't store, a default or an enum value that differs fails here,
 * rather than as a setting that silently does nothing on the TV.
 *
 * When this fails after a TV change: regenerate the schema (see the header of
 * tv-sync-schema.ts), then make tv-settings.ts match it.
 */

const keyType = (feature: string, key: string): TvSyncKeyType | undefined => TV_SYNC_SCHEMA.features[feature]?.keys[key];

/**
 * A key the TV keeps on the device and ignores in a blob. The website may
 * still edit one the desktop reads from the blob (subtitle grouping); the TV
 * leaves it alone.
 */
const keptOnDevice = (feature: string, key: string): boolean =>
  TV_SYNC_SCHEMA.features[feature]?.keptOnDevice.includes(key) ?? false;

/** The blob type each kind of website control writes, as tv-settings.ts stores it. */
const writtenType = (field: TvSettingField): TvSyncKeyType => {
  switch (field.kind) {
    case "toggle":
      return "boolean";
    case "choice":
    case "color":
      return "int";
    case "number":
      return field.numberType ?? "int";
    case "multi":
      return "string_set";
    default:
      return "string";
  }
};

/**
 * Every key a website field writes: its own and the ones it keeps in step. A
 * `legacyKey` is left out: it is only read, from a blob an older TV pushed
 * before the key was retired (the current TV no longer syncs it).
 */
const touchedKeys = (field: TvSettingField): { key: string; type: TvSyncKeyType }[] => [
  { key: field.key, type: writtenType(field) },
  ...(field.kind === "choice" && field.linked ? [{ key: field.linked.key, type: "int" as const }] : []),
  ...(field.kind === "toggle" && field.offAlsoClears
    ? field.offAlsoClears.map((key) => ({ key, type: "boolean" as const }))
    : []),
];

describe("tv-settings.ts against the TV's schema", () => {
  it("only edits features the TV syncs", () => {
    const unknown = [...new Set(TV_SETTING_FIELDS.map((field) => field.feature))].filter(
      (feature) => !TV_SYNC_SCHEMA.features[feature]
    );
    expect(unknown).toEqual([]);
  });

  it("only edits keys the TV has", () => {
    const unknown = TV_SETTING_FIELDS.flatMap((field) =>
      touchedKeys(field)
        .filter(({ key }) => !keyType(field.feature, key) && !keptOnDevice(field.feature, key))
        .map(({ key }) => `${field.feature}.${key}`)
    );
    expect(unknown).toEqual([]);
  });

  it("writes each key in the type the TV stores it as", () => {
    // Every key a field writes, the ones it keeps in step included.
    const mismatched = TV_SETTING_FIELDS.flatMap((field) =>
      touchedKeys(field).flatMap(({ key, type }) => {
        const stored = keyType(field.feature, key);
        return stored && stored !== type ? [`${field.feature}.${key}: website ${type}, TV ${stored}`] : [];
      })
    );
    expect(mismatched).toEqual([]);
  });

  it("stores the ranking rules where the TV keeps them", () => {
    expect(keyType("player_settings", RANKING_RULES_KEY)).toBe("string");
  });

  it("knows the MDBList keys the TV has", () => {
    const keys = [
      "mdblist_enabled",
      "mdblist_rating_order",
      "mdblist_show_on_hero",
      ...MDBLIST_RATING_SOURCES.map((source) => `mdblist_show_${source}`),
    ];
    expect(keys.filter((key) => keyType(MDBLIST_FEATURE, key) !== (key === "mdblist_rating_order" ? "string" : "boolean"))).toEqual([]);
  });
});

/*
 * The schema has each key's type but not the values an enum-backed string may
 * hold, so these are copied from the TV's enums; keep them in step.
 */
/**
 * Fields whose website default differs from the TV's on purpose, and why. The
 * website shows what the TV does, so this should stay empty.
 */
const WEBSITE_DEFAULT_OVERRIDES: Record<string, string> = {};

describe("field defaults against the TV's (#1441)", () => {
  const sameDefault = (field: TvSettingField, tvDefault: unknown): boolean =>
    Array.isArray(tvDefault) && Array.isArray(field.defaultValue)
      ? [...new Set(field.defaultValue)].sort().join("\n") === [...new Set(tvDefault as string[])].sort().join("\n")
      : field.defaultValue === tvDefault;

  it("starts every field with a fixed TV default from it", () => {
    const tvDefaults = (field: TvSettingField): Record<string, unknown> => TV_SYNC_SCHEMA.features[field.feature]?.defaults ?? {};
    const compared = TV_SETTING_FIELDS.filter((field) => field.key in tvDefaults(field));
    expect(compared.length).toBeGreaterThan(40);
    const differences = compared
      .filter((field) => !(`${field.feature}.${field.key}` in WEBSITE_DEFAULT_OVERRIDES))
      .filter((field) => !sameDefault(field, tvDefaults(field)[field.key]))
      .map((field) => `${field.feature}.${field.key}: website ${JSON.stringify(field.defaultValue)}, TV ${JSON.stringify(tvDefaults(field)[field.key])}`);
    expect(differences).toEqual([]);
  });
});

describe("selects against the TV's enums", () => {
  const options = (feature: string, key: string) => {
    const field = TV_SETTING_FIELDS.find((f) => f.feature === feature && f.key === key);
    if (field?.kind !== "select") throw new Error(`no select ${feature}.${key}`);
    return { values: field.options.map((option) => option.value), defaultValue: field.defaultValue };
  };

  it.each([
    // HomeContentFilter.kt
    ["layout_settings", "home_content_filter", ["ALL", "MOVIES", "SHOWS", "ANIME"], "ALL"],
    // LibrarySourceMode in LibraryModels.kt; TraktSettingsDataStore.DEFAULT_LIBRARY_SOURCE_MODE
    ["trakt_settings", "library_source_mode", ["LOCAL", "TRAKT", "SIMKL", "MDBLIST", "FETCH_WEBSITE"], "TRAKT"],
    // WatchProgressSource in TraktSettingsDataStore.kt
    ["trakt_settings", "watch_progress_source", ["TRAKT", "SIMKL", "MDBLIST", "FETCH_SYNC", "FETCH_WEBSITE"], "TRAKT"],
    // SimklAnimeIdPreference.kt
    ["trakt_settings", "simkl_anime_id_preference", ["IMDB", "MAL", "KITSU", "TVDB"], "IMDB"],
  ])("%s.%s offers every value the TV has", (feature, key, values, defaultValue) => {
    expect(keyType(feature, key)).toBe("string");
    expect(options(feature, key)).toEqual({ values, defaultValue });
  });
});

describe("ranking rules against the TV's StreamRankingRules", () => {
  const fields = TV_SYNC_SCHEMA.rankingRules.fields;
  const values = (options: { value: string | number }[]) => options.map((option) => String(option.value)).sort();
  const enumValues = (field: TvSyncRankingField | undefined) => [...((field?.items ?? field)?.values ?? [])].sort();

  it("has every field, with the TV's defaults", () => {
    expect(DEFAULT_RANKING_RULES).toEqual(TV_SYNC_SCHEMA.rankingRules.defaults);
  });

  it("offers every value each enum has on the TV", () => {
    expect([...values(STREAM_RESOLUTIONS), ANY_RESOLUTION].sort()).toEqual(enumValues(fields.preferredResolution));
    expect(values(VIDEO_CODECS)).toEqual(enumValues(fields.preferredCodecs).filter((value) => value !== "UNKNOWN"));
    expect(values(AUDIO_FORMATS)).toEqual(enumValues(fields.preferredAudio));
    expect(values(RELEASE_SOURCES)).toEqual(enumValues(fields.excludedSources).filter((value) => value !== "UNKNOWN"));
    expect(values(STREAM_LANGUAGES)).toEqual(enumValues(fields.preferredLanguages));
  });
});
