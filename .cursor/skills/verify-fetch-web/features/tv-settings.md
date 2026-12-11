# TV › TV settings (Appearance, Layout, Playback, Subtitles, Streams, Content)

The TV app's own settings, edited on the website and synced to every TV the
profile uses. Six pages on the TV page, all drawn by one form
(`components/tv/TvSettingsForm.tsx`) from the shared schema
(`packages/shared/src/tv-settings.ts`): each field has a kind (toggle, choice,
select, number, text, colour, palette, multi), a default, sometimes a condition
on another field (`visibleWhen`), and a platform mark (`TV only`, `Desktop only`).
Saved as one versioned document per profile (`GET`/`PUT /profiles/<id>/settings/tv`,
`If-Match`), grouped by feature (`player_settings`, `layout_settings`, …) as
`{ type, value }` entries. Settings tied to the TV itself (refresh rate, audio
passthrough) are not in it.

## Sub-features

- `pages` `/tv?section=`: `tv-appearance` (Appearance: theme, AMOLED, font, settings mode; with a preview), `tv-layout` (Layout: hero, posters, Continue Watching, detail pages, trailers; with a Home preview), `tv-settings` (**Playback**), `tv-subtitles` (Subtitles: languages, size, colours, HDR style; with a preview), `tv-streams` (Streams: ranking rules and stream badges), `tv-content` (Content and metadata: TMDB details, Continue Watching window, recommendations, `Not interested` titles to restore).
- `fields` region per page (`Playback`, …), a region per group (`Auto-play`, `Next episode`, `Player`, `Skipping`, `When a title ends`, `Audio` on Playback). Accessible names are the label, then `TV only` / help text: match with `^<label>`. A changed field shows `Changed from the TV's default` and `Reset <label> to default`.
- `advanced` switch `Show advanced settings` (`N more settings the TV shows in Advanced mode.` / `Every setting on this page is showing.`): defaults to the TV's settings mode; flipping it is a view choice for this visit, not saved.
- `auto-play-pattern` `When you pick a title` = `Play the first stream matching a pattern` shows `Pattern (regular expression)`, `Preset`, and `Try it on release names, one per line` (`N of M would auto-play; the TV plays the first in its list.`). The pattern is checked as the TV's RE2 would run it: `Add a pattern: with none, nothing auto-plays.` (blank or no letter/digit), `The TV can't run this pattern…` (lookbehind, backreferences, …), `Keep the pattern under N characters…`; while it fails, `Save settings` is disabled with `Fix the auto-play pattern first: …`. `Only auto-play from` lists the TV's addons.
- `save` `Save settings` → `Saved. The TV picks this up within a minute while this profile is open in Fetch.`; `Discard changes`; a conflict notice (`These settings were …`) when a TV saved in between. Until a TV or the website saves, the page says `Nothing has been synced from a TV yet, so these show the TV's defaults.`
- `reset-page` `Reset this page to defaults` (disabled at defaults) → inline alertdialog `Reset this page to defaults?` → `Reset to defaults` (nothing saved until `Save settings`; Streams keeps ranking rules and badges, Content keeps Not interested titles).

## How to get to it (user POV)

- Sidebar `TV` → a tile (`Appearance`, `Layout`, `Playback`, `Subtitles`, `Streams`, `Content and metadata`), or `/tv?section=<id>`. For the profile picked on the TV page.

## Driving it with web.cjs

Preconditions:

- Seeded run, `web.cjs <RUN> signin` done (Default). `node $F/scripts/web.cjs <RUN> run $F/journeys/tv-settings.cjs`. The journey drives **Playback** (the richest page; the others are the same form).

Steps (`journeys/tv-settings.cjs`):

