/**
 * The TV app's per-profile settings, as the website edits them.
 *
 * The API stores this document without reading it (`PUT /profiles/:id/
 * settings/tv`); the TV app owns its schema. This module is the website's half
 * of that contract: the shape the TV's `ProfileSettingsSyncService` writes, and
 * the settings the website offers forms for, grouped into the pages of TV
 * settings (appearance, layout, playback, subtitles, streams, content). Every
 * key here is one the TV syncs and applies live; its defaults are the TV's.
 *
 * The document is
 *
 *     { "version": 1, "features": { "<feature>": { "<key>": { "type": "string", "value": "…" } } } }
 *
 * where a feature is one of the TV's DataStores (`player_settings`,
 * `experience_settings`, …) and each key is one of its preference keys, typed
 * the way DataStore stores it. Settings that only make sense on one device —
 * refresh-rate matching, passthrough, decoders, buffers — are never in it: the
 * TV leaves them out when it pushes (`localOnlyPlayerProfileSettingsKeys`), and
 * nothing here offers them.
 *
 * Every write goes through `withTvValue` / `withRankingRules`, which copy the
 * document and change one key, so features and keys the website doesn't know
 * about — added by a newer TV — survive a save from the website untouched.
 */

import { TV_SYNC_SCHEMA } from "./tv-sync-schema.js";

export type TvPreferenceType = "string" | "boolean" | "int" | "long" | "float" | "double" | "string_set";

export type TvPreference =
  | { type: "string"; value: string }
  | { type: "boolean"; value: boolean }
  | { type: "int" | "long" | "float" | "double"; value: number }
  | { type: "string_set"; value: string[] };

export type TvSettingsDocument = {
  version?: number;
  features?: Record<string, Record<string, TvPreference | unknown>>;
  [key: string]: unknown;
};

/** The document version the TV writes today. */
export const TV_SETTINGS_DOCUMENT_VERSION = 1;

export const PLAYER_FEATURE = "player_settings";
export const EXPERIENCE_FEATURE = "experience_settings";
export const RANKING_RULES_KEY = "stream_ranking_rules";
/** The addons auto-play may pick from, by name; empty or absent means all. */
export const AUTO_PLAY_ADDONS_KEY = "stream_auto_play_selected_addons";

export const THEME_FEATURE = "theme_settings";
export const LAYOUT_FEATURE = "layout_settings";
export const TRAILER_FEATURE = "trailer_settings";
export const STREAM_BADGE_FEATURE = "stream_badge_settings";
export const TMDB_FEATURE = "tmdb_settings";
export const TRAKT_FEATURE = "trakt_settings";
/** The TV's `AnimeSkipSettingsDataStore`; its client ID stays on the device. */
export const ANIMESKIP_FEATURE = "animeskip_settings";
/**
 * The TV's `HiddenTitlesStore` (#650): `hide_watched` (boolean, absent = off),
 * and one `title:<kind>:<id>` string key per "Not interested" title, holding
 * JSON `{ ids, type, name, poster?, hiddenAt }`. One key per title lets the
 * TV's key-by-key merge keep titles hidden or restored on different devices.
 */
export const HIDDEN_TITLES_FEATURE = "hidden_titles";
export const HIDDEN_TITLE_KEY_PREFIX = "title:";

type Option = { value: string; label: string };
type NumberOption = { value: number; label: string };

type FieldBase = {
  feature: string;
  key: string;
  label: string;
  help?: string;
  /**
   * Shown only while "Show advanced settings" is on, as the TV only shows it
   * in Advanced mode. Advanced fields are always saved through; this only hides
   * the control.
   */
  advanced?: boolean;
  /**
   * Shown only while another key of the same feature holds one of these values
   * (its stored value, or its field's default). That key must be a field here.
   */
  visibleWhen?: { key: string; oneOf: readonly (string | boolean | number)[] };
  /**
   * The apps that apply it from the website, when not every one does (#1043);
   * absent means the TV and the desktop app both do. Taken from what each app
   * reads out of the synced document: TV-only keys are ones the desktop's
   * sync (`desktop/…/sync/`) never reads, desktop-only ones the TV ignores.
   */
  platforms?: readonly TvSettingPlatform[];
  /**
   * How the TV reads the key while no value is stored, when that depends on
   * other keys rather than being `defaultValue` (#1441). `defaultValue` stays
   * what a new profile gets and what "Reset to default" writes.
   */
  readsAbsentAs?: (document: TvSettingsDocument) => string | boolean | number;
};

/** An app that applies synced TV settings: the TV app, or the Fetch desktop app. */
export type TvSettingPlatform = "tv" | "desktop";

const TV_ONLY: readonly TvSettingPlatform[] = ["tv"];
const DESKTOP_ONLY: readonly TvSettingPlatform[] = ["desktop"];

/** The tag a field with `platforms` shows by its label, or null for one every app applies. */
export const platformTag = (field: Pick<FieldBase, "platforms">): string | null => {
  const platforms = field.platforms;
  if (!platforms || platforms.length === 0 || (platforms.includes("tv") && platforms.includes("desktop"))) return null;
  return platforms.includes("tv") ? "TV only" : "Desktop only";
};

export type TvSettingField =
  | (FieldBase & {
      kind: "select";
      options: Option[];
      defaultValue: string;
      /** The option that removes the key instead of storing a value: the TV's "none" for a nullable setting. */
      unsetValue?: string;
      /**
       * A stored value the options don't list shows as the default, rather than
       * as itself; it stays stored until the person picks something.
       */
      unlistedShowsDefault?: boolean;
    })
  /** A fixed list of numbers, stored as an int. */
  | (FieldBase & {
      kind: "choice";
      options: NumberOption[];
      defaultValue: number;
      /** Another int key in the same feature the TV keeps in step with this one (poster height from width). */
      linked?: { key: string; from: (value: number) => number };
    })
  | (FieldBase & {
      kind: "toggle";
      defaultValue: boolean;
      /** Keys in the same feature the TV turns off with this one (AMOLED takes pure-black surfaces with it). */
      offAlsoClears?: string[];
    })
  | (FieldBase & {
      kind: "number";
      min: number;
      max: number;
      step: number;
      unit?: string;
      /** How the TV stores it; int unless said otherwise. */
      numberType?: "int" | "float";
      /**
       * An older key, in the same feature, the TV reads when this one is absent
       * (before its default). Edits still go to `key`.
       */
      legacyKey?: string;
      defaultValue: number;
    })
  /** An ARGB colour stored as a signed 32-bit int, as Compose's `Color.toArgb()` gives it. */
  | (FieldBase & { kind: "color"; defaultValue: number })
  /** A set of strings, stored as a `string_set`. */
  | (FieldBase & {
      kind: "multi";
      /** Empty for a list filled in at run time (the profile's addons). */
      options: Option[];
      defaultValue: string[];
      /** Nothing ticked removes the key, for a set the TV reads as "all" when empty. */
      emptyUnsets?: boolean;
    })
  | (FieldBase & {
      kind: "text";
      placeholder?: string;
      defaultValue: string;
      /** A blank value removes the key and others are stored trimmed, as the TV's setter does. */
      blankUnsets?: boolean;
    })
  /** Comma-joined `#RRGGBB` colours, as the TV's `CustomThemeColors.encode()` writes them. */
  | (FieldBase & { kind: "palette"; count: number; defaultValue: string });

/** Which page of the website's TV settings a group sits on. */
export type TvSettingSectionId = "appearance" | "layout" | "playback" | "subtitles" | "streams" | "content";

export type TvSettingGroup = {
  id: string;
  section: TvSettingSectionId;
  title: string;
  help?: string;
  fields: TvSettingField[];
};

/** Every language the TV's subtitle picker offers, `AVAILABLE_SUBTITLE_LANGUAGES` in the app. */
export const TV_LANGUAGES: readonly (readonly [code: string, label: string])[] = [
  ["af", "Afrikaans"],
  ["sq", "Albanian"],
  ["am", "Amharic"],
  ["ar", "Arabic"],
  ["hy", "Armenian"],
  ["az", "Azerbaijani"],
  ["eu", "Basque"],
  ["be", "Belarusian"],
  ["bn", "Bengali"],
  ["bs", "Bosnian"],
  ["bg", "Bulgarian"],
  ["my", "Burmese"],
  ["ca", "Catalan"],
  ["zh", "Chinese"],
  ["zh-CN", "Chinese (Simplified)"],
  ["zh-TW", "Chinese (Traditional)"],
  ["hr", "Croatian"],
  ["cs", "Czech"],
  ["da", "Danish"],
  ["nl", "Dutch"],
  ["en", "English"],
  ["et", "Estonian"],
  ["tl", "Filipino"],
  ["fi", "Finnish"],
  ["fr", "French"],
  ["gl", "Galician"],
  ["ka", "Georgian"],
  ["de", "German"],
  ["el", "Greek"],
  ["gu", "Gujarati"],
  ["he", "Hebrew"],
  ["hi", "Hindi"],
  ["hu", "Hungarian"],
  ["is", "Icelandic"],
  ["id", "Indonesian"],
  ["ga", "Irish"],
  ["it", "Italian"],
  ["ja", "Japanese"],
  ["kn", "Kannada"],
  ["kk", "Kazakh"],
  ["km", "Khmer"],
  ["ko", "Korean"],
  ["lo", "Lao"],
  ["lv", "Latvian"],
  ["lt", "Lithuanian"],
  ["mk", "Macedonian"],
  ["ms", "Malay"],
  ["ml", "Malayalam"],
  ["mt", "Maltese"],
  ["mr", "Marathi"],
  ["mn", "Mongolian"],
  ["ne", "Nepali"],
  ["no", "Norwegian"],
  ["pa", "Punjabi"],
  ["fa", "Persian"],
  ["pl", "Polish"],
  ["pt", "Portuguese (Portugal)"],
  ["pt-br", "Portuguese (Brazil)"],
  ["ro", "Romanian"],
  ["ru", "Russian"],
  ["sr", "Serbian"],
  ["si", "Sinhala"],
  ["sk", "Slovak"],
  ["sl", "Slovenian"],
  ["es", "Spanish"],
  ["es-419", "Spanish (Latin America)"],
  ["sw", "Swahili"],
  ["sv", "Swedish"],
  ["ta", "Tamil"],
  ["te", "Telugu"],
  ["th", "Thai"],
  ["tr", "Turkish"],
  ["uk", "Ukrainian"],
  ["ur", "Urdu"],
  ["uz", "Uzbek"],
  ["vi", "Vietnamese"],
  ["cy", "Welsh"],
  ["zu", "Zulu"],
];

const languageOptions: Option[] = TV_LANGUAGES.map(([value, label]) => ({ value, label }));

/** ARGB white and fully transparent, the TV's subtitle defaults. */
export const ARGB_WHITE = -1;
export const ARGB_TRANSPARENT = 0;

const tmdbLanguageOptions: Option[] = [
  ...languageOptions,
  { value: "en-AU", label: "English (Australia)" },
  { value: "en-CA", label: "English (Canada)" },
  { value: "en-GB", label: "English (United Kingdom)" },
].sort((a, b) => a.label.localeCompare(b.label));

const seconds = (values: number[]): NumberOption[] => values.map((value) => ({ value, label: `${value} s` }));

/** `Int.MAX_VALUE`: the TV's "wait for every addon". */
export const AUTOPLAY_TIMEOUT_UNLIMITED = 2147483647;

/** The TV's `CustomThemeColors.Default`. */
export const DEFAULT_CUSTOM_THEME_COLORS = "#B75AFF,#EC70A9,#FFB37A";

/** `THEME_CARD_CORNER_RADIUS`: corners follow the theme. */
const THEME_CORNER_RADIUS = -1;

const ARGB_BLACK = -16777216;

/** The TV's own subtitle style keys: any of them stored turns off "Use the TV's caption style" while it is unset. */
const SUBTITLE_APP_STYLE_KEYS = [
  "subtitle_size",
  "subtitle_bold",
  "subtitle_text_color",
  "subtitle_background_color",
  "subtitle_outline_enabled",
  "subtitle_outline_color",
] as const;

/**
 * The TV's own default for a key, from the schema it generates (#1441): a field
 * starts from it rather than from a copy, so the website shows an untouched
 * setting as the TV reads it. A key with no fixed default there (worked out at
 * run time on the TV) keeps a literal `defaultValue` and, where it depends on
 * other keys, a `readsAbsentAs`.
 */
const tvDefault = (feature: string, key: string, type: string): unknown => {
  const value = TV_SYNC_SCHEMA.features[feature]?.defaults[key];
  const ok = type === "string[]" ? Array.isArray(value) && value.every((v) => typeof v === "string") : typeof value === type;
  if (!ok) throw new Error(`The TV schema has no ${type} default for ${feature}.${key}`);
  return value;
};
const tvBoolean = (feature: string, key: string): boolean => tvDefault(feature, key, "boolean") as boolean;
const tvNumber = (feature: string, key: string): number => tvDefault(feature, key, "number") as number;
const tvString = (feature: string, key: string): string => tvDefault(feature, key, "string") as string;
const tvStrings = (feature: string, key: string): string[] => [...(tvDefault(feature, key, "string[]") as string[])];

