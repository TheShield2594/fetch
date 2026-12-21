import { describe, expect, it } from "vitest";
import { readField, readTvValue, TV_SETTING_FIELDS, type TvSettingsDocument } from "./tv-settings.js";
import {
  TV_SETTINGS_ASSISTANT_FIELDS,
  applyAssistantChanges,
  assistantField,
  currentAssistantValues,
  describeAssistantSettings,
  readAssistantChanges,
} from "./tv-settings-assistant.js";

const ids = new Set(TV_SETTINGS_ASSISTANT_FIELDS.map((field) => field.id));

describe("the TV settings the AI may suggest (#1648)", () => {
  it("offers display settings only", () => {
    expect(ids.has("layout_settings.poster_card_width_dp")).toBe(true);
    expect(ids.has("layout_settings.focused_poster_backdrop_trailer_enabled")).toBe(true);
    expect(ids.has("theme_settings.selected_theme")).toBe(true);
    expect(ids.has("trailer_settings.trailer_delay_seconds")).toBe(true);
    expect(ids.has("layout_settings.continue_watching_card_style")).toBe(true);
    for (const field of TV_SETTINGS_ASSISTANT_FIELDS) {
      expect(["layout_settings", "theme_settings", "trailer_settings"]).toContain(field.feature);
      expect(["toggle", "select", "choice", "number"]).toContain(field.kind);
    }
  });

  it("never offers playback, sync, the settings mode, or Continue Watching's order and contents", () => {
    for (const id of [
      "layout_settings.continue_watching_sort_mode",
      "layout_settings.show_unaired_next_up",
      "layout_settings.next_up_from_furthest_episode",
      "layout_settings.prefer_external_meta_addon_detail",
      "experience_settings.mode",
      "layout_settings.custom_poster_url_pattern",
      "theme_settings.custom_theme_colors",
    ]) {
      expect(ids.has(id)).toBe(false);
    }
    const playback = TV_SETTING_FIELDS.filter((field) => field.feature === "player_settings");
    expect(playback.length).toBeGreaterThan(0);
    for (const field of playback) expect(ids.has(`${field.feature}.${field.key}`)).toBe(false);
  });

  it("keeps only known settings with values the form allows, each once, that change something", () => {
    const document: TvSettingsDocument = {};
    const { changes, dropped } = readAssistantChanges(document, [
      { id: "layout_settings.poster_card_width_dp", value: 140 },
      { id: "layout_settings.focused_poster_backdrop_trailer_enabled", value: "false" },
      { id: "layout_settings.continue_watching_card_style", value: "wide" },
      // Not allowed: playback, a watch-sync rule, an unknown key.
      { id: "player_settings.stream_auto_play_next_episode_enabled", value: false },
      { id: "layout_settings.continue_watching_sort_mode", value: "STREAMING_STYLE" },
      { id: "layout_settings.made_up", value: true },
      // Values the form doesn't offer.
      { id: "layout_settings.poster_card_corner_radius_dp", value: 7 },
      { id: "trailer_settings.trailer_delay_seconds", value: 60 },
      { id: "theme_settings.selected_theme", value: "NEON" },
      // Twice: the first counts.
      { id: "layout_settings.poster_card_width_dp", value: 104 },
      "nonsense",
    ]);
    expect(changes).toEqual([
      { id: "layout_settings.poster_card_width_dp", value: 140 },
      { id: "layout_settings.focused_poster_backdrop_trailer_enabled", value: false },
      { id: "layout_settings.continue_watching_card_style", value: "WIDE" },
    ].filter((change) => readField(document, assistantField(change.id)!) !== change.value));
    expect(dropped).toBe(8);
  });

  it("drops a change to the value already set", () => {
    const field = assistantField("layout_settings.poster_card_width_dp")!;
    const current = readField({}, field);
    expect(readAssistantChanges({}, [{ id: field.id, value: current }]).changes).toEqual([]);
    expect(readAssistantChanges({}, { not: "a list" })).toEqual({ changes: [], dropped: 0 });
  });

  it("applies changes as the form would, keeping linked keys in step, and puts them back", () => {
    const document: TvSettingsDocument = { features: { player_settings: { keep: { type: "boolean", value: true } } } };
    const changes = [
      { id: "layout_settings.poster_card_width_dp", value: 140 },
      { id: "trailer_settings.trailer_delay_seconds", value: 5 },
      // Skipped: not suggestible.
      { id: "player_settings.keep", value: false },
    ];
    const before = currentAssistantValues(document, changes.map((change) => change.id));
    const applied = applyAssistantChanges(document, changes);
    expect(readTvValue(applied, "layout_settings", "poster_card_width_dp")).toBe(140);
    expect(readTvValue(applied, "layout_settings", "poster_card_height_dp")).toBe(210);
    expect(readTvValue(applied, "trailer_settings", "trailer_delay_seconds")).toBe(5);
    expect(readTvValue(applied, "player_settings", "keep")).toBe(true);

    const undone = applyAssistantChanges(applied, before);
    for (const { id, value } of before) expect(readField(undone, assistantField(id)!)).toBe(value);
  });

  it("describes each setting with its current value and what it may be", () => {
    const described = describeAssistantSettings({});
    const width = described.find((entry) => entry.id === "layout_settings.poster_card_width_dp")!;
    expect(width.current).toBe(126);
    expect(width.allowed).toContainEqual({ value: 140, label: "Large" });
    const delay = described.find((entry) => entry.id === "trailer_settings.trailer_delay_seconds")!;
    expect(delay.allowed).toBe("3 to 15 (s)");
  });
});