- `Show advanced settings` on → `Every setting on this page is showing.`; Save stays disabled.
- `Try the next stream when one fails` off; `Countdown` 8 → 12 (Tab commits); `Skip forward` → `60 s`; `Skip automatically` › `Recap`: four `Changed from the TV's default`. `Hide controls after` → `8 s`, then `Reset Hide controls after to default` → `4 s`.
- `When you pick a title` → `Play the first stream matching a pattern`: empty → `Add a pattern…`; `(?<=WEB)2160p` → `The TV can't run this pattern…`, Save disabled with `Fix the auto-play pattern first…`; `2160p|4k` → `The TV can run this…`; the tester with a 2160p and a 1080p name → `1 of 2 would auto-play`.
- `Save settings` → saved line. `GET settings/tv` `player_settings`: `stream_auto_play_mode REGEX_MATCH`, `stream_auto_play_regex "2160p|4k"`, `stream_auto_play_next_source_on_failure false`, `auto_play_countdown_seconds 12`, `seek_forward_seconds 60`, `auto_skip_segment_types ["recap"]`.
- Reload keeps all of it, and the "Nothing has been synced" note is gone.
- `Skip forward` → `90 s` → `Discard changes` → `60 s`, Save disabled.
- `Reset this page to defaults` → `Reset to defaults` → `Save settings` → the API has `BEST_MATCH`, `8`, `30`, `[]`, an empty pattern.
- Cleanup: `PUT settings/tv` back to the document it started with (`If-Match`).

The other five pages (`journeys/tv-settings-pages.cjs`, same preconditions):

- **Appearance:** `Theme` → `Custom` shows `Custom colours` (three `type=color`
  inputs, `Custom colours: colour N`; `fill("#rrggbb")` works); colours 1 and 3
  set; `App font` → `Inter` (the preview reads `Font: Inter (shown in a similar
  font).`); `AMOLED mode` on shows `Pure black surfaces` → on; `Settings shown
  on the TV` → `Advanced`. API: `selected_theme CUSTOM`, `custom_theme_colors
  "#2255FF,#EC70A9,#22CC88"` (upper-case, comma-joined), `selected_font INTER`,
  `amoled_mode`/`amoled_surfaces_mode true`, `mode ADVANCED`.
- **Layout:** opens with `Every setting on this page is showing.`, because the
  mode is now Advanced. `Show the hero` off hides `Full-screen hero backdrop`;
  `Card size` → `Compact`; `Custom poster URL pattern` (text, advanced) set.
  API: `hero_section_enabled false`, `poster_card_width_dp 104` /
  `poster_card_height_dp 156` (a card size is stored as dimensions),
  `custom_poster_url_pattern`.
- **Subtitles:** `Size (%)` → 130; colour textboxes `Text colour`, `Background
  colour` (untick its `Transparent` first) and, after `A separate style for HDR
  video` on, `HDR text colour`. Colours are stored as signed 32-bit ARGB ints
  (`#ffcc00` → `-13312`, i.e. `0xFFFFCC00 | 0`).
- **Streams:** `Badges` → `Above the release name` (`stream_badge_placement
  TOP`). In region `Best match ranking`: `Add HEVC to Video codecs, most wanted
  first`, `Words to prefer` REMUX, `Must have one of these audio languages` ›
  English. These are stored as one JSON string, `player_settings.stream_ranking_rules`
  `{"preferredCodecs":["HEVC"],"preferredKeywords":["REMUX"],"requiredLanguages":["ENGLISH"]}`,
  saved by the same `Save settings`.
- **Content and metadata:** `Continue Watching goes back` → `1 year` (365);
  `Use TMDB` on shows `Language` → German (`tmdb_language de`); `Nothing is
  marked Not interested on the TV.`
- A reload of Subtitles and Appearance shows the values kept. Cleanup `PUT`s the
  starting document back.

## Gotchas

- Fields appear and disappear with others (`visibleWhen`): `Try the next stream when one fails` is gone under `Let me choose`, `Countdown` under next-episode off, the pattern fields unless the mode is the pattern one. Change the condition first, or the locator times out.
- A number field commits on blur or Enter (`DraftNumberInput`), and clamps to the schema's `min`/`max` (Countdown 3–15).
- "Empty" for the pattern means no letter or digit, so `(` reads as empty, not as a syntax error; use a lookbehind to show the RE2 refusal.
- Home rows' pins and hero catalogs are in the same document (`layout_settings`); `home-rows.cjs` writes it too. Both journeys restore what they found.
- `Show advanced settings` follows the TV's Essential/Advanced mode (Appearance page) until you flip it; the flip lasts only while the page is open and isn't saved.
- Each colour textbox shares its parent element with its own `Transparent` checkbox: find it from the textbox (`xpath=..`), as every one is named `Transparent`.
- Not driven: the previews beyond being shown (they are pictures), `Only auto-play from` (needs TV addons, see `tv-addons.md`), the ranking editor's Export / Import / `Copy from another profile`, stream badge packs (imported from an address), Content's Not interested list (only a TV adds to it), the conflict notice, another profile picked on the TV page.