export const TV_SETTING_GROUPS: TvSettingGroup[] = [
  // ─── Appearance ───
  {
    id: "experience",
    section: "appearance",
    title: "Settings mode",
    fields: [
      {
        kind: "select",
        feature: EXPERIENCE_FEATURE,
        key: "mode",
        label: "Settings shown on the TV",
        help: "Essential keeps about 25 settings; Advanced shows all of them. The other TV pages here open with advanced settings showing when this is Advanced.",
        options: [
          { value: "ESSENTIAL", label: "Essential" },
          { value: "ADVANCED", label: "Advanced" },
        ],
        defaultValue: "ESSENTIAL",
        // No mode stored: the TV shows Advanced once Home was set up (a profile from before
        // the mode existed), and its first-run setup otherwise, whose skip picks Essential.
        readsAbsentAs: (document) =>
          readTvValue(document, LAYOUT_FEATURE, "has_chosen_layout") === true ? "ADVANCED" : "ESSENTIAL",
      },
    ],
  },
  {
    id: "theme",
    section: "appearance",
    title: "Colour theme",
    fields: [
      {
        kind: "select",
        feature: THEME_FEATURE,
        key: "selected_theme",
        label: "Theme",
        options: [
          { value: "FETCH", label: "Fetch" },
          { value: "OCEAN", label: "Ocean" },
          { value: "EMERALD", label: "Emerald" },
          { value: "AMBER", label: "Amber" },
          { value: "WHITE", label: "White" },
          { value: "CUSTOM", label: "Custom" },
        ],
        defaultValue: "FETCH",
      },
      {
        kind: "palette",
        feature: THEME_FEATURE,
        key: "custom_theme_colors",
        label: "Custom colours",
        help: "Pick the same colour three times for a solid accent, or three for a gradient.",
        count: 3,
        defaultValue: DEFAULT_CUSTOM_THEME_COLORS,
        visibleWhen: { key: "selected_theme", oneOf: ["CUSTOM"] },
      },
      {
        kind: "select",
        feature: THEME_FEATURE,
        key: "selected_font",
        label: "App font",
        options: [
          { value: "SCHIBSTED_GROTESK", label: "Fetch (Schibsted Grotesk)" },
          { value: "INTER", label: "Inter" },
          { value: "DM_SANS", label: "DM Sans" },
          { value: "OPEN_SANS", label: "Open Sans" },
        ],
        defaultValue: tvString(THEME_FEATURE, "selected_font"),
      },
      {
        kind: "toggle",
        feature: THEME_FEATURE,
        key: "amoled_mode",
        label: "AMOLED mode",
        help: "Pure black app backgrounds.",
        defaultValue: tvBoolean(THEME_FEATURE, "amoled_mode"),
        offAlsoClears: ["amoled_surfaces_mode"],
      },
      {
        kind: "toggle",
        feature: THEME_FEATURE,
        key: "amoled_surfaces_mode",
        label: "Pure black surfaces",
        help: "Cards, panels and containers go pure black too.",
        defaultValue: tvBoolean(THEME_FEATURE, "amoled_surfaces_mode"),
        visibleWhen: { key: "amoled_mode", oneOf: [true] },
      },
    ],
  },
  {
    id: "accessibility",
    section: "appearance",
    title: "Accessibility",
    fields: [
      {
        kind: "toggle",
        feature: THEME_FEATURE,
        key: "high_contrast",
        label: "Increase contrast",
        help: "Brighter secondary text and borders, and a heavier focus outline.",
        defaultValue: tvBoolean(THEME_FEATURE, "high_contrast"),
      },
      {
        kind: "toggle",
        feature: THEME_FEATURE,
        key: "reduce_motion",
        label: "Reduce motion",
        help: "Holds slides and the rotating hero still, and trailers don't start by themselves.",
        defaultValue: tvBoolean(THEME_FEATURE, "reduce_motion"),
      },
    ],
  },

  // ─── Layout ───
  {
    id: "home",
    section: "layout",
    title: "Home",
    fields: [
      { kind: "toggle", feature: LAYOUT_FEATURE, key: "hero_section_enabled", label: "Show the hero", help: "The large featured title at the top of Home.", defaultValue: tvBoolean(LAYOUT_FEATURE, "hero_section_enabled")},
      { kind: "toggle", feature: LAYOUT_FEATURE, key: "modern_hero_full_screen_backdrop", label: "Full-screen hero backdrop", defaultValue: tvBoolean(LAYOUT_FEATURE, "modern_hero_full_screen_backdrop"), visibleWhen: { key: "hero_section_enabled", oneOf: [true] } },
      { kind: "toggle", feature: LAYOUT_FEATURE, key: "sidebar_collapsed_by_default", platforms: TV_ONLY, label: "Collapse the sidebar", help: "Hidden until it has focus.", defaultValue: tvBoolean(LAYOUT_FEATURE, "sidebar_collapsed_by_default")},
      { kind: "toggle", feature: LAYOUT_FEATURE, key: "sidebar_discover_shown", platforms: TV_ONLY, label: "Show Discover in the sidebar", help: "Turn it off for a shorter sidebar.", defaultValue: tvBoolean(LAYOUT_FEATURE, "sidebar_discover_shown")},
      { kind: "toggle", feature: LAYOUT_FEATURE, key: "sidebar_library_shown", platforms: TV_ONLY, label: "Show Library in the sidebar", help: "Turn it off for a shorter sidebar.", defaultValue: tvBoolean(LAYOUT_FEATURE, "sidebar_library_shown")},
      { kind: "toggle", feature: LAYOUT_FEATURE, key: "startup_splash_enabled", platforms: TV_ONLY, label: "Startup splash", help: "The logo and a loading indicator after picking a profile.", defaultValue: tvBoolean(LAYOUT_FEATURE, "startup_splash_enabled")},
      { kind: "toggle", feature: LAYOUT_FEATURE, key: "hide_unreleased_content", label: "Hide unreleased titles", defaultValue: tvBoolean(LAYOUT_FEATURE, "hide_unreleased_content")},
      {
        kind: "select",
        feature: LAYOUT_FEATURE,
        key: "home_imdb_ratings_visibility",
        label: "IMDb ratings on Home",
        options: [
          { value: "SHOW_ALL", label: "Show" },
          { value: "HIDE_ALL", label: "Hide" },
        ],
        defaultValue: tvString(LAYOUT_FEATURE, "home_imdb_ratings_visibility"),
      },
      {
        kind: "select",
        feature: LAYOUT_FEATURE,
        key: "home_content_filter",
        platforms: TV_ONLY,
        label: "Show on Home",
        help: "The filter above the rows. The TV offers only the filters that would leave something on Home.",
        options: [
          { value: "ALL", label: "All" },
          { value: "MOVIES", label: "Movies" },
          { value: "SHOWS", label: "Shows" },
          { value: "ANIME", label: "Anime" },
        ],
        defaultValue: "ALL",
        // The TV removes the key for All (`setHomeContentFilter(null)`).
        unsetValue: "ALL",
      },
    ],
  },
  {
    id: "posters",
    section: "layout",
    title: "Posters",
    fields: [
      { kind: "toggle", feature: LAYOUT_FEATURE, key: "modern_landscape_posters_enabled", label: "Landscape posters", help: "Wide cards everywhere.", defaultValue: tvBoolean(LAYOUT_FEATURE, "modern_landscape_posters_enabled")},
      { kind: "toggle", feature: LAYOUT_FEATURE, key: "always_show_landscape_clearlogo", label: "Always use a backdrop with the logo", help: "Ignore an addon's own landscape poster.", defaultValue: tvBoolean(LAYOUT_FEATURE, "always_show_landscape_clearlogo"), advanced: true, visibleWhen: { key: "modern_landscape_posters_enabled", oneOf: [true] } },
      { kind: "toggle", feature: LAYOUT_FEATURE, key: "poster_labels_enabled", label: "Titles under posters", defaultValue: tvBoolean(LAYOUT_FEATURE, "poster_labels_enabled")},
      { kind: "toggle", feature: LAYOUT_FEATURE, key: "catalog_addon_name_enabled", label: "Addon name under row titles", defaultValue: tvBoolean(LAYOUT_FEATURE, "catalog_addon_name_enabled")},
      { kind: "toggle", feature: LAYOUT_FEATURE, key: "catalog_type_suffix_enabled", label: "Type after row titles", help: "Popular – Movies, rather than Popular.", defaultValue: tvBoolean(LAYOUT_FEATURE, "catalog_type_suffix_enabled"), advanced: true },
      {
        kind: "choice",
        feature: LAYOUT_FEATURE,
        key: "poster_card_width_dp",
        label: "Card size",
        options: [
          { value: 104, label: "Compact" },
          { value: 112, label: "Dense" },
          { value: 120, label: "Standard" },
          { value: 126, label: "Balanced" },
          { value: 134, label: "Comfort" },
          { value: 140, label: "Large" },
        ],
        defaultValue: 126,
        linked: { key: "poster_card_height_dp", from: (width) => Math.round((width * 3) / 2) },
      },
      {
        kind: "choice",
        feature: LAYOUT_FEATURE,
        key: "poster_card_corner_radius_dp",
        label: "Card corners",
        options: [
          { value: THEME_CORNER_RADIUS, label: "Follow the theme" },
          { value: 0, label: "Sharp" },
          { value: 4, label: "Subtle" },
          { value: 8, label: "Classic" },
          { value: 12, label: "Rounded" },
          { value: 16, label: "Pill" },
        ],
        defaultValue: THEME_CORNER_RADIUS,
      },
      {
        kind: "text",
        feature: LAYOUT_FEATURE,
        key: "custom_poster_url_pattern",
        label: "Custom poster URL pattern",
        help: "Artwork from an external poster service. Placeholders: {imdb_id}, {tmdb_id}, {id}, {type} and {shape}; add ? to make one optional, as in {imdb_id?}. When a placeholder has no value for a title, the original poster is used. Leave blank for the usual posters.",
        placeholder: "https://example.com/poster?id={id}&type={type}",
        defaultValue: tvString(LAYOUT_FEATURE, "custom_poster_url_pattern"),
        blankUnsets: true,
        advanced: true,
      },
    ],
  },
  {
    id: "focused-card",
    section: "layout",
    title: "Focused card",
    fields: [
      { kind: "toggle", feature: LAYOUT_FEATURE, key: "focused_poster_backdrop_expand_enabled", label: "Expand the focused card to its backdrop", defaultValue: tvBoolean(LAYOUT_FEATURE, "focused_poster_backdrop_expand_enabled")},
      { kind: "number", feature: LAYOUT_FEATURE, key: "focused_poster_backdrop_expand_delay_seconds", label: "Expand after", unit: "s", min: 0, max: 10, step: 1, defaultValue: tvNumber(LAYOUT_FEATURE, "focused_poster_backdrop_expand_delay_seconds"), advanced: true, visibleWhen: { key: "focused_poster_backdrop_expand_enabled", oneOf: [true] } },
      { kind: "toggle", feature: LAYOUT_FEATURE, key: "focused_poster_backdrop_trailer_enabled", label: "Play a trailer preview", help: "For the focused title, when it has one.", defaultValue: tvBoolean(LAYOUT_FEATURE, "focused_poster_backdrop_trailer_enabled")},
      { kind: "toggle", feature: LAYOUT_FEATURE, key: "focused_poster_backdrop_trailer_muted", label: "Mute trailer previews", defaultValue: tvBoolean(LAYOUT_FEATURE, "focused_poster_backdrop_trailer_muted"), visibleWhen: { key: "focused_poster_backdrop_trailer_enabled", oneOf: [true] } },
      {
        kind: "select",
        feature: LAYOUT_FEATURE,
        key: "focused_poster_backdrop_trailer_playback_target",
        label: "Where the preview plays",
        options: [
          { value: "HERO_MEDIA", label: "In the hero" },
          { value: "EXPANDED_CARD", label: "In the expanded card" },
        ],
        defaultValue: tvString(LAYOUT_FEATURE, "focused_poster_backdrop_trailer_playback_target"),
        advanced: true,
        visibleWhen: { key: "focused_poster_backdrop_trailer_enabled", oneOf: [true] },
      },
      { kind: "toggle", feature: LAYOUT_FEATURE, key: "trailer_crop_to_fill", label: "Crop trailers to fill", help: "Off shows the whole picture with black bars.", defaultValue: tvBoolean(LAYOUT_FEATURE, "trailer_crop_to_fill"), advanced: true },
    ],
  },
  {
    id: "continue-watching",
    section: "layout",
    title: "Continue Watching",
    fields: [
      { kind: "toggle", feature: LAYOUT_FEATURE, key: "continue_watching_enabled", label: "Show Continue Watching", defaultValue: tvBoolean(LAYOUT_FEATURE, "continue_watching_enabled")},
      {
        kind: "select",
        feature: LAYOUT_FEATURE,
        key: "continue_watching_card_style",
        label: "Card style",
        options: [
          { value: "CARD", label: "Card" },
          { value: "WIDE", label: "Wide" },
          { value: "POSTER", label: "Poster" },
        ],
        defaultValue: tvString(LAYOUT_FEATURE, "continue_watching_card_style"),
        visibleWhen: { key: "continue_watching_enabled", oneOf: [true] },
      },
      {
        kind: "select",
        feature: LAYOUT_FEATURE,
        key: "continue_watching_sort_mode",
        label: "Order",
        options: [
          { value: "DEFAULT", label: "Most recent first" },
          { value: "STREAMING_STYLE", label: "Streaming-service style" },
          { value: "SPLIT_UPCOMING", label: "Upcoming episodes in their own row" },
        ],
        defaultValue: tvString(LAYOUT_FEATURE, "continue_watching_sort_mode"),
        visibleWhen: { key: "continue_watching_enabled", oneOf: [true] },
      },
      { kind: "toggle", feature: LAYOUT_FEATURE, key: "use_episode_thumbnails_in_cw", label: "Episode thumbnails", help: "Off uses the show's backdrop.", defaultValue: tvBoolean(LAYOUT_FEATURE, "use_episode_thumbnails_in_cw"), visibleWhen: { key: "continue_watching_enabled", oneOf: [true] } },
      { kind: "toggle", feature: LAYOUT_FEATURE, key: "show_unaired_next_up", label: "Include episodes that haven't aired", defaultValue: tvBoolean(LAYOUT_FEATURE, "show_unaired_next_up"), visibleWhen: { key: "continue_watching_enabled", oneOf: [true] } },
      { kind: "toggle", feature: LAYOUT_FEATURE, key: "next_up_from_furthest_episode", label: "Next up from the furthest episode", help: "Turn off for rewatches, to follow the episode watched most recently.", defaultValue: tvBoolean(LAYOUT_FEATURE, "next_up_from_furthest_episode"), advanced: true, visibleWhen: { key: "continue_watching_enabled", oneOf: [true] } },
      { kind: "toggle", feature: LAYOUT_FEATURE, key: "blur_continue_watching_next_up", label: "Blur next-up episodes", help: "Avoids spoilers from episode stills.", defaultValue: tvBoolean(LAYOUT_FEATURE, "blur_continue_watching_next_up"), advanced: true, visibleWhen: { key: "continue_watching_enabled", oneOf: [true] } },
    ],
  },
  {
    id: "detail",
    section: "layout",
    title: "Detail pages",
    fields: [
      { kind: "toggle", feature: LAYOUT_FEATURE, key: "blur_unwatched_episodes", label: "Blur unwatched episodes", help: "Hides stills, titles and overviews until watched.", defaultValue: tvBoolean(LAYOUT_FEATURE, "blur_unwatched_episodes")},
      {
        kind: "select",
        feature: LAYOUT_FEATURE,
        key: "detail_imdb_ratings_visibility",
        label: "IMDb ratings on detail pages",
        options: [
          { value: "SHOW_ALL", label: "Show all" },
          { value: "HIDE_UNWATCHED_EPISODES", label: "Hide for unwatched episodes" },
          { value: "HIDE_EPISODES", label: "Hide episode ratings" },
        ],
        defaultValue: tvString(LAYOUT_FEATURE, "detail_imdb_ratings_visibility"),
      },
      {
        kind: "select",
        feature: LAYOUT_FEATURE,
        key: "episode_options_overlay_style",
        label: "Episode menu background",
        options: [
          { value: "BLUR", label: "Blur" },
          { value: "ARTWORK", label: "Artwork" },
          { value: "NONE", label: "None" },
        ],
        defaultValue: tvString(LAYOUT_FEATURE, "episode_options_overlay_style"),
        advanced: true,
      },
      { kind: "toggle", feature: LAYOUT_FEATURE, key: "show_full_release_date", label: "Full release date for movies", help: "Rather than the year only.", defaultValue: tvBoolean(LAYOUT_FEATURE, "show_full_release_date")},
      { kind: "toggle", feature: LAYOUT_FEATURE, key: "detail_page_trailer_button_enabled", label: "Trailer button", defaultValue: tvBoolean(LAYOUT_FEATURE, "detail_page_trailer_button_enabled")},
      { kind: "toggle", feature: LAYOUT_FEATURE, key: "random_episode_enabled", label: "Shuffle button for shows", defaultValue: tvBoolean(LAYOUT_FEATURE, "random_episode_enabled"), advanced: true },
      { kind: "toggle", feature: LAYOUT_FEATURE, key: "prefer_external_meta_addon_detail", label: "Prefer details from a metadata addon", help: "Over the addon the row came from.", defaultValue: tvBoolean(LAYOUT_FEATURE, "prefer_external_meta_addon_detail"), advanced: true },
    ],
  },
  {
    id: "trailers",
    section: "layout",
    title: "Trailers on detail pages",
    fields: [
      { kind: "toggle", feature: TRAILER_FEATURE, key: "trailer_enabled", label: "Auto-play trailers", help: "On detail and post-play screens.", defaultValue: tvBoolean(TRAILER_FEATURE, "trailer_enabled")},
      { kind: "number", feature: TRAILER_FEATURE, key: "trailer_delay_seconds", label: "Start after", unit: "s", min: 3, max: 15, step: 1, defaultValue: tvNumber(TRAILER_FEATURE, "trailer_delay_seconds"), visibleWhen: { key: "trailer_enabled", oneOf: [true] } },
      { kind: "toggle", feature: TRAILER_FEATURE, key: "trailer_play_in_background", platforms: TV_ONLY, label: "Play in place of the backdrop", defaultValue: tvBoolean(TRAILER_FEATURE, "trailer_play_in_background"), visibleWhen: { key: "trailer_enabled", oneOf: [true] } },
      { kind: "toggle", feature: TRAILER_FEATURE, key: "trailer_pause_on_scroll", platforms: TV_ONLY, label: "Pause when scrolling down", defaultValue: tvBoolean(TRAILER_FEATURE, "trailer_pause_on_scroll"), visibleWhen: { key: "trailer_enabled", oneOf: [true] } },
    ],
  },
  {
    id: "navigation",
    section: "layout",
    title: "Navigation",
    fields: [
      { kind: "toggle", feature: LAYOUT_FEATURE, key: "search_system_keyboard", platforms: TV_ONLY, label: "Use the TV's keyboard in Search", help: "It may cover the results while you type.", defaultValue: tvBoolean(LAYOUT_FEATURE, "search_system_keyboard")},
      { kind: "toggle", feature: LAYOUT_FEATURE, key: "fast_horizontal_navigation_enabled", platforms: TV_ONLY, label: "Fast horizontal navigation", help: "Quicker D-pad repeat along rows.", defaultValue: tvBoolean(LAYOUT_FEATURE, "fast_horizontal_navigation_enabled"), advanced: true },
      { kind: "toggle", feature: LAYOUT_FEATURE, key: "smooth_bring_into_view_enabled", platforms: TV_ONLY, label: "Smooth scrolling to the focused item", defaultValue: tvBoolean(LAYOUT_FEATURE, "smooth_bring_into_view_enabled"), advanced: true },
      { kind: "toggle", feature: LAYOUT_FEATURE, key: "follow_addons_order", label: "Order Home rows by addon order", defaultValue: tvBoolean(LAYOUT_FEATURE, "follow_addons_order"), advanced: true },
      // The TV doesn't read this (it has `sidebar_discover_shown`); the
      // desktop app does, and ignores anything but these two (`SyncMapping.kt`).
      // Only this key is written, never the legacy `search_discover_enabled`.
      {
        kind: "select",
        feature: LAYOUT_FEATURE,
        key: "discover_location",
        platforms: DESKTOP_ONLY,
        label: "Where Discover goes",
        help: "For the desktop app. The TV has its own switch.",
        options: [
          { value: "IN_SEARCH", label: "In Search" },
          { value: "IN_SIDEBAR", label: "In the sidebar" },
        ],
        defaultValue: "IN_SEARCH",
        unlistedShowsDefault: true,
      },
    ],
  },

  // ─── Playback ───
  {
    id: "autoplay",
    section: "playback",
    title: "Auto-play",
    fields: [
      {
        kind: "select",
        feature: PLAYER_FEATURE,
        key: "stream_auto_play_mode",
        label: "When you pick a title",
        options: [
          { value: "BEST_MATCH", label: "Play the best match" },
          { value: "FIRST_STREAM", label: "Play the first stream" },
          { value: "REGEX_MATCH", label: "Play the first stream matching a pattern" },
          { value: "MANUAL", label: "Let me choose" },
        ],
        defaultValue: "BEST_MATCH",
      },
      {
        kind: "text",
        feature: PLAYER_FEATURE,
        key: "stream_auto_play_regex",
        label: "Pattern (regular expression)",
        placeholder: "2160p.*REMUX",
        defaultValue: tvString(PLAYER_FEATURE, "stream_auto_play_regex"),
        visibleWhen: { key: "stream_auto_play_mode", oneOf: ["REGEX_MATCH"] },
      },
      {
        kind: "choice",
        feature: PLAYER_FEATURE,
        key: "stream_auto_play_timeout_seconds",
        label: "Wait for addons",
        options: [
          { value: 0, label: "Don't wait" },
          ...seconds([1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 15, 20, 25, 30]),
          { value: AUTOPLAY_TIMEOUT_UNLIMITED, label: "Until every addon answers" },
        ],
        defaultValue: 3,
        advanced: true,
        visibleWhen: { key: "stream_auto_play_mode", oneOf: ["BEST_MATCH", "FIRST_STREAM", "REGEX_MATCH"] },
      },
      {
        kind: "toggle",
        feature: PLAYER_FEATURE,
        key: "stream_auto_play_start_early",
        label: "Start without waiting for every addon",
        help: "Plays the best stream so far once it reaches your preferred quality. Peer-to-peer torrents never start early.",
        defaultValue: tvBoolean(PLAYER_FEATURE, "stream_auto_play_start_early"),
        visibleWhen: { key: "stream_auto_play_mode", oneOf: ["BEST_MATCH"] },
      },
      {
        kind: "toggle",
        feature: PLAYER_FEATURE,
        key: "stream_auto_play_next_source_on_failure",
        label: "Try the next stream when one fails",
        defaultValue: tvBoolean(PLAYER_FEATURE, "stream_auto_play_next_source_on_failure"),
        visibleWhen: { key: "stream_auto_play_mode", oneOf: ["BEST_MATCH", "FIRST_STREAM", "REGEX_MATCH"] },
      },
      // Addon names, not ids: the TV compares each stream's `addonName`
      // (`StreamAutoPlaySelection.isCandidate`). The options are the profile's
      // TV addons, filled in by the form.
      {
        kind: "multi",
        feature: PLAYER_FEATURE,
        key: AUTO_PLAY_ADDONS_KEY,
        label: "Only auto-play from",
        help: "None ticked means every addon.",
        options: [],
        defaultValue: tvStrings(PLAYER_FEATURE, "stream_auto_play_selected_addons"),
        emptyUnsets: true,
        visibleWhen: { key: "stream_auto_play_mode", oneOf: ["BEST_MATCH", "FIRST_STREAM", "REGEX_MATCH"] },
      },
      {
        kind: "toggle",
        feature: PLAYER_FEATURE,
        key: "best_match_preview_enabled",
        label: "Show the pick on the Play button",
        help: "Asks your stream addons about a title while you stay on it, so debrid services count those requests.",
        defaultValue: tvBoolean(PLAYER_FEATURE, "best_match_preview_enabled"),
        advanced: true,
      },
      {
        kind: "toggle",
        feature: PLAYER_FEATURE,
        key: "ready_check_enabled",
        label: "Check what's ready in the background",
        help: "Marks titles on Home that start instantly. Only on Wi-Fi or Ethernet.",
        defaultValue: tvBoolean(PLAYER_FEATURE, "ready_check_enabled"),
        advanced: true,
      },
      { kind: "toggle", feature: PLAYER_FEATURE, key: "stream_reuse_last_link_enabled", label: "Reuse the last working link", help: "For the same movie or episode, while it is still fresh.", defaultValue: tvBoolean(PLAYER_FEATURE, "stream_reuse_last_link_enabled"), advanced: true },
      {
        kind: "choice",
        feature: PLAYER_FEATURE,
        key: "stream_reuse_last_link_cache_hours",
        label: "Keep a link for",
        options: [1, 2, 3, 6, 12, 24, 48, 72, 168].map((value) => ({
          value,
          label: value === 168 ? "1 week" : value >= 48 ? `${value / 24} days` : `${value} h`,
        })),
        defaultValue: tvNumber(PLAYER_FEATURE, "stream_reuse_last_link_cache_hours"),
        advanced: true,
        visibleWhen: { key: "stream_reuse_last_link_enabled", oneOf: [true] },
      },
    ],
  },
  {
    id: "next-episode",
    section: "playback",
    title: "Next episode",
    fields: [
      { kind: "toggle", feature: PLAYER_FEATURE, key: "stream_auto_play_next_episode_enabled", label: "Play the next episode automatically", defaultValue: tvBoolean(PLAYER_FEATURE, "stream_auto_play_next_episode_enabled")},
      { kind: "number", feature: PLAYER_FEATURE, key: "auto_play_countdown_seconds", platforms: TV_ONLY, label: "Countdown", unit: "s", min: 3, max: 15, step: 1, defaultValue: tvNumber(PLAYER_FEATURE, "auto_play_countdown_seconds"), visibleWhen: { key: "stream_auto_play_next_episode_enabled", oneOf: [true] } },
      {
        kind: "select",
        feature: PLAYER_FEATURE,
        key: "next_episode_threshold_mode",
        label: "Offer the next episode",
        options: [
          { value: "MINUTES_BEFORE_END", label: "A set time before the end" },
          { value: "PERCENTAGE", label: "At a percentage watched" },
        ],
        defaultValue: "MINUTES_BEFORE_END",
        advanced: true,
      },
      {
        kind: "number",
        feature: PLAYER_FEATURE,
        key: "next_episode_threshold_minutes_before_end_v2",
        label: "Minutes before the end",
        min: 0,
        max: 3.5,
        step: 0.5,
        numberType: "float",
        legacyKey: "next_episode_threshold_minutes_before_end",
        defaultValue: tvNumber(PLAYER_FEATURE, "next_episode_threshold_minutes_before_end_v2"),
        advanced: true,
        visibleWhen: { key: "next_episode_threshold_mode", oneOf: ["MINUTES_BEFORE_END"] },
      },
      {
        kind: "number",
        feature: PLAYER_FEATURE,
        key: "next_episode_threshold_percent_v2",
        label: "Percentage watched",
        unit: "%",
        min: 97,
        max: 100,
        step: 0.5,
        numberType: "float",
        legacyKey: "next_episode_threshold_percent",
        defaultValue: tvNumber(PLAYER_FEATURE, "next_episode_threshold_percent_v2"),
        advanced: true,
        visibleWhen: { key: "next_episode_threshold_mode", oneOf: ["PERCENTAGE"] },
      },
      { kind: "toggle", feature: PLAYER_FEATURE, key: "stream_auto_play_prefer_bingegroup_next_episode", label: "Prefer the same release", help: "Try the same addon and quality group as the last episode first.", defaultValue: tvBoolean(PLAYER_FEATURE, "stream_auto_play_prefer_bingegroup_next_episode"), advanced: true },
      { kind: "toggle", feature: PLAYER_FEATURE, key: "stream_auto_play_next_episode_fallback_enabled", label: "Fall back to the first stream", help: "When the same release isn't found. Off shows the stream picker instead.", defaultValue: tvBoolean(PLAYER_FEATURE, "stream_auto_play_next_episode_fallback_enabled"), advanced: true },
      { kind: "toggle", feature: PLAYER_FEATURE, key: "stream_auto_play_reuse_binge_group", label: "Remember the release between sessions", help: "From Continue Watching, detail pages and so on.", defaultValue: tvBoolean(PLAYER_FEATURE, "stream_auto_play_reuse_binge_group"), advanced: true },
      { kind: "toggle", feature: PLAYER_FEATURE, key: "preload_next_episode_sources", label: "Find the next episode's streams early", defaultValue: tvBoolean(PLAYER_FEATURE, "preload_next_episode_sources"), advanced: true },
      { kind: "toggle", feature: PLAYER_FEATURE, key: "still_watching_enabled", label: "Ask \"Are you still watching?\"", defaultValue: tvBoolean(PLAYER_FEATURE, "still_watching_enabled")},
      { kind: "number", feature: PLAYER_FEATURE, key: "still_watching_episode_threshold", label: "Ask after this many episodes", min: 2, max: 6, step: 1, defaultValue: 3, visibleWhen: { key: "still_watching_enabled", oneOf: [true] } },
    ],
  },
  {
    id: "player",
    section: "playback",
    title: "Player",
    fields: [
      { kind: "choice", feature: PLAYER_FEATURE, key: "seek_back_seconds", platforms: TV_ONLY, label: "Skip back", options: seconds([5, 10, 15, 20, 30, 45, 60]), defaultValue: 10 },
      { kind: "choice", feature: PLAYER_FEATURE, key: "seek_forward_seconds", platforms: TV_ONLY, label: "Skip forward", options: seconds([5, 10, 15, 20, 30, 45, 60, 90, 120]), defaultValue: 30 },
      { kind: "choice", feature: PLAYER_FEATURE, key: "controls_auto_hide_seconds", platforms: TV_ONLY, label: "Hide controls after", options: seconds([2, 3, 4, 5, 6, 8, 10, 15, 20, 30]), defaultValue: 4 },
      {
        kind: "choice",
        feature: PLAYER_FEATURE,
        key: "seek_feedback_linger_ms",
        platforms: TV_ONLY,
        label: "Keep the seek time up for",
        help: "How long the time bubble stays after a seek lands.",
        options: [500, 1000, 1500, 2000, 3000, 5000].map((value) => ({ value, label: `${value / 1000} s` })),
        defaultValue: 1500,
        advanced: true,
      },
      { kind: "toggle", feature: PLAYER_FEATURE, key: "show_time_remaining", platforms: TV_ONLY, label: "Show time left", help: "The right-hand time shows time remaining instead of the length.", defaultValue: tvBoolean(PLAYER_FEATURE, "show_time_remaining")},
      { kind: "toggle", feature: PLAYER_FEATURE, key: "osd_clock_enabled", platforms: TV_ONLY, label: "Clock on the controls", defaultValue: tvBoolean(PLAYER_FEATURE, "osd_clock_enabled")},
      { kind: "toggle", feature: PLAYER_FEATURE, key: "seek_thumbnails_enabled", platforms: TV_ONLY, label: "Seek thumbnails", help: "A frame of the video above the seek time. Not over metered connections or for live streams.", defaultValue: tvBoolean(PLAYER_FEATURE, "seek_thumbnails_enabled")},
      { kind: "toggle", feature: PLAYER_FEATURE, key: "loading_overlay_enabled", platforms: TV_ONLY, label: "Loading screen", help: "Until the first frame appears.", defaultValue: tvBoolean(PLAYER_FEATURE, "loading_overlay_enabled")},
      { kind: "toggle", feature: PLAYER_FEATURE, key: "show_player_loading_status", platforms: TV_ONLY, label: "Show loading steps", defaultValue: tvBoolean(PLAYER_FEATURE, "show_player_loading_status"), advanced: true, visibleWhen: { key: "loading_overlay_enabled", oneOf: [true] } },
      { kind: "toggle", feature: PLAYER_FEATURE, key: "pause_overlay_enabled", platforms: TV_ONLY, label: "Details while paused", defaultValue: tvBoolean(PLAYER_FEATURE, "pause_overlay_enabled")},
      { kind: "choice", feature: PLAYER_FEATURE, key: "pause_overlay_delay_seconds", platforms: TV_ONLY, label: "Show the pause screen after", options: seconds([2, 3, 5, 8, 10, 15, 30, 60]), defaultValue: 5, visibleWhen: { key: "pause_overlay_enabled", oneOf: [true] } },
      { kind: "toggle", feature: PLAYER_FEATURE, key: "parental_guide_enabled", label: "Content warnings", help: "Shown as playback starts. Sends each title's IMDb ID to api.tiffara.com.", defaultValue: tvBoolean(PLAYER_FEATURE, "parental_guide_enabled")},
      { kind: "toggle", feature: PLAYER_FEATURE, key: "skip_silence", label: "Skip silence", defaultValue: tvBoolean(PLAYER_FEATURE, "skip_silence"), advanced: true },
    ],
  },
  {
    id: "skip",
    section: "playback",
    title: "Skipping",
    fields: [
      { kind: "toggle", feature: PLAYER_FEATURE, key: "skip_intro_enabled", platforms: TV_ONLY, label: "Skip intro button", help: "Finds intros and recaps with introdb.app and community markers.", defaultValue: tvBoolean(PLAYER_FEATURE, "skip_intro_enabled")},
      {
        kind: "multi",
        feature: PLAYER_FEATURE,
        key: "auto_skip_segment_types",
        label: "Skip automatically",
        options: [
          { value: "intro", label: "Intro / opening" },
          { value: "recap", label: "Recap" },
          { value: "outro", label: "Outro / ending" },
          { value: "movie-credits", label: "Movie end credits" },
        ],
        defaultValue: [],
        visibleWhen: { key: "skip_intro_enabled", oneOf: [true] },
      },
      {
        kind: "toggle",
        feature: ANIMESKIP_FEATURE,
        key: "animeskip_enabled",
        label: "Anime Skip",
        help: "Skip times for anime from anime-skip.com. Uses the AnimeSkip client ID set on the TV.",
        defaultValue: tvBoolean(ANIMESKIP_FEATURE, "animeskip_enabled"),
      },
    ],
  },
  {
    id: "end-of-title",
    section: "playback",
    title: "When a title ends",
    fields: [
      { kind: "toggle", feature: PLAYER_FEATURE, key: "post_play_recommendations_enabled", label: "Recommendations near the end", defaultValue: tvBoolean(PLAYER_FEATURE, "post_play_recommendations_enabled")},
      { kind: "number", feature: PLAYER_FEATURE, key: "post_play_movie_threshold_percent", label: "For movies, show them at", unit: "%", min: 80, max: 100, step: 1, defaultValue: tvNumber(PLAYER_FEATURE, "post_play_movie_threshold_percent"), advanced: true, visibleWhen: { key: "post_play_recommendations_enabled", oneOf: [true] } },
    ],
  },
  {
    id: "languages",
    section: "playback",
    title: "Audio",
    fields: [
      {
        kind: "select",
        feature: PLAYER_FEATURE,
        key: "preferred_audio_language",
        label: "Audio language",
        options: [
          { value: "device", label: "Same as the TV" },
          { value: "original", label: "The title's original language" },
          { value: "default", label: "Whatever the file defaults to" },
          ...languageOptions,
        ],
        defaultValue: tvString(PLAYER_FEATURE, "preferred_audio_language"),
      },
      {
        kind: "select",
        feature: PLAYER_FEATURE,
        key: "secondary_preferred_audio_language",
        platforms: TV_ONLY,
        label: "Second choice",
        options: [{ value: "", label: "None" }, ...languageOptions],
        defaultValue: "",
        unsetValue: "",
        advanced: true,
      },
    ],
  },

  // ─── Subtitles ───
  {
    id: "subtitle-languages",
    section: "subtitles",
    title: "Languages",
    fields: [
      {
        kind: "select",
        feature: PLAYER_FEATURE,
        key: "subtitle_preferred_language",
        label: "Subtitle language",
        options: [
          { value: "device", label: "Same as the TV" },
          { value: "forced", label: "Forced subtitles only" },
          ...languageOptions,
        ],
        defaultValue: "device",
      },
      {
        kind: "select",
        feature: PLAYER_FEATURE,
        key: "subtitle_secondary_language",
        platforms: TV_ONLY,
        label: "Second choice",
        options: [{ value: "", label: "None" }, ...languageOptions],
        defaultValue: "",
        unsetValue: "",
      },
      { kind: "toggle", feature: PLAYER_FEATURE, key: "subtitle_use_forced_subtitles", platforms: TV_ONLY, label: "Use forced subtitles", help: "For foreign-language parts of a title.", defaultValue: tvBoolean(PLAYER_FEATURE, "subtitle_use_forced_subtitles")},
      {
        kind: "select",
        feature: PLAYER_FEATURE,
        key: "subtitle_mode",
        platforms: TV_ONLY,
        label: "Subtitles turn on",
        help: "Auto shows only forced subtitles when the audio is in your language.",
        options: [
          { value: "AUTO", label: "Auto" },
          { value: "OFF", label: "Off (forced only)" },
          { value: "ON", label: "Always" },
        ],
        defaultValue: "AUTO",
      },
      { kind: "toggle", feature: PLAYER_FEATURE, key: "subtitle_show_only_preferred_languages", label: "List only these languages", defaultValue: tvBoolean(PLAYER_FEATURE, "subtitle_show_only_preferred_languages"), advanced: true },
      { kind: "toggle", feature: PLAYER_FEATURE, key: "subtitle_strip_sdh", platforms: TV_ONLY, label: "Strip SDH", help: "Drops sound descriptions like [door slams].", defaultValue: tvBoolean(PLAYER_FEATURE, "subtitle_strip_sdh"), advanced: true },
      // The TV dropped this setting (#780) and leaves it out of what it reads;
      // only the desktop app still groups its list by it (#1026).
      {
        kind: "select",
        feature: PLAYER_FEATURE,
        key: "subtitle_organization_mode",
        platforms: DESKTOP_ONLY,
        label: "Group the subtitle list",
        help: "How the Fetch desktop app groups its subtitle list. The TV doesn't group it.",
        options: [
          { value: "NONE", label: "Don't group" },
          { value: "BY_LANGUAGE", label: "By language" },
          { value: "BY_ADDON", label: "By addon" },
        ],
        defaultValue: "NONE",
        advanced: true,
      },
    ],
  },
  {
    id: "subtitle-style",
    section: "subtitles",
    title: "Style",
    fields: [
      {
        kind: "toggle",
        feature: PLAYER_FEATURE,
        key: "subtitle_use_system_caption_style",
        platforms: TV_ONLY,
        label: "Use the TV's caption style",
        help: "Size, colours and font from the TV's caption settings when captions are on there. Position still follows the setting below.",
        defaultValue: true,
        // Unset follows the system until any of the app's own style was set (#936).
        readsAbsentAs: (document) =>
          SUBTITLE_APP_STYLE_KEYS.every((key) => readTvValue(document, PLAYER_FEATURE, key) === undefined),
        advanced: true,
      },
      { kind: "number", feature: PLAYER_FEATURE, key: "subtitle_size", label: "Size", min: 50, max: 200, step: 5, unit: "%", defaultValue: tvNumber(PLAYER_FEATURE, "subtitle_size")},
      {
        kind: "number",
        feature: PLAYER_FEATURE,
        key: "subtitle_vertical_offset",
        platforms: TV_ONLY,
        label: "Distance from the bottom",
        min: -20,
        max: 50,
        step: 1,
        defaultValue: tvNumber(PLAYER_FEATURE, "subtitle_vertical_offset"),
      },
      { kind: "toggle", feature: PLAYER_FEATURE, key: "subtitle_bold", platforms: TV_ONLY, label: "Bold", defaultValue: tvBoolean(PLAYER_FEATURE, "subtitle_bold")},
      { kind: "color", feature: PLAYER_FEATURE, key: "subtitle_text_color", platforms: TV_ONLY, label: "Text colour", defaultValue: ARGB_WHITE },
      {
        kind: "color",
        feature: PLAYER_FEATURE,
        key: "subtitle_background_color",
        platforms: TV_ONLY,
        label: "Background colour",
        defaultValue: ARGB_TRANSPARENT,
      },
      { kind: "toggle", feature: PLAYER_FEATURE, key: "subtitle_outline_enabled", platforms: TV_ONLY, label: "Outline", defaultValue: tvBoolean(PLAYER_FEATURE, "subtitle_outline_enabled")},
      { kind: "color", feature: PLAYER_FEATURE, key: "subtitle_outline_color", platforms: TV_ONLY, label: "Outline colour", defaultValue: ARGB_BLACK, visibleWhen: { key: "subtitle_outline_enabled", oneOf: [true] } },
      // No "Outline width": the TV removed it (#780) and nothing else reads it (#1026).
    ],
  },
  {
    id: "subtitle-hdr",
    section: "subtitles",
    title: "HDR and Dolby Vision",
    fields: [
      { kind: "toggle", feature: PLAYER_FEATURE, key: "subtitle_hdr_style_enabled", label: "A separate style for HDR video", help: "Bright white text can be glaring on HDR.", defaultValue: tvBoolean(PLAYER_FEATURE, "subtitle_hdr_style_enabled")},
      { kind: "color", feature: PLAYER_FEATURE, key: "subtitle_hdr_text_color", label: "HDR text colour", defaultValue: ARGB_WHITE, visibleWhen: { key: "subtitle_hdr_style_enabled", oneOf: [true] } },
      { kind: "number", feature: PLAYER_FEATURE, key: "subtitle_hdr_brightness", label: "HDR brightness", unit: "%", min: 0, max: 100, step: 5, defaultValue: tvNumber(PLAYER_FEATURE, "subtitle_hdr_brightness"), visibleWhen: { key: "subtitle_hdr_style_enabled", oneOf: [true] } },
    ],
  },

  // ─── Streams ───
  {
    id: "stream-list",
    section: "streams",
    title: "Stream list",
    fields: [
      { kind: "toggle", feature: STREAM_BADGE_FEATURE, key: "show_file_size_badges", label: "File size badges", defaultValue: tvBoolean(STREAM_BADGE_FEATURE, "show_file_size_badges")},
      { kind: "toggle", feature: STREAM_BADGE_FEATURE, key: "show_addon_logo", label: "Addon logo and name", defaultValue: tvBoolean(STREAM_BADGE_FEATURE, "show_addon_logo")},
      {
        kind: "select",
        feature: STREAM_BADGE_FEATURE,
        key: "stream_badge_placement",
        label: "Badges",
        options: [
          { value: "BOTTOM", label: "Below the release name" },
          { value: "TOP", label: "Above the release name" },
        ],
        defaultValue: "BOTTOM",
      },
    ],
  },

  // ─── Content and metadata ───
  {
    id: "tmdb",
    section: "content",
    title: "TMDB enrichment",
    help: "Fills in artwork and details from TMDB where an addon's are thin. Uses the TMDB key on the TV.",
    fields: [
      { kind: "toggle", feature: TMDB_FEATURE, key: "tmdb_enabled", label: "Use TMDB", defaultValue: tvBoolean(TMDB_FEATURE, "tmdb_enabled")},
      { kind: "select", feature: TMDB_FEATURE, key: "tmdb_language", label: "Language", options: tmdbLanguageOptions, defaultValue: tvString(TMDB_FEATURE, "tmdb_language"), visibleWhen: { key: "tmdb_enabled", oneOf: [true] } },
      { kind: "toggle", feature: TMDB_FEATURE, key: "tmdb_modern_home_enabled", label: "On Home too", defaultValue: tvBoolean(TMDB_FEATURE, "tmdb_modern_home_enabled"), visibleWhen: { key: "tmdb_enabled", oneOf: [true] } },
      { kind: "toggle", feature: TMDB_FEATURE, key: "tmdb_enrich_continue_watching", label: "In Continue Watching", defaultValue: tvBoolean(TMDB_FEATURE, "tmdb_enrich_continue_watching"), visibleWhen: { key: "tmdb_enabled", oneOf: [true] } },
      ...(
        [
          ["tmdb_use_artwork", "Artwork"],
          ["tmdb_use_basic_info", "Title and overview"],
          ["tmdb_use_details", "Details"],
          ["tmdb_use_credits", "Cast and crew"],
          ["tmdb_use_productions", "Production companies"],
          ["tmdb_use_networks", "Networks"],
          ["tmdb_use_episodes", "Episodes"],
          ["tmdb_use_trailers", "Trailers"],
          ["tmdb_use_more_like_this", "More like this"],
          ["tmdb_use_collections", "Collections"],
        ] as const
      ).map(
        ([key, label]): TvSettingField => ({
          kind: "toggle",
          feature: TMDB_FEATURE,
          key,
          label,
          defaultValue: tvBoolean(TMDB_FEATURE, key),
          advanced: true,
          // The TV looks trailers up with TMDB metadata off too, so this one always counts (#1730).
          ...(key === "tmdb_use_trailers" ? {} : { visibleWhen: { key: "tmdb_enabled", oneOf: [true] } }),
        })
      ),
    ],
  },
  {
    id: "discovery",
    section: "content",
    title: "Continue Watching and discovery",
    fields: [
      {
        kind: "choice",
        feature: TRAKT_FEATURE,
        key: "continue_watching_days_cap",
        label: "Continue Watching goes back",
        options: [
          { value: 14, label: "2 weeks" },
          { value: 30, label: "30 days" },
          { value: 60, label: "60 days" },
          { value: 90, label: "90 days" },
          { value: 180, label: "6 months" },
          { value: 365, label: "1 year" },
          { value: 0, label: "Forever" },
        ],
        defaultValue: tvNumber(TRAKT_FEATURE, "continue_watching_days_cap"),
      },
      {
        kind: "select",
        feature: TRAKT_FEATURE,
        key: "more_like_this_source",
        label: "\"More like this\" from",
        help: "Trakt and Simkl need that account connected on the TV.",
        options: [
          { value: "TRAKT", label: "Trakt" },
          { value: "TMDB", label: "TMDB" },
          { value: "SIMKL", label: "Simkl" },
        ],
        defaultValue: "TRAKT",
        advanced: true,
      },
      { kind: "toggle", feature: TRAKT_FEATURE, key: "show_meta_comments", label: "Trakt comments on detail pages", defaultValue: tvBoolean(TRAKT_FEATURE, "show_meta_comments"), advanced: true },
      {
        kind: "select",
        feature: TRAKT_FEATURE,
        key: "library_source_mode",
        label: "Library from",
        help: "Trakt, Simkl and MDBList need that account connected on the TV.",
        options: [
          { value: "LOCAL", label: "Fetch Library (on the TV)" },
          { value: "TRAKT", label: "Trakt" },
          { value: "SIMKL", label: "Simkl" },
          { value: "MDBLIST", label: "MDBList" },
          { value: "FETCH_WEBSITE", label: "Fetch website" },
        ],
        defaultValue: "TRAKT",
      },
      {
        kind: "select",
        feature: TRAKT_FEATURE,
        key: "watch_progress_source",
        label: "Watch progress from",
        help: "Where resume points and Continue Watching come from. Trakt, Simkl and MDBList need that account connected on the TV.",
        options: [
          { value: "TRAKT", label: "Trakt" },
          { value: "SIMKL", label: "Simkl" },
          { value: "MDBLIST", label: "MDBList" },
          { value: "FETCH_SYNC", label: "Fetch Sync" },
          { value: "FETCH_WEBSITE", label: "Fetch website" },
        ],
        defaultValue: "TRAKT",
      },
      {
        kind: "select",
        feature: TRAKT_FEATURE,
        key: "simkl_anime_id_preference",
        label: "Anime IDs from Simkl",
        help: "IMDb and TVDB group an anime's seasons under one title; MyAnimeList and Kitsu give each season its own.",
        options: [
          { value: "IMDB", label: "Prefer IMDb" },
          { value: "MAL", label: "Prefer MyAnimeList" },
          { value: "KITSU", label: "Prefer Kitsu" },
          { value: "TVDB", label: "Prefer TVDB" },
        ],
        defaultValue: "IMDB",
        advanced: true,
      },
      {
        kind: "toggle",
        feature: HIDDEN_TITLES_FEATURE,
        key: "hide_watched",
        platforms: TV_ONLY,
        label: "Hide watched titles",
        help: "Leaves watched movies and finished shows out of Home rows and See all. Continue Watching, the library and lists keep them.",
        defaultValue: false,
      },
    ],
  },
];

