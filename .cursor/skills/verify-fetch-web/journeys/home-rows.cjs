// TV › Home rows: the order, visibility and names of the rows on the TV's Home,
// and which catalog rows are pinned to the top or feed the hero. Renames a
// catalog row, hides one, moves one, pins one and ticks one for the hero, saves,
// checks both documents in the API (home-layout and settings/tv), reloads, then
// Discard and "Reset name". Catalog rows need an addon on the TV: the journey
// installs this stack's own Fetch addon (its manifest on loopback, which the
// admin's profiles may reach) through the API and removes it after.
// Needs a seeded run and `web.cjs RUN_ID signin`. TMDB is not needed.
const NEW_NAME = "Hot films";

module.exports = async ({ page, env, proof, api, step, expect }) => {
  const pid = (await api("GET", "/profiles")).body.profiles.find((p) => p.name === "Default")?.id;
  if (!pid) throw new Error("precondition: no Default profile");
  const layoutPath = `/profiles/${pid}/home-layout`;
  const tvPath = `/profiles/${pid}/settings/tv`;
  // PUTs here need If-Match: "<version>", which api() can't send.
  const put = (p, body, version) => fetch(env.API_URL + p, { method: "PUT", headers: { authorization: `Bearer ${env.API_TOKEN}`, "content-type": "application/json", "if-match": `"${version}"` }, body: JSON.stringify(body) }).then((r) => r.status);
  const layout0 = (await api("GET", layoutPath)).body;
  const tv0 = (await api("GET", tvPath)).body;

  // Precondition: a catalog addon on the TV (adding one in the UI is the Addons section).
  const cfg = (await api("GET", "/addon/config")).body;
  const manifestUrl = `${env.BASE_URL}/addon/u/${pid}/${cfg.stremioProfileKey}/manifest.json`;
  const added = await api("POST", `/profiles/${pid}/addons`, { manifestUrl });
  if (added.status >= 300) throw new Error(`precondition: adding the stack's Fetch addon to the TV: HTTP ${added.status} ${JSON.stringify(added.body)}`);
  const addonId = added.body.addon.id;
  step(`precondition: this stack's Fetch addon installed on Default's TV via API (POST /profiles/<id>/addons, manifest /addon/u/<id>/<key>/manifest.json): ${added.body.addon.name} ${added.body.addon.version}`);

  const rowsList = page.getByRole("list", { name: "Home rows" });
  const rowOf = (title) => rowsList.getByRole("listitem").filter({ has: page.getByRole("switch", { name: `Show ${title} on Home`, exact: true }) });
  const titles = async () => rowsList.getByRole("listitem").evaluateAll((items) => items.map((li) => li.querySelector('[role="switch"][aria-label^="Show "]')?.getAttribute("aria-label").replace(/^Show (.*) on Home$/, "$1")));
  const saveBtn = page.getByRole("button", { name: "Save layout" });
  const catalogKeys = (doc, name) => {
    let found;
    const walk = (o) => { if (!o || typeof o !== "object" || found !== undefined) return; if (name in o) { found = o[name]; return; } Object.values(o).forEach(walk); };
    walk(doc);
    const raw = found && typeof found === "object" && "value" in found ? found.value : found;
    try { return raw ? JSON.parse(raw) : []; } catch { return []; }
  };

  try {
    step("open /tv?section=tv-home: region \"Home rows\", list \"Home rows\"");
    await page.goto("/tv?section=tv-home");
    const region = page.getByRole("region", { name: "Home rows" });
    await expect(rowOf("Trending Movies")).toBeVisible({ timeout: 20000 });
    const start = await titles();
    const shownText = async () => (await region.getByText(/\d+ of \d+ shown\./).innerText()).match(/(\d+) of (\d+) shown/).slice(1).map(Number);
    const [shown0, total] = await shownText();
    step(`${total} rows, ${shown0} shown: ${start.join(" | ")}`);
    await expect(rowOf("Trending Movies")).toContainText("Fetch · Films");
    await expect(saveBtn).toBeDisabled();

    step(`"Rename Trending Movies" → "New name for Trending Movies" = "${NEW_NAME}" + Enter`);
    await rowOf("Trending Movies").getByRole("button", { name: "Rename Trending Movies" }).click();
    const nameBox = page.getByRole("textbox", { name: "New name for Trending Movies" });
    await expect(nameBox).toBeFocused();
    await nameBox.fill(NEW_NAME);
    await nameBox.press("Enter");
    await expect(rowOf(NEW_NAME)).toContainText("Fetch · Films · Was “Trending Movies”");

    step('switch "Show Popular Series on Home" off');
    await rowOf("Popular Series").getByRole("switch", { name: "Show Popular Series on Home" }).uncheck();
    await expect(region).toContainText(`${shown0 - 1} of ${total} shown.`);

    const pm = start.indexOf("Popular Movies");
    step(`"Move Popular Movies up" (from position ${pm + 1})`);
    await rowOf("Popular Movies").getByRole("button", { name: "Move Popular Movies up" }).click();
    const moved = await titles();
    if (moved.indexOf("Popular Movies") !== pm - 1) throw new Error(`move up did not move it: ${moved.join(" | ")}`);

    step(`"Pin Popular Movies to the top" on → "Pinned 1 of 1"; "Use ${NEW_NAME} in the hero" ticked`);
    await rowOf("Popular Movies").getByRole("switch", { name: "Pin Popular Movies to the top" }).check();
    await expect(rowOf("Popular Movies")).toContainText("Pinned 1 of 1");
    await rowOf(NEW_NAME).getByRole("checkbox", { name: `Use ${NEW_NAME} in the hero` }).check();
    await expect(page.getByRole("button", { name: "Discard changes" })).toBeVisible();
    await proof("rows-edited", page);

    step('"Save layout" → "Saved. The TV picks this up within a minute while this profile is open in Fetch."');
    await saveBtn.click();
    await expect(page.getByText("Saved. The TV picks this up within a minute while this profile is open in Fetch.")).toBeVisible({ timeout: 10000 });
    await expect(saveBtn).toBeDisabled();
    let layout = (await api("GET", layoutPath)).body;
    let tv = (await api("GET", tvPath)).body;
    const byTitle = (t) => layout.rows.find((r) => r.title === t);
    const renamed = byTitle(NEW_NAME);
    // Stored as the TV stores them: JSON-array strings under layout_settings.
    const pinnedKeys = catalogKeys(tv.settings, "pinned_home_catalog_keys");
    const heroKeys = catalogKeys(tv.settings, "hero_catalog_keys");
    step(`GET home-layout (version ${layout.version}): "${NEW_NAME}" defaultTitle "${renamed?.defaultTitle}"; Popular Series hidden ${byTitle("Popular Series")?.hidden}; order ${layout.rows.map((r) => r.title).join(" | ")}`);
    step(`GET settings/tv (version ${tv.version}): pinned_home_catalog_keys ${JSON.stringify(pinnedKeys)}, hero_catalog_keys ${JSON.stringify(heroKeys)}`);
    const titlesSaved = layout.rows.map((r) => r.title);
    if (!renamed || renamed.defaultTitle !== "Trending Movies" || !byTitle("Popular Series")?.hidden
      || titlesSaved.indexOf("Popular Movies") !== pm - 1
      || pinnedKeys.length !== 1 || !/fetch-popular-movie/.test(pinnedKeys[0])
      || heroKeys.length !== 1 || !/fetch-trending-movie/.test(heroKeys[0])) throw new Error("saved documents don't match the edits");

    step("reload: name, hidden row, order, pin and hero tick all kept");
    await page.reload();
    await expect(rowOf(NEW_NAME)).toContainText("Was “Trending Movies”", { timeout: 20000 });
    await expect(rowOf("Popular Series").getByRole("switch", { name: "Show Popular Series on Home" })).not.toBeChecked();
    await expect(rowOf("Popular Movies")).toContainText("Pinned 1 of 1");
    await expect(rowOf(NEW_NAME).getByRole("checkbox", { name: `Use ${NEW_NAME} in the hero` })).toBeChecked();
    if ((await titles()).join("|") !== titlesSaved.join("|")) throw new Error("order after reload differs from the saved one");
    await proof("after-reload", page);

    step('"Show Popular Series on Home" on, then "Discard changes": back to hidden, nothing saved');
    await rowOf("Popular Series").getByRole("switch", { name: "Show Popular Series on Home" }).check();
    await page.getByRole("button", { name: "Discard changes" }).click();
    await expect(rowOf("Popular Series").getByRole("switch", { name: "Show Popular Series on Home" })).not.toBeChecked();
    await expect(saveBtn).toBeDisabled();
    if ((await api("GET", layoutPath)).body.version !== layout.version) throw new Error("Discard saved something");

    step(`"Give ${NEW_NAME} back its own name" (Reset name) → "Trending Movies"; Save layout`);
    await rowOf(NEW_NAME).getByRole("button", { name: `Give ${NEW_NAME} back its own name` }).click();
    await expect(rowOf("Trending Movies")).not.toContainText("Was “");
    await saveBtn.click();
    await expect(saveBtn).toBeDisabled({ timeout: 10000 });
    layout = (await api("GET", layoutPath)).body;
    const back = layout.rows.find((r) => r.defaultTitle === "Trending Movies");
    step(`GET home-layout: that row's title "${back?.title}"`);
    if (back?.title !== "Trending Movies") throw new Error("Reset name not saved");
    await proof("name-reset", page);
  } finally {
    const layout = (await api("GET", layoutPath)).body;
    const tv = (await api("GET", tvPath)).body;
    const restore = layout0.rows.filter((r) => r.source !== "addon").map((r) => ({ key: r.key, hidden: r.hidden }));
    step(`cleanup: PUT home-layout back to the ${restore.length} rows it had (without the addon's): HTTP ${await put(layoutPath, { rows: restore }, layout.version)}`);
    step(`cleanup: PUT settings/tv back to ${JSON.stringify(tv0.settings)}: HTTP ${await put(tvPath, { settings: tv0.settings }, tv.version)}`);
    step(`cleanup: DELETE /profiles/<id>/addons/<Fetch>: HTTP ${(await api("DELETE", `/profiles/${pid}/addons/${addonId}`)).status}`);
  }
};
