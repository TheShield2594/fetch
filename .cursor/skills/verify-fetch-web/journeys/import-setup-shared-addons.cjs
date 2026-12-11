// Import setup into a profile that uses the primary profile's addons. Settings ›
// Profiles › "Edit Guest" › "Use the primary profile's addons" on (the TV then
// shows Guest the primary profile's addons, not its own). Another profile,
// "Friend", shares its addon and TV settings; on Import setup with "Add to" Guest
// the addons are said to go on Default's ("These go on Default's addons, which
// Guest uses.") and do: the addon lands on Default, the settings on Guest.
// Preconditions made through the API: profiles "Friend" and "Guest", Friend's
// stand-in addon (served by this journey on 127.0.0.1, see tv-addons.cjs) and
// Skip forward 20 s. Needs a seeded run and `web.cjs RUN_ID signin`.
const http = require("http");

const LABEL = "Verify from Friend";
const ADDON = "Verify Addon";

module.exports = async ({ page, env, proof, api, step, expect }) => {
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
  if ((await api("GET", `/profiles/${pid}/addons`)).body.addons.length) throw new Error("precondition: Default's TV already has addons");
  const made = [];
  let shared = false;

  const friend = (await api("POST", "/profiles", { name: "Friend" })).body.profile;
  const guest = (await api("POST", "/profiles", { name: "Guest" })).body.profile;
  if (friend?.id) made.push(friend.id);
  if (guest?.id) made.push(guest.id);
  const fa = await api("POST", `/profiles/${friend?.id}/addons`, { manifestUrl: addonUrl });
  const ftv = (await api("GET", `/profiles/${friend?.id}/settings/tv`)).body;
  const fs = await putV(`/profiles/${friend?.id}/settings/tv`, { settings: { version: 1, features: { player_settings: { seek_forward_seconds: { type: "int", value: 20 } } } } }, ftv.version);
  if (!friend?.id || !guest?.id || fa.status >= 300 || fs !== 200) throw new Error(`precondition: friend ${!!friend}, guest ${!!guest}, addon ${fa.status}, settings ${fs}`);
  step(`precondition (API): profiles "Friend" (its own "${ADDON}", stand-in on 127.0.0.1; Skip forward 20 s) and "Guest"; Default has no addons`);

  try {
    // 1. Guest uses the primary profile's addons, set in its profile sheet.
    step('Settings › Profiles › "Edit Guest" › TV addons: "Use the primary profile\'s addons" on → "Save changes"');
    await page.goto("/settings?section=profile");
    await page.getByRole("region", { name: "Profiles" }).getByRole("button", { name: "Edit Guest" }).click();
    const sheet = page.getByRole("dialog", { name: "Edit Guest" });
    const sw = sheet.getByRole("switch", { name: /^Use the primary profile's addons/ });
    await expect(sw).not.toBeChecked();
    await sw.check();
    await sheet.getByRole("button", { name: "Save changes" }).click();
    await expect.poll(async () => (await api("GET", "/profiles")).body.profiles.find((p) => p.id === guest.id)?.usesPrimaryAddons, { timeout: 10000 }).toBe(true);
    step("API /profiles: Guest usesPrimaryAddons = true");
    await page.keyboard.press("Escape");

    // 2. Friend shares.
    step(`/share-setup: "Share the setup of" = Friend; tick "${ADDON}" and "Include my TV settings"; Shared as "${LABEL}" → "Make link"`);
    await page.goto("/share-setup");
    await expect(page.getByText("No links are open.")).toBeVisible({ timeout: 15000 });
    await page.getByLabel("Share the setup of").selectOption({ label: "Friend" });
    const form = page.locator("form").filter({ has: page.getByRole("button", { name: "Make link" }) });
    await form.getByRole("checkbox", { name: new RegExp(`^${ADDON}`) }).check();
    await form.getByRole("checkbox", { name: /^Include my TV settings/ }).check();
    await form.getByRole("textbox", { name: /^Shared as/ }).fill(LABEL);
    await form.getByRole("button", { name: "Make link" }).click();
    const ready = page.getByRole("status").filter({ hasText: "Your link is ready" });
    await expect(ready).toBeVisible({ timeout: 15000 });
    shared = true;
    const link = await ready.getByRole("textbox", { name: "Link to your setup" }).inputValue();

    // 3. Import into Guest.
    step('/import-setup: open the link; "Add to" Guest → "These go on Default\'s addons, which Guest uses."; "Use their TV settings" → "Add"');
    await page.goto("/import-setup");
    await page.getByRole("textbox", { name: "Link or code" }).fill(link);
    await page.getByRole("button", { name: "Open" }).click();
    await expect(page.getByText(`${LABEL}'s setup`)).toBeVisible({ timeout: 15000 });
    await page.getByLabel("Add to").selectOption({ label: "Guest" });
    await expect(page.getByText("These go on Default's addons, which Guest uses.")).toBeVisible();
    const box = page.getByRole("group", { name: "Addons" }).getByRole("checkbox");
    if (!(await box.isChecked())) await box.check();
    await page.getByRole("checkbox", { name: /^Use their TV settings/ }).check();
    await page.getByRole("textbox", { name: "Link or code" }).fill("[masked]");
    await proof("shared-addons-review", page);
    await page.getByRole("button", { name: "Add", exact: true }).click();
    const done = page.getByText(/^Added .* to Default, which Guest uses/);
    await expect(done).toBeVisible({ timeout: 20000 });
    step(`"Add" → "${(await done.innerText()).trim()}"`);
    const dAddons = (await api("GET", `/profiles/${pid}/addons`)).body.addons.map((a) => a.name);
    const gOwn = await api("GET", `/profiles/${guest.id}/addons`);
    const gSeek = (await api("GET", `/profiles/${guest.id}/settings/tv`)).body.settings?.features?.player_settings?.seek_forward_seconds?.value;
    step(`API: Default's addons ${JSON.stringify(dAddons)}; GET Guest's addons HTTP ${gOwn.status} ${JSON.stringify(gOwn.body.addons?.map((a) => a.name) ?? gOwn.body)}; Guest's seek_forward_seconds ${gSeek}`);
    if (dAddons.join() !== ADDON || gSeek !== 20 || gOwn.body.addons?.length !== 0) throw new Error("the addon should be on Default (not Guest's own list) and the settings on Guest");
    await proof("shared-addons-imported", page);
  } finally {
    if (shared) {
      await page.goto("/share-setup");
      const stops = page.getByRole("list", { name: "Open links" }).getByRole("button", { name: "Stop sharing" });
      await stops.first().waitFor({ timeout: 15000 }).catch(() => {});
      for (let n = await stops.count(); n > 0; n--) {
        await stops.first().click();
        await page.getByRole("alertdialog").getByRole("button", { name: "Stop sharing" }).click();
        await expect(stops).toHaveCount(n - 1, { timeout: 10000 });
      }
      step("cleanup: stopped the open link on /share-setup");
    }
    for (const id of made) step(`cleanup: DELETE profile ${id === friend?.id ? "Friend" : "Guest"}: HTTP ${(await api("DELETE", `/profiles/${id}`)).status}`);
    for (const a of (await api("GET", `/profiles/${pid}/addons`)).body.addons ?? []) await api("DELETE", `/profiles/${pid}/addons/${a.id}`);
    step("cleanup: Default's addons removed");
    await new Promise((ok) => server.close(ok));
  }
};