/** Every field, in page order. */
export const TV_SETTING_FIELDS: TvSettingField[] = TV_SETTING_GROUPS.flatMap((group) => group.fields);

const PREFERENCE_TYPE: Record<Exclude<TvSettingField["kind"], "number">, TvPreferenceType> = {
  select: "string",
  choice: "int",
  toggle: "boolean",
  color: "int",
  multi: "string_set",
  text: "string",
  palette: "string",
};

const preferenceType = (field: TvSettingField): TvPreferenceType =>
  field.kind === "number" ? (field.numberType ?? "int") : PREFERENCE_TYPE[field.kind];

const isRecord = (value: unknown): value is Record<string, unknown> =>
  typeof value === "object" && value !== null && !Array.isArray(value);

/** The stored value of one key, or undefined when the document doesn't set it. */
export const readTvValue = (document: TvSettingsDocument, feature: string, key: string): unknown => {
  const entry = document.features?.[feature]?.[key];
  return isRecord(entry) ? entry.value : undefined;
};

/** A field's value as its form shows it: the stored one when it has the right type, else the default. */
export const readField = <F extends TvSettingField>(document: TvSettingsDocument, field: F): F["defaultValue"] => {
  const value = readTvValue(document, field.feature, field.key);
  if (value === undefined && field.readsAbsentAs) return field.readsAbsentAs(document) as F["defaultValue"];
  if (field.kind === "multi") {
    return (Array.isArray(value) && value.every((entry) => typeof entry === "string") ? value : field.defaultValue) as F["defaultValue"];
  }
  if (field.kind === "select" && field.unlistedShowsDefault && !field.options.some((option) => option.value === value)) {
    return field.defaultValue;
  }
  if (typeof value === typeof field.defaultValue) return value as F["defaultValue"];
  if (field.kind === "number" && field.legacyKey) {
    const legacy = readTvValue(document, field.feature, field.legacyKey);
    if (typeof legacy === "number") return legacy as F["defaultValue"];
  }
  return field.defaultValue;
};

