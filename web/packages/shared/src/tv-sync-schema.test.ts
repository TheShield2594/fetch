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
    const keys = ["mdblist_enabled", "mdblist_rating_order", ...MDBLIST_RATING_SOURCES.map((source) => `mdblist_show_${source}`)];
    expect(keys.filter((key) => keyType(MDBLIST_FEATURE, key) !== (key === "mdblist_rating_order" ? "string" : "boolean"))).toEqual([]);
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
