// Share my setup → Import setup: Default shares a third-party addon, a Home folder
// row and its TV settings as a link; the link's public page; the link opened on
// Import setup and added to a second profile ("Guest"); Guest gets the addon and
// the settings (Home folders go only on the profile open in the browser); then
// "Stop sharing" and the link is refused. Checked against the API.
// Preconditions made through the API: a stand-in addon served by this journey on
// 127.0.0.1 (see tv-addons.cjs), this server's own Fetch addon (to show the
// personal-key warning), a changed TV setting, a folder row, and the Guest profile.
// Needs a seeded run and `web.cjs RUN_ID signin`. TMDB is not needed.
const http = require("http");

const LABEL = "Verify household";
const GUEST = "Guest";
const ADDON = "Verify Addon";

module.exports = async ({ page, ctx, env, proof, api, step, expect }) => {
  const server = http.createServer((req, res) => {
    const ok = req.url === "/manifest.json";
    res.writeHead(ok ? 200 : 404, { "content-type": "application/json", "access-control-allow-origin": "*" });
    res.end(JSON.stringify(ok ? { id: "org.fetchverify.addon", version: "1.0.0", name: ADDON, resources: ["catalog"], types: ["movie"], idPrefixes: ["tt"], catalogs: [{ type: "movie", id: "verify-1", name: "Verify Picks" }] } : {}));
  });
  await new Promise((ok) => server.listen(0, "127.0.0.1", ok));
  const addonUrl = `http://127.0.0.1:${server.address().port}/manifest.json`;
  const putV = (p, body, version) => fetch(env.API_URL + p, { method: "PUT", headers: { authorization: `Bearer ${env.API_TOKEN}`, "content-type": "application/json", "if-match": `"${version}"` }, body: JSON.stringify(body) }).then((r) => r.status);

  const profiles = (await api("GET", "/profiles")).body.profiles;
  if (profiles.length !== 1) throw new Error(`precondition: expected only Default, found ${profiles.map((p) => p.name).join(", ")}`);
  const pid = profiles[0].id;
  const P = (rest) => `/profiles/${pid}/${rest}`;
  if ((await api("GET", P("addons"))).body.addons.length) throw new Error("precondition: Default's TV already has addons");
  const tv0 = (await api("GET", P("settings/tv"))).body;
  const col0 = (await api("GET", P("collections"))).body;
  let guestId = null;
  let shared = false;

  // Preconditions.
  const own = `${env.BASE_URL}/addon/u/${pid}/${(await api("GET", "/addon/config")).body.stremioProfileKey}/manifest.json`;
  for (const url of [addonUrl, own]) {
    const r = await api("POST", P("addons"), { manifestUrl: url });
    if (r.status >= 300) throw new Error(`precondition addon: HTTP ${r.status} ${JSON.stringify(r.body)}`);
  }
  const settings = { version: 1, features: { player_settings: { seek_forward_seconds: { type: "int", value: 60 } } } };
  const st = await putV(P("settings/tv"), { settings }, tv0.version);
  const row = { id: "verify-share-row", title: "Studios to share", folders: [{ id: "verify-share-folder", title: "Netflix shows", sources: [{ provider: "tmdb", tmdbSourceType: "NETWORK", tmdbId: 213, title: "Netflix", mediaType: "TV", sortBy: "popularity.desc", filters: {} }] }] };
  const cs = await putV(P("collections"), { collections: [row] }, col0.version);
  const guest = await api("POST", "/profiles", { name: GUEST });
  guestId = guest.body.profile?.id;
  if (st !== 200 || cs !== 200 || !guestId) throw new Error(`precondition: settings ${st}, collections ${cs}, guest ${guest.status}`);
  step(`precondition (API): Default's TV has "${ADDON}" (stand-in, ${addonUrl.replace(/\/manifest.json$/, "")}) and "Fetch" (this server's); TV setting Skip forward 60 s; folder row "${row.title}"; profile "${GUEST}"`);

  try {
    // 1. Make the link.
    step('open /share-setup: "Your open links" says "No links are open."; "Share the setup of" = Default');
    await page.goto("/share-setup");
    await expect(page.getByText("No links are open.")).toBeVisible({ timeout: 15000 });
    await page.getByLabel("Share the setup of").selectOption({ label: "Default" });
    const form = page.locator("form").filter({ has: page.getByRole("button", { name: "Make link" }) });
    const addonBox = (name) => form.getByRole("checkbox", { name: new RegExp(`^${name}`) });
    await expect(addonBox(ADDON)).toBeVisible({ timeout: 15000 });
    await expect(form).toContainText("Has your personal key. Whoever you send the link to would use your account.");
    step('"Fetch" carries the warning "Has your personal key. Whoever you send the link to would use your account."');

    step('untick everything → "Make link" refused');
    for (const box of await form.getByRole("checkbox").all()) if (await box.isChecked()) await box.uncheck();
    await form.getByRole("button", { name: "Make link" }).click();
    await expect(form.getByRole("alert")).toHaveText(/Pick at least one addon or Home folder row, or share your TV settings\./);

    step(`tick "${ADDON}", the folder row "Studios to share, 1 folder" and "Include my TV settings"; "Shared as" = "${LABEL}" → "Make link"`);
    await addonBox(ADDON).check();
    await form.getByRole("checkbox", { name: "Studios to share, 1 folder" }).check();
    await form.getByRole("checkbox", { name: /^Include my TV settings/ }).check();
    await form.getByRole("textbox", { name: /^Shared as/ }).fill(LABEL);
    await expect(form).toContainText(`They see “${LABEL} shared their Fetch setup with you”.`);
    await form.getByRole("button", { name: "Make link" }).click();
    const ready = page.getByRole("status").filter({ hasText: "Your link is ready" });
    await expect(ready).toBeVisible({ timeout: 15000 });
    shared = true;
    const link = await ready.getByRole("textbox", { name: "Link to your setup" }).inputValue();
    const openRow = page.getByRole("list", { name: "Open links" }).getByRole("listitem").filter({ hasText: LABEL });
    await expect(openRow).toContainText("1 addon · 1 folder row · TV settings included · Until");
    step(`"Your link is ready" (link masked in proof); "Your open links": "${(await openRow.innerText()).replace(/\s+/g, " ").split("Copy")[0].trim()}"`);
    await page.evaluate(() => {
      document.querySelectorAll("input").forEach((el) => { if (/shared\/setup|[A-Z0-9]{4}-[A-Z0-9]{4}/.test(el.value)) el.value = "[masked]"; });
      document.querySelectorAll(".font-mono").forEach((el) => { el.textContent = "[masked]"; });
    });
    await proof("link-made", page);

    // 2. The link's public page.
    step("the link, opened signed out: its public page");
    const anon = await ctx.browser().newContext({ viewport: { width: 1280, height: 860 } });
    const pub = await anon.newPage();
    await pub.goto(link.replace(/^https?:\/\/[^/]+/, env.BASE_URL));
    await expect(pub.getByText(LABEL).first()).toBeVisible({ timeout: 15000 });
    step(`public page: "${(await pub.locator("h1").first().innerText()).trim()}"`);
    await anon.close();

    // 3. Import it into Guest.
    step('/import-setup: "Link or code" = the link → "Open" → "Verify household\'s setup", "Shared on this website"');
    await page.goto("/import-setup");
    await page.getByRole("textbox", { name: "Link or code" }).fill(link);
    await page.getByRole("button", { name: "Open" }).click();
    await expect(page.getByText(`${LABEL}'s setup`)).toBeVisible({ timeout: 15000 });
    await expect(page.getByText(/Shared on this website · the link works until/)).toBeVisible();
    step(`"Add to" = ${GUEST}: the folder row can't go there from here ("Home folders go on the profile open on this website…")`);
    await page.getByLabel("Add to").selectOption({ label: GUEST });
    await expect(page.getByText(`Home folders go on the profile open on this website. To add these to ${GUEST}, switch to ${GUEST} first.`)).toBeVisible();
    const useTv = page.getByRole("checkbox", { name: /^Use their TV settings/ });
    await expect(useTv).not.toBeChecked();
    await useTv.check();
    await expect(page.getByText(`This replaces ${GUEST}'s TV settings: theme, subtitles, playback.`)).toBeVisible();
    step(`"Use their TV settings" starts off; ticked ("This replaces ${GUEST}'s TV settings…")`);
    await page.getByRole("textbox", { name: "Link or code" }).fill("[masked]");
    await proof("import-review", page);
    await page.getByRole("button", { name: "Add", exact: true }).click();
    const done = page.getByText(/^Added .* to Guest\./);
    await expect(done).toBeVisible({ timeout: 20000 });
    step(`"Add" → "${(await done.innerText()).trim()}"`);
    const gAddons = (await api("GET", `/profiles/${guestId}/addons`)).body.addons.map((a) => a.name);
    const gTv = (await api("GET", `/profiles/${guestId}/settings/tv`)).body.settings;
    const gSeek = gTv?.features?.player_settings?.seek_forward_seconds?.value;
    step(`GET ${GUEST}: addons ${JSON.stringify(gAddons)}, settings/tv seek_forward_seconds ${gSeek}`);
    if (gAddons.join() !== ADDON || gSeek !== 60) throw new Error(`${GUEST} didn't get the addon and settings`);
    await proof("imported", page);

    // 4. Stop sharing.
    step('/share-setup: "Stop sharing" → "Stop sharing Verify household?" → "Stop sharing" → "No links are open."; the link now refused on Import setup');
    await page.goto("/share-setup");
    const item = page.getByRole("list", { name: "Open links" }).getByRole("listitem").filter({ hasText: LABEL });
    await item.getByRole("button", { name: "Stop sharing" }).click();
    const confirm = page.getByRole("alertdialog", { name: `Stop sharing ${LABEL}?` });
    await expect(confirm).toContainText("The link stops working at once. Anyone who already added your setup keeps what they added.");
    await confirm.getByRole("button", { name: "Stop sharing" }).click();
    await expect(page.getByText("No links are open.")).toBeVisible({ timeout: 10000 });
    shared = false;
    await page.goto("/import-setup");
    await page.getByRole("textbox", { name: "Link or code" }).fill(link);
    await page.getByRole("button", { name: "Open" }).click();
    const refused = page.getByRole("alert").filter({ hasText: /.+/ });
    await expect(refused).toBeVisible({ timeout: 15000 });
    step(`refused: "${(await refused.innerText()).trim()}"`);
    if ((await api("GET", `/profiles/${guestId}/addons`)).body.addons.length !== 1) throw new Error("stopping the link took the addon back");
    step(`${GUEST} keeps "${ADDON}"`);
  } finally {
    if (shared) {
      await page.goto("/share-setup").catch(() => {});
      const stops = page.getByRole("list", { name: "Open links" }).getByRole("button", { name: "Stop sharing" });
      await stops.first().waitFor({ timeout: 15000 }).catch(() => {});
      for (let n = await stops.count(); n > 0; n--) {
        await stops.first().click();
        await page.getByRole("alertdialog").getByRole("button", { name: "Stop sharing" }).click();
        await expect(stops).toHaveCount(n - 1, { timeout: 10000 });
      }
      step("cleanup: stopped the open link on /share-setup");
    }
    if (guestId) step(`cleanup: DELETE profile ${GUEST}: HTTP ${(await api("DELETE", `/profiles/${guestId}`)).status}`);
    for (const a of (await api("GET", P("addons"))).body.addons ?? []) await api("DELETE", P(`addons/${a.id}`));
    const tv = (await api("GET", P("settings/tv"))).body;
    const col = (await api("GET", P("collections"))).body;
    step(`cleanup: Default's addons removed; settings/tv ${await putV(P("settings/tv"), { settings: tv0.settings }, tv.version)}; collections ${await putV(P("collections"), { collections: col0.collections ?? [] }, col.version)}`);
    await new Promise((ok) => server.close(ok));
  }
};