/** A setting's value as its field shows it, by feature and key; undefined for a key that is no field. */
export const readSetting = (document: TvSettingsDocument, feature: string, key: string): unknown => {
  const field = TV_SETTING_FIELDS.find((f) => f.feature === feature && f.key === key);
  return field ? readField(document, field) : undefined;
};

/** An ARGB int as a CSS colour, alpha included. */
export const argbToCss = (argb: number): string => {
  const rgb = (argb >>> 0) & 0xffffff;
  const alpha = Math.round((argbAlpha(argb) / 255) * 1000) / 1000;
  return `rgba(${(rgb >> 16) & 0xff}, ${(rgb >> 8) & 0xff}, ${rgb & 0xff}, ${alpha})`;
};

/**
 * Whether a field's control is shown: its `visibleWhen` key holds one of the
 * values that make it mean something.
 */
export const isFieldVisible = (document: TvSettingsDocument, field: TvSettingField): boolean => {
  if (!field.visibleWhen) return true;
  const { key, oneOf } = field.visibleWhen;
  const parent = TV_SETTING_FIELDS.find((f) => f.feature === field.feature && f.key === key);
  const value = parent ? readField(document, parent) : readTvValue(document, field.feature, key);
  return oneOf.includes(value as string | boolean | number);
};

/**
 * A copy of `document` with one key set, everything else — other keys, other
 * features, top-level fields — carried over as it was.
 */
