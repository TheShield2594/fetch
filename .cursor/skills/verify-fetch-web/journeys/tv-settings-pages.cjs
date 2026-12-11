// TV › the five TV settings pages besides Playback (tv-settings.cjs): Appearance,
// Layout, Subtitles, Streams, Content and metadata. Same form, so per page: the
// kinds of field Playback doesn't have (palette, colour, text, the Streams
// ranking editor), fields that appear only when another is set (visibleWhen),
// the page's preview where it has one, Save, and the stored keys checked against
// GET /profiles/<id>/settings/tv. Then a reload shows them kept. Settings mode
// "Advanced" (Appearance) is checked to open the other pages with advanced
// settings showing. Cleanup restores the document as it was.
// Needs a seeded run and `web.cjs RUN_ID signin`. TMDB is not needed.

// "#RRGGBB" → the ARGB integer the TV stores, as a signed 32-bit int.
const argb = (hex) => (0xff000000 | parseInt(hex.slice(1), 16)) | 0;

module.exports = async ({ page, proof, api, step, expect, env, tidy, must }) => {
  const pid = (await api("GET", "/profiles")).body.profiles.find((p) => p.name === "Default")?.id;
  const tvPath = `/profiles/${pid}/settings/tv`;
  const tv0 = (await must("GET", tvPath)).body;
  // A key's value in whichever feature holds it.
  const val = (doc, key) => {
    for (const f of Object.values(doc.settings?.features ?? {})) if (f && typeof f === "object" && key in f) return f[key]?.value;
    return undefined;
  };
  const savedLine = page.getByText("Saved. The TV picks this up within a minute while this profile is open in Fetch.");

  const open = async (section, title) => {
    await page.goto(`/tv?section=${section}`);
    const region = page.getByRole("region", { name: title, exact: true });
    await expect(region.getByRole("heading", { level: 1, name: title })).toBeVisible({ timeout: 15000 });
    await expect(region.getByRole("button", { name: "Save settings" })).toBeDisabled();
    await proof(`${section}-before`, page);
    return region;
  };
  const field = (region, role, label) => region.getByRole(role, { name: new RegExp(`^${label.replace(/[()?"+.]/g, "\\$&")}`) });
  const save = async (region, name) => {
    await region.getByRole("button", { name: "Save settings" }).click();
    await expect(savedLine).toBeVisible({ timeout: 10000 });
    await proof(name, page);
    return (await api("GET", tvPath)).body;
  };
  const check = (doc, want, label) => {
    const got = Object.fromEntries(Object.keys(want).map((k) => [k, val(doc, k)]));
    step(`API ${label}: ${JSON.stringify(got)}`);
    for (const [k, v] of Object.entries(want)) if (JSON.stringify(got[k]) !== JSON.stringify(v)) throw new Error(`${k}: expected ${JSON.stringify(v)}, got ${JSON.stringify(got[k])}`);
  };

  try {
    // 1. Appearance: select, palette (only with Custom), toggle that reveals another, settings mode.
    step('/tv?section=tv-appearance: "Theme" Fetch → Custom, which shows "Custom colours" (three colour pickers)');
    let r = await open("tv-appearance", "Appearance");
    await expect(r.getByLabel("Custom colours: colour 1")).toHaveCount(0);
    await field(r, "combobox", "Theme").selectOption({ label: "Custom" });
    await r.getByLabel("Custom colours: colour 1").fill("#2255ff");
    await r.getByLabel("Custom colours: colour 3").fill("#22cc88");
    step('"Custom colours" 1 = #2255ff, 3 = #22cc88; "App font" → Inter (the preview reads "Font: Inter (shown in a similar font)."); "AMOLED mode" on, which shows "Pure black surfaces" → on; "Settings shown on the TV" → Advanced');
    await field(r, "combobox", "App font").selectOption({ label: "Inter" });
    await expect(r.getByRole("region", { name: "Preview" })).toContainText("Font: Inter (shown in a similar font).");
    await expect(field(r, "switch", "Pure black surfaces")).toHaveCount(0);
    await field(r, "switch", "AMOLED mode").check();
    await field(r, "switch", "Pure black surfaces").check();
    await field(r, "combobox", "Settings shown on the TV").selectOption({ label: "Advanced" });
    let doc = await save(r, "appearance-saved");
    check(doc, { selected_theme: "CUSTOM", custom_theme_colors: "#2255FF,#EC70A9,#22CC88", selected_font: "INTER", amoled_mode: true, amoled_surfaces_mode: true, mode: "ADVANCED" }, "Appearance");

    // 2. Layout: advanced settings now showing; toggle hiding another; select; text.
    step('/tv?section=tv-layout: opens with "Every setting on this page is showing." (Advanced mode)');
    r = await open("tv-layout", "Layout");
    await expect(r.getByText("Every setting on this page is showing.")).toBeVisible();
    step('"Show the hero" off hides "Full-screen hero backdrop"; "Card size" → Compact; "Custom poster URL pattern" = https://posters.example/{imdb_id}.jpg');
    await field(r, "switch", "Show the hero").uncheck();
    await expect(field(r, "switch", "Full-screen hero backdrop")).toHaveCount(0);
    await field(r, "combobox", "Card size").selectOption({ label: "Compact" });
    await field(r, "textbox", "Custom poster URL pattern").fill("https://posters.example/{imdb_id}.jpg");
    await expect(r.getByRole("region", { name: "Preview" })).toBeVisible();
    doc = await save(r, "layout-saved");
    // "Card size" is stored as the card's dimensions: Compact is 104 × 156 dp.
    check(doc, { hero_section_enabled: false, poster_card_width_dp: 104, poster_card_height_dp: 156, custom_poster_url_pattern: "https://posters.example/{imdb_id}.jpg" }, "Layout");

    // 3. Subtitles: number, colour textboxes, "Transparent", a toggle revealing an HDR colour.
    step('/tv?section=tv-subtitles: "Size (%)" 100 → 130; "Text colour" #ffffff → #ffcc00; "Background colour": untick "Transparent", #202020; "A separate style for HDR video" on → "HDR text colour" #bbbbbb');
    r = await open("tv-subtitles", "Subtitles");
    const size = field(r, "spinbutton", "Size (%)");
    await size.fill("130");
    await size.press("Tab");
    const text = r.getByRole("textbox", { name: "Text colour", exact: true });
    await text.fill("#ffcc00");
    await text.press("Tab");
    // Each colour textbox shares its parent with its own "Transparent" box.
    const bg = r.getByRole("textbox", { name: "Background colour", exact: true });
    const bgTransparent = bg.locator("xpath=..").getByRole("checkbox", { name: "Transparent" });
    await expect(bgTransparent).toBeChecked();
    await bgTransparent.uncheck();
    await bg.fill("#202020");
    await bg.press("Tab");
    await expect(r.getByRole("textbox", { name: "HDR text colour", exact: true })).toHaveCount(0);
    await field(r, "switch", "A separate style for HDR video").check();
    const hdr = r.getByRole("textbox", { name: "HDR text colour", exact: true });
    await hdr.fill("#bbbbbb");
    await hdr.press("Tab");
    await expect(r.getByRole("region", { name: "Preview" })).toBeVisible();
    doc = await save(r, "subtitles-saved");
    check(doc, { subtitle_size: 130, subtitle_text_color: argb("#ffcc00"), subtitle_background_color: argb("#202020"), subtitle_hdr_style_enabled: true, subtitle_hdr_text_color: argb("#bbbbbb") }, "Subtitles");

    // 4. Streams: a badge setting (form) and the ranking editor (its own JSON key).
    step('/tv?section=tv-streams: "Badges" → Above the release name; ranking: "Add HEVC to Video codecs, most wanted first", "Words to prefer" = REMUX, "Must have one of these audio languages" › English');
    r = await open("tv-streams", "Streams");
    await field(r, "combobox", "Badges").selectOption({ label: "Above the release name" });
    const ranking = r.getByRole("region", { name: "Best match ranking" });
    await ranking.getByRole("button", { name: "Add HEVC to Video codecs, most wanted first" }).click();
    await ranking.getByRole("textbox", { name: "Words to prefer" }).fill("REMUX");
    await ranking.getByRole("group", { name: "Must have one of these audio languages" }).getByRole("checkbox", { name: "English" }).check();
    await expect(ranking.getByRole("button", { name: "Reset to defaults" })).toBeEnabled();
    doc = await save(r, "streams-saved");
    check(doc, { stream_badge_placement: "TOP" }, "Streams badges");
    const rules = JSON.parse(val(doc, "stream_ranking_rules") ?? "{}");
    step(`API stream_ranking_rules (a JSON string under player_settings): ${JSON.stringify(rules)}`);
    if (JSON.stringify([rules.preferredCodecs, rules.preferredKeywords, rules.requiredLanguages]) !== JSON.stringify([["HEVC"], ["REMUX"], ["ENGLISH"]])) throw new Error("stream_ranking_rules isn't what was picked");

    // 5. Content and metadata: choice, toggle revealing a select.
    step('/tv?section=tv-content: "Continue Watching goes back" 60 days → 1 year; "Use TMDB" on shows "Language" → Deutsch/German');
    r = await open("tv-content", "Content and metadata");
    await field(r, "combobox", "Continue Watching goes back").selectOption({ label: "1 year" });
    await expect(field(r, "combobox", "Language")).toHaveCount(0);
    await field(r, "switch", "Use TMDB").check();
    const lang = field(r, "combobox", "Language");
    const de = (await lang.locator("option").allInnerTexts()).find((o) => /^(Deutsch|German)/.test(o));
    await lang.selectOption({ label: de });
    await expect(r.getByText("Nothing is marked Not interested on the TV.")).toBeVisible();
    doc = await save(r, "content-saved");
    check(doc, { continue_watching_days_cap: 365, tmdb_enabled: true, tmdb_language: "de" }, "Content");

    // 6. Reload: kept.
    step('reload Subtitles and Appearance: the saved values are back ("Size (%)" 130, "Text colour" #ffcc00; Theme Custom, colour 1 #2255ff)');
    r = await open("tv-subtitles", "Subtitles");
    await expect(field(r, "spinbutton", "Size (%)")).toHaveValue("130");
    await expect(r.getByRole("textbox", { name: "Text colour", exact: true })).toHaveValue(/#ffcc00/i);
    r = await open("tv-appearance", "Appearance");
    await expect(field(r, "combobox", "Theme")).toHaveValue("CUSTOM");
    await expect(r.getByLabel("Custom colours: colour 1")).toHaveValue("#2255ff");
    await proof("reloaded", page);
  } finally {
    await tidy("PUT settings/tv back to how it was", async () => {
      const cur = await api("GET", tvPath);
      if (cur.status !== 200) throw new Error(`GET settings/tv → HTTP ${cur.status}`);
      const res = await fetch(env.API_URL + tvPath, { method: "PUT", headers: { authorization: `Bearer ${env.API_TOKEN}`, "content-type": "application/json", "if-match": `"${cur.body.version}"` }, body: JSON.stringify({ settings: tv0.settings }) });
      if (!res.ok) throw new Error(`PUT → HTTP ${res.status}`);
      return `HTTP ${res.status}`;
    });
  }
};
