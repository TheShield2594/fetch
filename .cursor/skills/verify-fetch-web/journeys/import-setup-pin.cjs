// Import setup into a profile with a PIN. Default shares a stand-in addon, a Home
// folder row and its TV settings (Share my setup, where the PIN profile can't be
// picked as the one to share); on Import setup the PIN profile is offered but
// locked ("Locked (has a PIN)", disabled, with the hint to open it first); after
// switching to it with its PIN (wrong PIN first) it can be chosen, and as the
// open profile it takes the folder row too. Checked over the API with the
// profile's own token (its PIN keeps the plain API token out).
// Preconditions made through the API: the stand-in addon (served by this journey
// on 127.0.0.1, see tv-addons.cjs), Skip forward 30 s, a folder row, and the
// profile "Locked" with PIN 2468. Needs a seeded run and `web.cjs RUN_ID signin`.
const http = require("http");

const LABEL = "Verify for Locked";
const NAME = "Locked";
const PIN = "2468";
const ADDON = "Verify Addon";
const ROW = "Shows for Locked";

module.exports = async ({ page, env, proof, api, step, expect }) => {
  const server = http.createServer((req, res) => {
    const ok = req.url === "/manifest.json";
    res.writeHead(ok ? 200 : 404, { "content-type": "application/json", "access-control-allow-origin": "*" });
    res.end(JSON.stringify(ok ? { id: "org.fetchverify.addon", version: "1.0.0", name: ADDON, resources: ["catalog"], types: ["movie"], idPrefixes: ["tt"], catalogs: [{ type: "movie", id: "verify-1", name: "Verify Picks" }] } : {}));
  });
  await new Promise((ok) => server.listen(0, "127.0.0.1", ok));
  const addonUrl = `http://127.0.0.1:${server.address().port}/manifest.json`;
  const call = async (method, p, { body, version, headers } = {}) => {
    const r = await fetch(env.API_URL + p, { method, headers: { authorization: `Bearer ${env.API_TOKEN}`, ...(body ? { "content-type": "application/json" } : {}), ...(version !== undefined ? { "if-match": `"${version}"` } : {}), ...headers }, body: body ? JSON.stringify(body) : undefined });
    const t = await r.text();
    let j; try { j = JSON.parse(t); } catch { j = t; }
    return { status: r.status, body: j };
  };

  const profiles = (await api("GET", "/profiles")).body.profiles;
  if (profiles.length !== 1) throw new Error(`precondition: expected only Default, found ${profiles.map((p) => p.name).join(", ")}`);
  const pid = profiles[0].id;
  const P = (rest) => `/profiles/${pid}/${rest}`;
  if ((await api("GET", P("addons"))).body.addons.length) throw new Error("precondition: Default's TV already has addons");
  const tv0 = (await api("GET", P("settings/tv"))).body;
  const col0 = (await api("GET", P("collections"))).body;
  let lockedId = null;
  let shared = false;

  const a = await api("POST", P("addons"), { manifestUrl: addonUrl });
  const s = await call("PUT", P("settings/tv"), { body: { settings: { version: 1, features: { player_settings: { seek_forward_seconds: { type: "int", value: 30 } } } } }, version: tv0.version });
  const row = { id: "verify-pin-row", title: ROW, folders: [{ id: "verify-pin-folder", title: "Disney+ shows", sources: [{ provider: "tmdb", tmdbSourceType: "NETWORK", tmdbId: 2739, title: "Disney+", mediaType: "TV", sortBy: "popularity.desc", filters: {} }] }] };
  const c = await call("PUT", P("collections"), { body: { collections: [row] }, version: col0.version });
  const made = await api("POST", "/profiles", { name: NAME, pin: PIN });
  lockedId = made.body.profile?.id ?? null;
  if (a.status >= 300 || s.status !== 200 || c.status !== 200 || !lockedId || made.body.profile?.hasPin !== true) throw new Error(`precondition: addon ${a.status}, settings ${s.status}, collections ${c.status}, profile ${made.status}`);
  const peek = await api("GET", `/profiles/${lockedId}/addons`);
  step(`precondition (API): Default has "${ADDON}" (stand-in), Skip forward 30 s, folder row "${ROW}"; profile "${NAME}" with PIN ${PIN} (the plain API token reading its addons: HTTP ${peek.status} ${peek.body?.code ?? ""})`);
  // One verify for all the reads: /profiles/:id/verify allows 10 a minute, and the
  // UI's PIN entries (and the other profile journeys) count against the same limit.
  let token = null;
  const lockedGet = async (p) => {
    if (!token) {
      const v = await call("POST", `/profiles/${lockedId}/verify`, { body: { pin: PIN } });
      if (v.status !== 200) throw new Error(`verify ${NAME}'s PIN: HTTP ${v.status} ${JSON.stringify(v.body)}`);
      token = v.body.profileToken;
    }
    const r = await call("GET", `/profiles/${lockedId}/${p}`, { headers: { "x-profile-id": lockedId, "x-profile-token": token } });
    if (r.status !== 200) throw new Error(`GET ${NAME}'s ${p}: HTTP ${r.status} ${JSON.stringify(r.body)}`);
    return r;
  };

  try {
    // 1. Share from Default; the PIN profile can't be the one shared.
    step(`/share-setup: "Share the setup of" offers "${NAME}" disabled; share "${ADDON}", "${ROW}, 1 folder" and TV settings as "${LABEL}"`);
    await page.goto("/share-setup");
    await expect(page.getByText("No links are open.")).toBeVisible({ timeout: 15000 });
    const shareOf = page.getByLabel("Share the setup of");
    const lockedOpt = shareOf.locator("option", { hasText: NAME });
    await expect(lockedOpt).toBeDisabled();
    step(`  its option reads "${(await lockedOpt.innerText()).trim()}"`);
    await shareOf.selectOption({ label: "Default" });
    const form = page.locator("form").filter({ has: page.getByRole("button", { name: "Make link" }) });
    await form.getByRole("checkbox", { name: new RegExp(`^${ADDON}`) }).check();
    await form.getByRole("checkbox", { name: `${ROW}, 1 folder` }).check();
    await form.getByRole("checkbox", { name: /^Include my TV settings/ }).check();
    await form.getByRole("textbox", { name: /^Shared as/ }).fill(LABEL);
    await form.getByRole("button", { name: "Make link" }).click();
    const ready = page.getByRole("status").filter({ hasText: "Your link is ready" });
    await expect(ready).toBeVisible({ timeout: 15000 });
    shared = true;
    const link = await ready.getByRole("textbox", { name: "Link to your setup" }).inputValue();

    // 2. Import setup while on Default: the PIN profile is locked.
    const openLink = async () => {
      await page.goto("/import-setup");
      await page.getByRole("textbox", { name: "Link or code" }).fill(link);
      await page.getByRole("button", { name: "Open" }).click();
      await expect(page.getByText(`${LABEL}'s setup`)).toBeVisible({ timeout: 15000 });
    };
    step(`/import-setup as Default: open the link → "Add to" offers "${NAME} (has a PIN)" disabled, with the hint to open it first`);
    await openLink();
    const addTo = page.getByLabel("Add to");
    const opt = addTo.locator("option", { hasText: NAME });
    await expect(opt).toHaveText(`${NAME} (has a PIN)`);
    await expect(opt).toBeDisabled();
    await expect(page.getByText("To add to a profile with a PIN, open that profile on this website first.")).toBeVisible();
    await page.getByRole("textbox", { name: "Link or code" }).fill("[masked]");
    await proof("pin-profile-locked", page);

    // 3. Open the PIN profile.
    step(`"Switch profile" → "${NAME}, PIN protected": wrong PIN 9999 → "Incorrect PIN."; ${PIN} → "Unlock"`);
    await page.goto("/settings?section=profile");
    await page.getByRole("region", { name: "Profiles" }).getByRole("button", { name: "Switch profile" }).click();
    await page.getByRole("dialog", { name: "Switch profile" }).getByRole("button", { name: `${NAME}, PIN protected` }).click();
    const pinBox = page.getByRole("textbox", { name: "PIN", exact: true });
    await pinBox.fill("9999");
    await pinBox.press("Enter");
    await expect(page.getByRole("alert").filter({ hasText: "Incorrect PIN." })).toBeVisible();
    await pinBox.fill(PIN);
    await page.getByRole("button", { name: "Unlock" }).click();
    await expect(page.getByRole("button", { name: `Profile menu, ${NAME}` })).toBeVisible({ timeout: 10000 });

    // 4. Import into it.
    step(`/import-setup as ${NAME}: "Add to" = ${NAME}, enabled; folder rows offered ("Added beside your own folder rows…"); tick all + "Use their TV settings" → "Add"`);
    await openLink();
    await expect(addTo).toHaveValue(lockedId);
    await expect(addTo.locator("option", { hasText: NAME })).toHaveText(NAME);
    await expect(page.getByText("Added beside your own folder rows. A row you already had from them is brought up to date.")).toBeVisible();
    for (const box of [page.getByRole("group", { name: "Addons" }).getByRole("checkbox"), page.getByRole("group", { name: "Home folders" }).getByRole("checkbox")]) {
      await expect(box).toBeEnabled();
      if (!(await box.isChecked())) await box.check();
    }
    await page.getByRole("checkbox", { name: /^Use their TV settings/ }).check();
    await page.getByRole("textbox", { name: "Link or code" }).fill("[masked]");
    await proof("pin-profile-open", page);
    await page.getByRole("button", { name: "Add", exact: true }).click();
    const done = page.getByText(new RegExp(`^Added .* to ${NAME}\\.`));
    await expect(done).toBeVisible({ timeout: 20000 });
    step(`"Add" → "${(await done.innerText()).trim()}"`);
    const addons = (await lockedGet("addons")).body.addons?.map((x) => x.name);
    const seek = (await lockedGet("settings/tv")).body.settings?.features?.player_settings?.seek_forward_seconds?.value;
    const rows = ((await lockedGet("collections")).body.collections ?? []).map((r) => r.title);
    step(`GET ${NAME} (with its PIN's profile token): addons ${JSON.stringify(addons)}, seek_forward_seconds ${seek}, collections ${JSON.stringify(rows)}`);
    if (addons?.join() !== ADDON || seek !== 30 || !rows.includes(ROW)) throw new Error(`${NAME} didn't get the addon, settings and folder row`);
    await proof("pin-profile-imported", page);
  } finally {
    // Back to Default (no PIN), stop the link, delete the PIN profile, restore Default.
    await page.goto("/settings?section=profile").catch(() => {});
    const menu = page.getByRole("button", { name: /^Profile menu, / });
    await menu.waitFor({ timeout: 15000 }).catch(() => {});
    if (await page.getByRole("button", { name: `Profile menu, ${NAME}` }).count()) {
      await page.getByRole("region", { name: "Profiles" }).getByRole("button", { name: "Switch profile" }).click();
      await page.getByRole("dialog", { name: "Switch profile" }).getByRole("button", { name: /^Default\b/ }).click();
      await expect(page.getByRole("button", { name: "Profile menu, Default" })).toBeVisible({ timeout: 10000 });
      step("cleanup: switched back to Default");
    }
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
    if (lockedId) step(`cleanup: DELETE profile ${NAME} (with currentPin): HTTP ${(await api("DELETE", `/profiles/${lockedId}`, { currentPin: PIN })).status}`);
    for (const x of (await api("GET", P("addons"))).body.addons ?? []) await api("DELETE", P(`addons/${x.id}`));
    const ts = await call("PUT", P("settings/tv"), { body: { settings: tv0.settings }, version: (await api("GET", P("settings/tv"))).body.version });
    const cs = await call("PUT", P("collections"), { body: { collections: col0.collections ?? [] }, version: (await api("GET", P("collections"))).body.version });
    step(`cleanup: Default's addons removed; settings/tv ${ts.status}; collections ${cs.status}`);
    await new Promise((ok) => server.close(ok));
  }
};