export const withTvValue = (
  document: TvSettingsDocument,
  feature: string,
  key: string,
  preference: TvPreference
): TvSettingsDocument => {
  const features = isRecord(document.features) ? document.features : {};
  const current = isRecord(features[feature]) ? features[feature] : {};
  return {
    ...document,
    version: typeof document.version === "number" ? document.version : TV_SETTINGS_DOCUMENT_VERSION,
    features: { ...features, [feature]: { ...current, [key]: preference } },
  };
};

/** A copy of `document` without one key, which the TV reads as its default (or "none"). */
export const withoutTvValue = (document: TvSettingsDocument, feature: string, key: string): TvSettingsDocument => {
  const features = isRecord(document.features) ? document.features : {};
  const current = isRecord(features[feature]) ? features[feature] : null;
  if (!current || !(key in current)) return document;
  const rest = { ...current };
  delete rest[key];
  return { ...document, features: { ...features, [feature]: rest } };
};

/**
 * `document` with a field set, and with what the TV changes alongside it on
 * its own screen: a linked key kept in step, dependent toggles turned off, a
 * "none" choice stored as no key at all.
 */
export const withField = (
  document: TvSettingsDocument,
  field: TvSettingField,
  value: string | boolean | number | string[]
): TvSettingsDocument => {
  if (field.kind === "select" && field.unsetValue !== undefined && value === field.unsetValue) {
    return withoutTvValue(document, field.feature, field.key);
  }
  if (field.kind === "text" && field.blankUnsets && typeof value === "string") {
    if (value.trim() === "") return withoutTvValue(document, field.feature, field.key);
    value = value.trim();
  }
  if (field.kind === "multi" && Array.isArray(value)) {
    // The TV writes sets sorted; matching that keeps a save from looking like a change.
    value = [...new Set(value)].sort();
    if (field.emptyUnsets && value.length === 0) return withoutTvValue(document, field.feature, field.key);
  }
  let next = withTvValue(document, field.feature, field.key, { type: preferenceType(field), value } as TvPreference);
  if (field.kind === "choice" && field.linked && typeof value === "number") {
    next = withTvValue(next, field.feature, field.linked.key, { type: "int", value: field.linked.from(value) });
  }
  if (field.kind === "toggle" && field.offAlsoClears && value === false) {
    for (const key of field.offAlsoClears) {
      next = withTvValue(next, field.feature, key, { type: "boolean", value: false });
    }
  }
  return next;
};

