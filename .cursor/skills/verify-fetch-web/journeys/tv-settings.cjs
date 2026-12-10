// TV › Playback (one of the TV settings pages, all drawn by TvSettingsForm from
// the shared schema in packages/shared/src/tv-settings.ts): a switch, a number,
// a choice, a multi-pick, a per-field reset, the auto-play pattern check that
// blocks saving, Save, reload, the advanced toggle, and "Reset this page to
// defaults". Checked against GET /profiles/<id>/settings/tv.
// Needs a seeded run and `web.cjs RUN_ID signin`. TMDB is not needed.
const P = "player_settings";

module.exports = async ({ page, env, proof, api, step, expect }) => {
  const pid = (await api("GET", "/profiles")).body.profiles.find((p) => p.name === "Default")?.id;
  const tvPath = `/profiles/${pid}/settings/tv`;
  const tv0 = (await api("GET", tvPath)).body;
  const read = (doc, key) => doc.settings?.features?.[P]?.[key]?.value;
  const region = page.getByRole("region", { name: "Playback" });
  // Field names carry "TV only" and the help text after the label: match the start.
  const field = (role, label) => region.getByRole(role, { name: new RegExp(`^${label.replace(/[()?"]/g, "\\$&")}`) });
  const saveBtn = region.getByRole("button", { name: "Save settings" });
  const savedLine = page.getByText("Saved. The TV picks this up within a minute while this profile is open in Fetch.");

  try {
    step("open /tv?section=tv-settings: region \"Playback\", the TV's defaults");
    await page.goto("/tv?section=tv-settings");
    await expect(field("combobox", "When you pick a title")).toHaveValue("BEST_MATCH", { timeout: 15000 });
    if (tv0.version === 0) await expect(region).toContainText("Nothing has been synced from a TV yet, so these show the TV's defaults.");
    await expect(saveBtn).toBeDisabled();

    // 1. Advanced settings (a view choice, not saved).
    const adv = region.getByRole("switch", { name: /^Show advanced settings/ });
    step(`"Show advanced settings" off: "${(await region.getByText(/more settings? the TV shows in Advanced mode\./).innerText()).trim()}" → on`);
    await adv.check();
    await expect(region.getByText("Every setting on this page is showing.")).toBeVisible();
    await expect(saveBtn).toBeDisabled();

    // 2. One field of each kind.
    step('"Try the next stream when one fails" off; "Countdown" 8 → 12; "Skip forward" 30 s → 60 s; "Skip automatically" › "Recap" ticked');
    await field("switch", "Try the next stream when one fails").uncheck();
    const countdown = field("spinbutton", "Countdown");
    await countdown.fill("12");
    await countdown.press("Tab");
    await field("combobox", "Skip forward").selectOption({ label: "60 s" });
    await region.getByRole("group", { name: "Skip automatically" }).getByRole("checkbox", { name: "Recap" }).check();
    await expect(region.getByText("Changed from the TV's default")).toHaveCount(4);

    step('"Hide controls after" 4 s → 8 s, then its "Reset Hide controls after to default" → 4 s again');
    await field("combobox", "Hide controls after").selectOption({ label: "8 s" });
    await region.getByRole("button", { name: /^Reset Hide controls after/ }).click();
    await expect(field("combobox", "Hide controls after")).toHaveValue("4");
    await expect(region.getByText("Changed from the TV's default")).toHaveCount(4);

    // 3. The auto-play pattern blocks saving until the TV could run it.
    step('"When you pick a title" → "Play the first stream matching a pattern"; "Pattern (regular expression)" empty, then a lookbehind → refused');
    await field("combobox", "When you pick a title").selectOption({ label: "Play the first stream matching a pattern" });
    const pattern = field("textbox", "Pattern (regular expression)");
    const issue = region.getByRole("alert").filter({ hasText: /.+/ }).first();
    await expect(issue).toHaveText(/Add a pattern: with none, nothing auto-plays\./);
    step('empty pattern: "Add a pattern: with none, nothing auto-plays."');
    await pattern.fill("(?<=WEB)2160p");
    await expect(pattern).toHaveAttribute("aria-invalid", "true");
    await expect(issue).toHaveText(/^The TV can't run this pattern, so nothing would auto-play\. It matches with RE2: no lookbehind/);
    await expect(region.getByText("Fix the auto-play pattern first: it doesn't meet the website's rules for patterns.")).toBeVisible();
    step(`"(?<=WEB)2160p" (a lookbehind): "${(await issue.innerText()).trim()}"; "Save settings" disabled with "Fix the auto-play pattern first: …"`);
    await expect(saveBtn).toBeDisabled();
    await proof("pattern-refused", page);

    step('"Pattern" = "2160p|4k" → "The TV can run this."; tester: two release names → "1 of 2 would auto-play"');
    await pattern.fill("2160p|4k");
    await expect(pattern).toHaveAttribute("aria-invalid", "false");
    await expect(region).toContainText("The TV can run this. Matching ignores case, as on the TV.");
    await region.getByRole("textbox", { name: "Try it on release names, one per line" }).fill("Movie.2024.2160p.WEB-DL.mkv\nMovie.2024.1080p.WEB-DL.mkv");
    await expect(region).toContainText("1 of 2 would auto-play; the TV plays the first in its list.");
    await expect(saveBtn).toBeEnabled();

    // 4. Save, check the document, reload.
    step('"Save settings" → "Saved. The TV picks this up …"');
    await saveBtn.click();
    await expect(savedLine).toBeVisible({ timeout: 10000 });
    const tv = (await api("GET", tvPath)).body;
    const got = Object.fromEntries(["stream_auto_play_mode", "stream_auto_play_regex", "stream_auto_play_next_source_on_failure", "auto_play_countdown_seconds", "seek_forward_seconds", "auto_skip_segment_types", "seek_overlay_hide_seconds"].map((k) => [k, read(tv, k)]));
    step(`GET settings/tv (version ${tv.version}) ${P}: ${JSON.stringify(got)}`);
    if (got.stream_auto_play_mode !== "REGEX_MATCH" || got.stream_auto_play_regex !== "2160p|4k" || got.stream_auto_play_next_source_on_failure !== false
      || got.auto_play_countdown_seconds !== 12 || got.seek_forward_seconds !== 60 || JSON.stringify(got.auto_skip_segment_types) !== '["recap"]') throw new Error("saved settings don't match the edits");
    await proof("saved", page);

    step("reload: every value kept; the \"Nothing has been synced\" note gone");
    await page.reload();
    await expect(field("combobox", "When you pick a title")).toHaveValue("REGEX_MATCH", { timeout: 15000 });
    await expect(field("textbox", "Pattern (regular expression)")).toHaveValue("2160p|4k");
    await expect(field("spinbutton", "Countdown")).toHaveValue("12");
    await expect(field("combobox", "Skip forward")).toHaveValue("60");
    await expect(region.getByRole("checkbox", { name: "Recap" })).toBeChecked();
    await expect(region).not.toContainText("Nothing has been synced from a TV yet");

    // 5. Discard, then reset the page.
    step('"Skip forward" → 90 s, then "Discard changes" → 60 s again');
    await field("combobox", "Skip forward").selectOption({ label: "90 s" });
    await region.getByRole("button", { name: "Discard changes" }).click();
    await expect(field("combobox", "Skip forward")).toHaveValue("60");
    await expect(saveBtn).toBeDisabled();

    step('"Reset this page to defaults" → alertdialog "Reset this page to defaults?" → "Reset to defaults" → "Save settings"');
    await region.getByRole("button", { name: "Reset this page to defaults" }).click();
    const confirm = page.getByRole("alertdialog", { name: "Reset this page to defaults?" });
    await expect(confirm).toContainText("Nothing is saved until you press Save settings.");
    await confirm.getByRole("button", { name: "Reset to defaults" }).click();
    await expect(field("combobox", "When you pick a title")).toHaveValue("BEST_MATCH");
    await expect(region.getByText("Changed from the TV's default")).toHaveCount(0);
    await saveBtn.click();
    await expect(savedLine).toBeVisible({ timeout: 10000 });
    const reset = (await api("GET", tvPath)).body;
    const left = ["stream_auto_play_mode", "stream_auto_play_regex", "auto_play_countdown_seconds", "seek_forward_seconds", "auto_skip_segment_types"].map((k) => `${k}=${JSON.stringify(read(reset, k))}`);
    step(`GET settings/tv (version ${reset.version}): ${left.join(", ")}`);
    const notDefault = ["stream_auto_play_mode", "auto_play_countdown_seconds", "seek_forward_seconds"].filter((k) => ![undefined, { stream_auto_play_mode: "BEST_MATCH", auto_play_countdown_seconds: 8, seek_forward_seconds: 30 }[k]].includes(read(reset, k)));
    if (notDefault.length) throw new Error(`not back to defaults: ${notDefault.join(", ")}`);
    await proof("reset-to-defaults", page);
  } finally {
    const now = (await api("GET", tvPath)).body;
    const res = await fetch(env.API_URL + tvPath, { method: "PUT", headers: { authorization: `Bearer ${env.API_TOKEN}`, "content-type": "application/json", "if-match": `"${now.version}"` }, body: JSON.stringify({ settings: tv0.settings }) });
    step(`cleanup: PUT settings/tv back to what it was: HTTP ${res.status}`);
  }
};