/**
 * Whether a field shows the TV's default: what it reads as (`readField`, so an
 * absent key, a legacy key or an unlisted value counts as the TV reads it)
 * equals its `defaultValue`. Sets compare without regard to order.
 */
export const isFieldDefault = (document: TvSettingsDocument, field: TvSettingField): boolean => {
  const value = readField(document, field);
  if (field.kind === "multi") {
    const current = [...new Set(value as string[])].sort();
    const fallback = [...new Set(field.defaultValue)].sort();
    return current.length === fallback.length && current.every((entry, index) => entry === fallback[index]);
  }
  return value === field.defaultValue;
};

/**
 * `document` with a field back at its default (#1047). Written explicitly
 * through `withField` rather than by removing the key, so a TV that stores
 * another value is overwritten when it syncs, and keys the TV keeps in step
 * (`linked`, `offAlsoClears`) follow as they would on the TV. A field whose
 * "none" or empty value removes the key still does.
 */
export const withFieldDefault = (document: TvSettingsDocument, field: TvSettingField): TvSettingsDocument =>
  withField(document, field, field.defaultValue);

/** `document` with every field of these groups back at its default; other keys are left as they were. */
export const withGroupsDefault = (document: TvSettingsDocument, groups: readonly TvSettingGroup[]): TvSettingsDocument =>
  groups.reduce((doc, group) => group.fields.reduce(withFieldDefault, doc), document);

// ─── Theme preview colours ───

export type TvThemePreview = {
  background: string;
  card: string;
  accent: string;
  /** The label colour on the accent (the Play button's text). */
  onAccent: string;
  /** A focused card's fill; the focus ring itself is white in every theme. */
  focusBackground: string;
};

/**
 * Each built-in theme's colours as the TV draws them, for the Appearance
 * preview. Copied from `BrandPalette.kt` (shared/src/commonMain/kotlin/com/fetch/tv/
 * ui/brand: `Fetch`, `Ocean`, `Emerald`, `Amber`, `White`: background,
 * backgroundCard, accent, onAccent, focusBackground), which `ThemeColors.kt`
 * reads; keep them in step. `CUSTOM` is the Custom theme's untinted ground
 * (`BrandPalette.CustomGround`), its accent coming from the person's colours.
 */
export const TV_THEME_PREVIEW: Record<string, TvThemePreview> = {
  FETCH: { background: "#0a0a0b", card: "#151517", accent: "#dc2b33", onAccent: "#ffffff", focusBackground: "#2a2a2e" },
  OCEAN: { background: "#0a0f14", card: "#131d27", accent: "#4cb5f5", onAccent: "#0a0f14", focusBackground: "#1f3242" },
  EMERALD: { background: "#0b110e", card: "#142019", accent: "#3dd68c", onAccent: "#0b110e", focusBackground: "#213a2d" },
  AMBER: { background: "#120f0b", card: "#201b14", accent: "#f5a524", onAccent: "#120f0b", focusBackground: "#3a2f20" },
  WHITE: { background: "#0d0d0d", card: "#222222", accent: "#f5f5f5", onAccent: "#111111", focusBackground: "#303030" },
  CUSTOM: { background: "#0c0d0f", card: "#20242a", accent: "#b75aff", onAccent: "#ffffff", focusBackground: "#242424" },
};

/** Relative luminance of `#rrggbb`, as WCAG works it out. */
const luminance = (hex: string): number => {
  const channel = (offset: number) => {
    const c = Number.parseInt(hex.slice(offset, offset + 2), 16) / 255;
    return c <= 0.03928 ? c / 12.92 : ((c + 0.055) / 1.055) ** 2.4;
  };
  return 0.2126 * channel(1) + 0.7152 * channel(3) + 0.0722 * channel(5);
};

/** Black or white, whichever reads better on every one of `colors`, as the TV picks a label for the Custom accent. */
const bestLabelOn = (colors: string[]): string => {
  const contrast = (a: number, b: number) => (Math.max(a, b) + 0.05) / (Math.min(a, b) + 0.05);
  const worst = (label: number) => Math.min(...colors.map((color) => contrast(luminance(color), label)));
  return worst(1) >= worst(0) ? "#ffffff" : "#000000";
};

export type TvAppearancePreview = TvThemePreview & {
  /** The accent as CSS: a gradient for a Custom theme of three different colours. */
  accentFill: string;
  fontFamily: string;
  /** The chosen font as the App font field names it. */
  fontLabel: string;
  /** False when the chosen face isn't on the website, and a similar one stands in. */
  fontAvailable: boolean;
};

/** The TV's font choices as CSS `font-family` lists; only Schibsted Grotesk is self-hosted here. */
const TV_FONT_FAMILIES: Record<string, string> = {
  SCHIBSTED_GROTESK: '"Schibsted Grotesk", sans-serif',
  INTER: 'Inter, "Schibsted Grotesk", sans-serif',
  DM_SANS: '"DM Sans", "Schibsted Grotesk", sans-serif',
  OPEN_SANS: '"Open Sans", "Schibsted Grotesk", sans-serif',
};

/** The colours and font the Appearance page has now: theme, custom colours, AMOLED and font. */
export const readAppearancePreview = (document: TvSettingsDocument): TvAppearancePreview => {
  const theme = String(readSetting(document, THEME_FEATURE, "selected_theme") ?? "FETCH");
  let colors = TV_THEME_PREVIEW[theme] ?? TV_THEME_PREVIEW.FETCH!;
  let accentFill = colors.accent;
  if (theme === "CUSTOM") {
    const palette = readPalette(String(readSetting(document, THEME_FEATURE, "custom_theme_colors") ?? DEFAULT_CUSTOM_THEME_COLORS));
    const solid = palette.every((color) => color === palette[0]);
    const brush = solid ? [palette[0]!] : palette;
    colors = { ...colors, accent: palette[0]!, onAccent: bestLabelOn(brush) };
    accentFill = solid ? palette[0]! : `linear-gradient(90deg, ${palette.join(", ")})`;
  }
  const amoled = readSetting(document, THEME_FEATURE, "amoled_mode") === true;
  const pureBlackSurfaces = amoled && readSetting(document, THEME_FEATURE, "amoled_surfaces_mode") === true;
  if (amoled) colors = { ...colors, background: "#000000" };
  if (pureBlackSurfaces) colors = { ...colors, card: "#000000" };
  const font = String(readSetting(document, THEME_FEATURE, "selected_font") ?? "SCHIBSTED_GROTESK");
  const fontField = TV_SETTING_FIELDS.find((f) => f.feature === THEME_FEATURE && f.key === "selected_font");
  return {
    ...colors,
    accentFill,
    fontFamily: TV_FONT_FAMILIES[font] ?? TV_FONT_FAMILIES.SCHIBSTED_GROTESK!,
    fontAvailable: font === "SCHIBSTED_GROTESK",
    fontLabel: fontField?.kind === "select" ? (fontField.options.find((option) => option.value === font)?.label ?? font) : font,
  };
};

// ─── Hero catalogs and pinned Home rows ───
//
// Both are JSON array strings in `layout_settings` holding TV catalog keys:
// `<addonId>_<type>_<catalogId>` for an addon catalog (`catalogRowLegacyKey`
// in the TV's CatalogRow.kt) and `collection_<id>` for a Home folder
// (`homeCollectionKey`). These are built from a website Home row, never parsed
// back: an addon id can hold `_` itself. Keys that match no row here are kept.

export const HERO_CATALOG_KEYS_KEY = "hero_catalog_keys";
/** The single hero catalog older TVs stored; still read when the list is absent. */
export const LEGACY_HERO_CATALOG_KEY = "hero_catalog_key";
export const PINNED_CATALOG_KEYS_KEY = "pinned_home_catalog_keys";

/** The TV's `catalogTypeKey`: the content types it knows in their API spelling, anything else as given. */
const catalogTypeKey = (type: string): string => {
  const trimmed = type.trim();
  const lower = trimmed.toLowerCase();
  return ["movie", "series", "channel", "tv"].includes(lower) ? lower : trimmed;
};

const decodeKeyPart = (part: string): string | null => {
  try {
    return decodeURIComponent(part);
  } catch {
    return null;
  }
};

/**
 * The TV's catalog key for a website Home row (`addon:<addonId>:<type>:<catalogId>`
 * or `collection:<id>`, each part URI-encoded), or null for a row the TV
 * doesn't key that way (lists, built-in rows, anything else).
 */
export const tvCatalogKey = (row: { key: string }): string | null => {
  const [source, ...parts] = row.key.split(":");
  const decoded = parts.map(decodeKeyPart);
  if (decoded.some((part) => part === null || part === "")) return null;
  const [first, second, third] = decoded as string[];
  if (source === "addon" && decoded.length === 3) return `${first}_${catalogTypeKey(second!)}_${third}`;
  if (source === "collection" && decoded.length === 1) return `collection_${first}`;
  return null;
};

/** The TV's `parseCatalogKeys`: a JSON array of strings, trimmed, blanks and repeats dropped; anything else is none. */
const parseCatalogKeys = (raw: unknown): string[] => {
  if (typeof raw !== "string" || raw.trim() === "") return [];
  try {
    const parsed: unknown = JSON.parse(raw);
    return Array.isArray(parsed) ? normalizeCatalogKeys(parsed.filter((key): key is string => typeof key === "string")) : [];
  } catch {
    return [];
  }
};

const normalizeCatalogKeys = (keys: readonly string[]): string[] => [
  ...new Set(keys.map((key) => key.trim()).filter((key) => key !== "")),
];

const withCatalogKeys = (document: TvSettingsDocument, key: string, keys: readonly string[]): TvSettingsDocument => {
  const normalized = normalizeCatalogKeys(keys);
  return normalized.length === 0
    ? withoutTvValue(document, LAYOUT_FEATURE, key)
    : withTvValue(document, LAYOUT_FEATURE, key, { type: "string", value: JSON.stringify(normalized) });
};

/** The catalogs feeding Home's hero; with no list, the single one older TVs stored, as the TV reads it. */
export const readHeroCatalogKeys = (document: TvSettingsDocument): string[] => {
  const keys = parseCatalogKeys(readTvValue(document, LAYOUT_FEATURE, HERO_CATALOG_KEYS_KEY));
  if (keys.length > 0) return keys;
  const legacy = readTvValue(document, LAYOUT_FEATURE, LEGACY_HERO_CATALOG_KEY);
  return typeof legacy === "string" && legacy.trim() !== "" ? [legacy.trim()] : [];
};

/** `document` with the hero's catalogs set; none removes the key. The legacy single key is left alone. */
export const withHeroCatalogKeys = (document: TvSettingsDocument, keys: readonly string[]): TvSettingsDocument =>
  withCatalogKeys(document, HERO_CATALOG_KEYS_KEY, keys);

/** Rows pinned to the top of Home, in the order they were pinned. */
export const readPinnedCatalogKeys = (document: TvSettingsDocument): string[] =>
  parseCatalogKeys(readTvValue(document, LAYOUT_FEATURE, PINNED_CATALOG_KEYS_KEY));

/** `document` with the pinned rows set; none removes the key. */
export const withPinnedCatalogKeys = (document: TvSettingsDocument, keys: readonly string[]): TvSettingsDocument =>
  withCatalogKeys(document, PINNED_CATALOG_KEYS_KEY, keys);

/** Pins `key` below the rows already pinned, or unpins it, as the TV's `togglePinnedHomeCatalogKey`. */
export const togglePinnedCatalogKey = (document: TvSettingsDocument, key: string): TvSettingsDocument => {
  const current = readPinnedCatalogKeys(document);
  return withPinnedCatalogKeys(document, current.includes(key) ? current.filter((k) => k !== key) : [...current, key]);
};

/** Adds `key` to the hero's catalogs, or takes it out. */
export const toggleHeroCatalogKey = (document: TvSettingsDocument, key: string): TvSettingsDocument => {
  const current = readHeroCatalogKeys(document);
  return withHeroCatalogKeys(document, current.includes(key) ? current.filter((k) => k !== key) : [...current, key]);
};

// ─── Custom theme colours ───

const HEX_COLOR = /^#?[0-9a-f]{6}$/i;

/** The custom theme's colours as `#rrggbb`, the TV's default when the stored value doesn't parse, as `decode` does. */
export const readPalette = (encoded: string, count = 3): string[] => {
  const colors = encoded.split(",").map((part) => part.trim());
  if (colors.length !== count || !colors.every((c) => HEX_COLOR.test(c))) {
    return DEFAULT_CUSTOM_THEME_COLORS.split(",").map((c) => c.toLowerCase());
  }
  return colors.map((c) => `#${c.replace(/^#/, "").toLowerCase()}`);
};

/** Colours in the TV's encoding: `#RRGGBB,#RRGGBB,#RRGGBB`. */
export const encodePalette = (colors: string[]): string =>
  colors.map((c) => `#${c.replace(/^#/, "").toUpperCase()}`).join(",");

// ─── Stream ranking rules ───
//
// Stored as a JSON string under `player_settings.stream_ranking_rules`, the
// TV's `StreamRankingRules` serialized with defaults left out. The TV reads it
// with `ignoreUnknownKeys`, so only the fields below are edited here and the
// rest of the object is carried through as it was.

/** `StreamResolution` in the app, best first. `UNKNOWN` is only a minimum ("any"). */
export const STREAM_RESOLUTIONS: Option[] = [
  { value: "UHD_2160", label: "4K" },
  { value: "QHD_1440", label: "1440p" },
  { value: "FHD_1080", label: "1080p" },
  { value: "HD_720", label: "720p" },
  { value: "SD_576", label: "576p" },
  { value: "SD_480", label: "480p" },
  { value: "SD_360", label: "360p" },
];

/** The "no minimum" resolution: the TV's `StreamResolution.UNKNOWN`. */
export const ANY_RESOLUTION = "UNKNOWN";

/** `VideoCodec` in the app. */
export const VIDEO_CODECS: Option[] = [
  { value: "AV1", label: "AV1" },
  { value: "HEVC", label: "HEVC" },
  { value: "AVC", label: "H.264" },
  { value: "VP9", label: "VP9" },
  { value: "VC1", label: "VC-1" },
  { value: "MPEG2", label: "MPEG-2" },
];

/** `AudioFormat` in the app. */
export const AUDIO_FORMATS: Option[] = [
  { value: "TRUEHD", label: "TrueHD" },
  { value: "DTS_HD_MA", label: "DTS-HD MA" },
  { value: "DTS_X", label: "DTS:X" },
  { value: "DTS", label: "DTS" },
  { value: "EAC3", label: "DD+" },
  { value: "AC3", label: "DD" },
  { value: "FLAC", label: "FLAC" },
  { value: "OPUS", label: "Opus" },
  { value: "AAC", label: "AAC" },
  { value: "MP3", label: "MP3" },
];

/** `ReleaseSource` in the app, best first. */
export const RELEASE_SOURCES: Option[] = [
  { value: "REMUX", label: "Remux" },
  { value: "BLURAY", label: "BluRay" },
  { value: "WEB_DL", label: "WEB-DL" },
  { value: "WEBRIP", label: "WEBRip" },
  { value: "HDTV", label: "HDTV" },
  { value: "DVD", label: "DVD" },
  { value: "TELESYNC", label: "TS" },
  { value: "CAM", label: "CAM" },
];

/** The Dolby Vision profiles the TV tells apart. */
export const DOLBY_VISION_PROFILES: NumberOption[] = [
  { value: 5, label: "Profile 5" },
  { value: 7, label: "Profile 7" },
  { value: 8, label: "Profile 8" },
];

/** `StreamLanguage` in the app: the languages a stream's name or flags can be matched against. */
export const STREAM_LANGUAGES: Option[] = [
  { value: "ENGLISH", label: "English" },
  { value: "HINDI", label: "Hindi" },
  { value: "ITALIAN", label: "Italian" },
  { value: "SPANISH", label: "Spanish" },
  { value: "LATINO", label: "Latino" },
  { value: "FRENCH", label: "French" },
  { value: "GERMAN", label: "German" },
  { value: "PORTUGUESE", label: "Portuguese" },
  { value: "POLISH", label: "Polish" },
  { value: "CZECH", label: "Czech" },
  { value: "RUSSIAN", label: "Russian" },
  { value: "JAPANESE", label: "Japanese" },
  { value: "KOREAN", label: "Korean" },
  { value: "CHINESE", label: "Chinese" },
  { value: "HEBREW", label: "Hebrew" },
  { value: "MULTI", label: "Multi audio" },
];

/**
 * Every field of the TV's `StreamRankingRules`, with its defaults. Lists that
 * are sets on the TV are arrays here too; their order is kept but means
 * nothing. Fields a newer TV adds are carried through untouched.
 */
export type RankingRules = {
  // Prefer
  preferredResolution: string;
  preferredCodecs: string[];
  preferredAudio: string[];
  preferredLanguages: string[];
  preferHdr: boolean;
  preferCachedDebrid: boolean;
  preferOwnLibrary: boolean;
  preferredKeywords: string[];
  preferredReleaseGroups: string[];
  preferredAddons: string[];
  /** Larger streams are still allowed but rank lower; null means no preference. */
  preferredMaxSizeGb: number | null;
  // Require
  maxResolution: string;
  minResolution: string;
  requiredLanguages: string[];
  maxSizeGb: number | null;
  minSizeGb: number | null;
  dropUndecodable: boolean;
  // Exclude
  excludedResolutions: string[];
  excludedSources: string[];
  excludedCodecs: string[];
  excludedAudio: string[];
  excludedLanguages: string[];
  excludedKeywords: string[];
  excludedReleaseGroups: string[];
  excludedDolbyVisionProfiles: number[];
  excludeDolbyVision: boolean;
  excludeHdr: boolean;
  excludeCamAndTelesync: boolean;
  exclude3d: boolean;
  // Limits
  maxPerResolution: number;
  maxPerSource: number;
  maxResults: number;
  [key: string]: unknown;
};

export const DEFAULT_RANKING_RULES: RankingRules = {
  preferredResolution: "UHD_2160",
  preferredCodecs: [],
  preferredAudio: [],
  preferredLanguages: [],
  preferHdr: true,
  preferCachedDebrid: true,
  preferOwnLibrary: true,
  preferredKeywords: [],
  preferredReleaseGroups: [],
  preferredAddons: [],
  preferredMaxSizeGb: null,
  maxResolution: "UHD_2160",
  minResolution: ANY_RESOLUTION,
  requiredLanguages: [],
  maxSizeGb: null,
  minSizeGb: null,
  dropUndecodable: true,
  excludedResolutions: [],
  excludedSources: [],
  excludedCodecs: [],
  excludedAudio: [],
  excludedLanguages: [],
  excludedKeywords: [],
  excludedReleaseGroups: [],
  excludedDolbyVisionProfiles: [],
  excludeDolbyVision: false,
  excludeHdr: false,
  excludeCamAndTelesync: true,
  exclude3d: true,
  maxPerResolution: 0,
  maxPerSource: 0,
  maxResults: 0,
};

type RankingFieldKind = "enum" | "enumList" | "stringList" | "intList" | "boolean" | "size" | "count";

/** How each field is typed, and the values an enum field may hold on the TV. */
const RANKING_FIELD_KINDS: Record<keyof typeof DEFAULT_RANKING_RULES & string, { kind: RankingFieldKind; values?: readonly (string | number)[] }> = (() => {
  // The values each enum may hold come from the TV's own StreamRankingRules,
  // through the generated schema (#1049); the labels above are only for display.
  const tv = (field: string): readonly string[] => {
    const spec = TV_SYNC_SCHEMA.rankingRules.fields[field];
    return (spec?.items ?? spec)?.values ?? [];
  };
  const enumField = (field: string) => ({ kind: "enum" as const, values: tv(field) });
  const enumList = (field: string) => ({ kind: "enumList" as const, values: tv(field) });
  return {
    preferredResolution: enumField("preferredResolution"),
    preferredCodecs: enumList("preferredCodecs"),
    preferredAudio: enumList("preferredAudio"),
    preferredLanguages: enumList("preferredLanguages"),
    preferHdr: { kind: "boolean" },
    preferCachedDebrid: { kind: "boolean" },
    preferOwnLibrary: { kind: "boolean" },
    preferredKeywords: { kind: "stringList" },
    preferredReleaseGroups: { kind: "stringList" },
    preferredAddons: { kind: "stringList" },
    preferredMaxSizeGb: { kind: "size" },
    maxResolution: enumField("maxResolution"),
    minResolution: enumField("minResolution"),
    requiredLanguages: enumList("requiredLanguages"),
    maxSizeGb: { kind: "size" },
    minSizeGb: { kind: "size" },
    dropUndecodable: { kind: "boolean" },
    excludedResolutions: enumList("excludedResolutions"),
    excludedSources: enumList("excludedSources"),
    excludedCodecs: enumList("excludedCodecs"),
    excludedAudio: enumList("excludedAudio"),
    excludedLanguages: enumList("excludedLanguages"),
    excludedKeywords: { kind: "stringList" },
    excludedReleaseGroups: { kind: "stringList" },
    excludedDolbyVisionProfiles: { kind: "intList" },
    excludeDolbyVision: { kind: "boolean" },
    excludeHdr: { kind: "boolean" },
    excludeCamAndTelesync: { kind: "boolean" },
    exclude3d: { kind: "boolean" },
    maxPerResolution: { kind: "count" },
    maxPerSource: { kind: "count" },
    maxResults: { kind: "count" },
  };
})();

/** The fields of `RankingRules` the TV defines, in the order above. */
export const RANKING_RULE_FIELDS = Object.keys(DEFAULT_RANKING_RULES) as (keyof typeof DEFAULT_RANKING_RULES & string)[];

/**
 * One field's value in the type the TV decodes, or undefined when it isn't
 * one. With `knownOnly`, enum values this build doesn't list are dropped too
 * (an import: the TV would refuse the whole object over one); without it they
 * are kept, since a newer TV may know them.
 */
const sanitizeRankingField = (key: string, value: unknown, knownOnly: boolean): unknown => {
  const spec = RANKING_FIELD_KINDS[key as keyof typeof RANKING_FIELD_KINDS];
  // A field this build doesn't know: kept on the stored document (a newer TV's), left out of an import.
  if (!spec) return knownOnly ? undefined : value;
  const known = (entry: unknown) => !knownOnly || spec.values === undefined || spec.values.includes(entry as string);
  switch (spec.kind) {
    case "enum":
      return typeof value === "string" && known(value) ? value : undefined;
    case "enumList":
    case "stringList": {
      if (!Array.isArray(value)) return undefined;
      const strings = value.filter((entry): entry is string => typeof entry === "string");
      const cleaned = spec.kind === "stringList" ? strings.map((entry) => entry.trim()).filter(Boolean) : strings.filter(known);
      return [...new Set(cleaned)];
    }
    case "intList":
      return Array.isArray(value)
        ? [...new Set(value.filter((entry): entry is number => typeof entry === "number" && Number.isInteger(entry)))]
        : undefined;
    case "boolean":
      return typeof value === "boolean" ? value : undefined;
    case "size":
      if (value === null) return null;
      return typeof value === "number" && Number.isFinite(value) && value > 0 ? value : undefined;
    case "count":
      return typeof value === "number" && Number.isInteger(value) && value >= 0 ? value : undefined;
  }
};

const rulesFrom = (parsed: Record<string, unknown>, knownOnly: boolean): RankingRules => {
  const rules: RankingRules = { ...DEFAULT_RANKING_RULES };
  for (const [key, value] of Object.entries(parsed)) {
    const clean = sanitizeRankingField(key, value, knownOnly);
    if (clean !== undefined) rules[key] = clean;
  }
  return rules;
};

/**
 * The rules the document holds, over the TV's defaults. A field of the wrong
 * type reads as its default (the TV would refuse it); unknown fields, and
 * values a newer TV may have added to a list, are kept.
 */
export const readRankingRules = (document: TvSettingsDocument): RankingRules => {
  const raw = readTvValue(document, PLAYER_FEATURE, RANKING_RULES_KEY);
  if (typeof raw !== "string") return { ...DEFAULT_RANKING_RULES };
  try {
    const parsed: unknown = JSON.parse(raw);
    return isRecord(parsed) ? rulesFrom(parsed, false) : { ...DEFAULT_RANKING_RULES };
  } catch {
    return { ...DEFAULT_RANKING_RULES };
  }
};

const sameJson = (a: unknown, b: unknown): boolean => JSON.stringify(a) === JSON.stringify(b);

/**
 * The rules as the TV stores them: fields at their default left out (the TV
 * serializes with `encodeDefaults = false`), so a save from here changes only
 * what was changed, and a field-level merge sees nothing else move.
 */
export const storedRankingRules = (rules: RankingRules): Record<string, unknown> => {
  const stored: Record<string, unknown> = {};
  for (const [key, value] of Object.entries(rules)) {
    if (value === undefined) continue;
    if (key in DEFAULT_RANKING_RULES && sameJson(value, DEFAULT_RANKING_RULES[key])) continue;
    stored[key] = value;
  }
  return stored;
};

export const withRankingRules = (document: TvSettingsDocument, rules: RankingRules): TvSettingsDocument =>
  withTvValue(document, PLAYER_FEATURE, RANKING_RULES_KEY, { type: "string", value: JSON.stringify(storedRankingRules(rules)) });

/** The rules as a JSON file to keep or move: only what differs from the defaults. */
export const exportRankingRules = (rules: RankingRules): string => `${JSON.stringify(storedRankingRules(rules), null, 2)}\n`;

export type RankingRulesImport = { ok: true; rules: RankingRules; ignored: string[] } | { ok: false; error: string };

/**
 * Rules from an exported file (or the TV's stored string). Fields are checked
 * against the TV's types and values; anything the TV couldn't read is left
 * out and named in `ignored`, so one bad value can't make the TV fall back to
 * its defaults for everything.
 */
export const importRankingRules = (text: string): RankingRulesImport => {
  let parsed: unknown;
  try {
    parsed = JSON.parse(text);
  } catch {
    return { ok: false, error: "That isn't JSON." };
  }
  // Also accept the stored form: a JSON string holding the object.
  if (typeof parsed === "string") {
    try {
      parsed = JSON.parse(parsed);
    } catch {
      return { ok: false, error: "That isn't a set of ranking rules." };
    }
  }
  if (!isRecord(parsed)) return { ok: false, error: "That isn't a set of ranking rules (expected a JSON object)." };
  // `ignored`: fields dropped or cleaned up. `usable`: known fields with something left to keep.
  const ignored: string[] = [];
  let usable = 0;
  for (const [key, value] of Object.entries(parsed)) {
    const clean = sanitizeRankingField(key, value, true);
    // A list that only held values the TV doesn't know has nothing left to keep; an empty one sent as such does.
    const emptiedList = Array.isArray(value) && value.length > 0 && Array.isArray(clean) && clean.length === 0;
    if (clean !== undefined && !emptiedList) usable++;
    if (clean === undefined || !sameJson(clean, value)) ignored.push(key);
  }
  if (Object.keys(parsed).length > 0 && usable === 0) {
    return { ok: false, error: "None of those fields are ranking rules this TV knows." };
  }
  return { ok: true, rules: rulesFrom(parsed, true), ignored };
};

// ─── MDBList ratings ───
//
// Which MDBList ratings a detail page shows, and in what order: the TV's
// `MDBListSettingsDataStore`, synced under `mdblist_settings`. The API key in
// that DataStore is never in this document (the TV leaves credentials out), so
// the website keeps its own; these are only the display choices, shared by
// both.

export type HiddenTitle = { key: string; ids: string[]; type: string; name: string; poster?: string; hiddenAt: number };

/** The profile's "Not interested" titles, newest first; entries that don't parse are skipped. */
export const readHiddenTitles = (document: TvSettingsDocument): HiddenTitle[] => {
  const feature = document.features?.[HIDDEN_TITLES_FEATURE];
  if (!isRecord(feature)) return [];
  const titles: HiddenTitle[] = [];
  for (const [key, entry] of Object.entries(feature)) {
    if (!key.startsWith(HIDDEN_TITLE_KEY_PREFIX) || !isRecord(entry) || typeof entry.value !== "string") continue;
    try {
      const parsed: unknown = JSON.parse(entry.value);
      if (!isRecord(parsed) || !Array.isArray(parsed.ids)) continue;
      const ids = parsed.ids.filter((id): id is string => typeof id === "string" && id.trim() !== "");
      if (ids.length === 0) continue;
      titles.push({
        key,
        ids,
        type: typeof parsed.type === "string" ? parsed.type : "",
        name: typeof parsed.name === "string" && parsed.name !== "" ? parsed.name : ids[0]!,
        ...(typeof parsed.poster === "string" && parsed.poster !== "" ? { poster: parsed.poster } : {}),
        hiddenAt: typeof parsed.hiddenAt === "number" ? parsed.hiddenAt : 0,
      });
    } catch {
      // A damaged entry hides nothing on the TV either.
    }
  }
  return titles.sort((a, b) => b.hiddenAt - a.hiddenAt || a.name.localeCompare(b.name));
};

/** `document` with one "Not interested" title restored, as the TV's Settings does. */
export const withRestoredTitle = (document: TvSettingsDocument, key: string): TvSettingsDocument =>
  withoutTvValue(document, HIDDEN_TITLES_FEATURE, key);

export const MDBLIST_FEATURE = "mdblist_settings";

/** The TV's `MDBListSettings.DEFAULT_RATING_ORDER`. */
export const MDBLIST_RATING_SOURCES = [
  "imdb",
  "trakt",
  "tmdb",
  "tomatoes",
  "audience",
  "letterboxd",
  "metacritic",
  "mal",
] as const;

export type MdbListRatingSource = (typeof MDBLIST_RATING_SOURCES)[number];

export const MDBLIST_RATING_LABELS: Record<MdbListRatingSource, string> = {
  imdb: "IMDb",
  trakt: "Trakt",
  tmdb: "TMDB",
  tomatoes: "Rotten Tomatoes",
  audience: "Audience",
  letterboxd: "Letterboxd",
  metacritic: "Metacritic",
  mal: "MyAnimeList",
};

export type MdbListRatingSettings = {
  /** `mdblist_enabled`: off until the profile turns it on, as on the TV. */
  enabled: boolean;
  shown: Record<MdbListRatingSource, boolean>;
  order: MdbListRatingSource[];
  /** `mdblist_show_on_hero`: the ratings on Home's hero too; off unless chosen, as on the TV. */
  showOnHero: boolean;
};

const MDBLIST_ENABLED_KEY = "mdblist_enabled";
const MDBLIST_ORDER_KEY = "mdblist_rating_order";
const MDBLIST_SHOW_ON_HERO_KEY = "mdblist_show_on_hero";
const mdbListShowKey = (source: MdbListRatingSource) => `mdblist_show_${source}`;

const isRatingSource = (value: string): value is MdbListRatingSource =>
  (MDBLIST_RATING_SOURCES as readonly string[]).includes(value);

export const readMdbListRatingSettings = (document: TvSettingsDocument): MdbListRatingSettings => {
  const enabled = readTvValue(document, MDBLIST_FEATURE, MDBLIST_ENABLED_KEY);
  const shown = {} as Record<MdbListRatingSource, boolean>;
  for (const source of MDBLIST_RATING_SOURCES) {
    const value = readTvValue(document, MDBLIST_FEATURE, mdbListShowKey(source));
    shown[source] = typeof value === "boolean" ? value : true;
  }
  const stored = readTvValue(document, MDBLIST_FEATURE, MDBLIST_ORDER_KEY);
  const listed = typeof stored === "string" ? stored.split(",").map((entry) => entry.trim()) : [];
  // A source this build doesn't know (a newer TV's) is dropped, and one the
  // stored order leaves out goes on the end rather than vanishing.
  const order = [...new Set(listed.filter(isRatingSource))];
  for (const source of MDBLIST_RATING_SOURCES) if (!order.includes(source)) order.push(source);
  const showOnHero = readTvValue(document, MDBLIST_FEATURE, MDBLIST_SHOW_ON_HERO_KEY);
  return { enabled: enabled === true, shown, order, showOnHero: showOnHero === true };
};

/**
 * `document` with `settings` written in. Only the keys whose value changed are
 * written: a default this page shows but nobody chose stays unset, so a merge
 * with what a TV saved meanwhile doesn't read it as an edit made here.
 *
 * With `base` (the document as loaded), a value set back to what `base` had
 * gets `base`'s own entry back — unset again if it was unset — so an edit and
 * its undo leave nothing changed.
 */
export const withMdbListRatingSettings = (
  document: TvSettingsDocument,
  settings: MdbListRatingSettings,
  base?: TvSettingsDocument
): TvSettingsDocument => {
  const current = readMdbListRatingSettings(document);
  const loaded = base ? readMdbListRatingSettings(base) : null;
  const write = (next: TvSettingsDocument, key: string, preference: TvPreference, same: (s: MdbListRatingSettings) => boolean) => {
    if (base && loaded && same(loaded)) {
      const stored = readTvEntry(base, key);
      return stored === undefined ? withoutTvValue(next, MDBLIST_FEATURE, key) : withTvValue(next, MDBLIST_FEATURE, key, stored);
    }
    return same(current) ? next : withTvValue(next, MDBLIST_FEATURE, key, preference);
  };
  let next = write(
    document,
    MDBLIST_ENABLED_KEY,
    { type: "boolean", value: settings.enabled },
    (s) => s.enabled === settings.enabled
  );
  for (const source of MDBLIST_RATING_SOURCES) {
    next = write(
      next,
      mdbListShowKey(source),
      { type: "boolean", value: settings.shown[source] },
      (s) => s.shown[source] === settings.shown[source]
    );
  }
  const order = settings.order.join(",");
  next = write(next, MDBLIST_ORDER_KEY, { type: "string", value: order }, (s) => s.order.join(",") === order);
  next = write(
    next,
    MDBLIST_SHOW_ON_HERO_KEY,
    { type: "boolean", value: settings.showOnHero },
    (s) => s.showOnHero === settings.showOnHero
  );
  // An undo that empties a feature `base` never had takes the feature away too, so it matches `base`.
  const feature = next.features?.[MDBLIST_FEATURE];
  if (base && base.features?.[MDBLIST_FEATURE] === undefined && feature && Object.keys(feature).length === 0) {
    const features = { ...next.features };
    delete features[MDBLIST_FEATURE];
    // A document loaded without `features` goes back to having none, so it still matches `base`.
    if (base.features === undefined && Object.keys(features).length === 0) {
      const rest = { ...next };
      delete rest.features;
      // An edit stamps a version on a document that had none; with nothing left, it goes too.
      if (base.version === undefined) delete rest.version;
      return rest;
    }
    return { ...next, features };
  }
  return next;
};

const readTvEntry = (document: TvSettingsDocument, key: string): TvPreference | undefined => {
  const feature = document.features?.[MDBLIST_FEATURE];
  if (!isRecord(feature) || !Object.hasOwn(feature, key)) return undefined;
  return feature[key] as TvPreference;
};

/** What a conflict on one of these keys is called, or undefined for a key that isn't one. */
export const mdbListSettingLabel = (key: string): string | undefined => {
  if (key === MDBLIST_ENABLED_KEY) return "Show MDBList ratings";
  if (key === MDBLIST_ORDER_KEY) return "The order of the ratings";
  if (key === MDBLIST_SHOW_ON_HERO_KEY) return "Show ratings on the Home hero";
  const source = MDBLIST_RATING_SOURCES.find((candidate) => mdbListShowKey(candidate) === key);
  return source ? `Whether ${MDBLIST_RATING_LABELS[source]} is shown` : undefined;
};

/** The sources a detail page shows, in the order it shows them. */
export const visibleMdbListSources = (settings: MdbListRatingSettings): MdbListRatingSource[] =>
  settings.order.filter((source) => settings.shown[source]);

// ─── Colours ───

/** `#rrggbb` for an ARGB int, ignoring alpha. */
export const argbToHex = (argb: number): string => `#${((argb >>> 0) & 0xffffff).toString(16).padStart(6, "0")}`;

/** The alpha channel of an ARGB int, 0–255. */
export const argbAlpha = (argb: number): number => (argb >>> 24) & 0xff;

/** An ARGB int, signed as the TV stores it, from `#rrggbb` and an alpha 0–255. */
export const hexToArgb = (hex: string, alpha = 0xff): number => {
  const rgb = Number.parseInt(hex.replace(/^#/, ""), 16) & 0xffffff;
  return ((alpha & 0xff) << 24) | rgb;
};
