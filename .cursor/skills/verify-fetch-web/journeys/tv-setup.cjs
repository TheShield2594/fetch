// TV › "Set up your TV or computer" (/tv/setup): the four-step wizard, the
// website's copy of a device's first run. With a stand-in TV (the device API,
// as in tv-pairing.cjs): Pair signs it in from step 1's form and shows it under
// "Your devices" with its tick once it reports a sync; Sources adds a stand-in
// addon by its manifest address; Metadata saves a device TMDB key, which the TV
// then reads with its own token; Experience saves a theme. "Finish" goes to
// /tv, and each step's change is checked in the API.
// Needs a seeded run and `web.cjs RUN_ID signin` (the admin).
const http = require("http");

const SUFFIX = Date.now().toString(36).slice(-4);
const TV = `Lounge ${SUFFIX}`;
const ADDON = "Verify Setup Addon";
// A made-up key: the device-keys document only stores it (nothing asks TMDB).
const FAKE_KEY = `verify${SUFFIX}0000000000000000000000`;

module.exports = async ({ page, env, api, must, tidy, proof, step, expect }) => {
  const server = http.createServer((req, res) => {
    const ok = req.url === "/manifest.json";
    res.writeHead(ok ? 200 : 404, { "content-type": "application/json", "access-control-allow-origin": "*" });
    res.end(JSON.stringify(ok ? { id: "org.fetchverify.setup", version: "1.0.0", name: ADDON, resources: ["stream"], types: ["movie"], idPrefixes: ["tt"], catalogs: [] } : {}));
  });
  await new Promise((ok) => server.listen(0, "127.0.0.1", ok));
  const j = async (m, p, b, h = {}) => {
    const r = await fetch(env.API_URL + p, { method: m, headers: { ...(b ? { "content-type": "application/json" } : {}), ...h }, body: b ? JSON.stringify(b) : undefined });
    const t = await r.text();
    let v; try { v = JSON.parse(t); } catch { v = t; }
    return { status: r.status, body: v, etag: r.headers.get("etag") };
  };
  const ADMIN = { authorization: `Bearer ${env.API_TOKEN}` };
  const pid = (await must("GET", "/profiles")).body.profiles.find((p) => p.name === "Default")?.id;
  const tvPath = `/profiles/${pid}/settings/tv`;
  const tv0 = (await must("GET", tvPath)).body;
  const theme = (doc) => {
    for (const f of Object.values(doc.settings?.features ?? {})) if (f && typeof f === "object" && "selected_theme" in f) return f.selected_theme?.value;
    return undefined;
  };
  const devices = async () => {
    const r = await j("GET", "/devices", null, ADMIN);
    if (r.status !== 200 || !Array.isArray(r.body?.devices)) throw new Error(`GET /devices → HTTP ${r.status}`);
    return r.body.devices;
  };
  if ((await devices()).length) throw new Error("precondition: a device is already signed in");
  if ((await must("GET", `/profiles/${pid}/addons`)).body.addons.length) throw new Error("precondition: Default's TV already has addons");
  // The device keys answer only a browser session or a device, not the API token.
  const WEB = { "X-Fetch-Client": "web", "x-profile-id": pid };
  const keyNames = async () => (await page.request.get(`/api/profiles/${pid}/provider-keys/names`, { headers: WEB })).json();
  const keys0 = await keyNames();
  // The key and the pairing code are secrets: blank them before a proof.
  const shot = async (name) => {
    await page.evaluate(() => document.querySelectorAll("input").forEach((el) => { if (el.type === "password" || /^[A-Z0-9]{4}-[A-Z0-9]{4}$/.test(el.value)) el.value = el.value ? "[masked]" : ""; }));
    await proof(name);
  };
  const stepRegion = (name) => page.getByRole("region", { name, exact: true });
  // The confirm is an async request the click doesn't wait for: poll until
  // approved, accepting "pending" for a while.
  const pollApproved = async (secret) => {
    let pv;
    for (let i = 0; i < 20; i++) {
      pv = await j("GET", "/devices/pair/poll", null, { "x-pairing-secret": secret });
      if (pv.body?.status !== "pending") break;
      await new Promise((ok) => setTimeout(ok, 500));
    }
    return pv;
  };
  let token = null;

  try {
    await page.goto("/tv");
    await page.getByRole("link", { name: "Start setup" }).click();
    await expect(page.getByRole("heading", { name: "Set up your TV or computer", level: 1 })).toBeVisible();
    const pair = stepRegion("Pair your TV or computer");
    await expect(pair).toContainText("Step 1 of 4");
    await expect(pair).toContainText("None yet.");
    step(`TV page › "Start setup" → /tv/setup, "Pair your TV or computer", Step 1 of 4; "Your devices": "None yet. …"`);
    await shot("pair-before");

    // 1. Pair.
    const st = await j("POST", "/devices/pair/start", { name: "Android TV" });
    await pair.getByRole("textbox", { name: "Code on the device" }).fill(st.body.code);
    await pair.getByRole("textbox", { name: "Name (optional)" }).fill(TV);
    await pair.getByLabel("Your password", { exact: true }).fill(env.ADMIN_PASS);
    await pair.getByRole("button", { name: "Sign in device" }).click();
    const pv = await pollApproved(st.body.pollSecret);
    if (pv.body.status !== "approved") throw new Error(`TV poll: ${pv.status} ${pv.body.status}`);
    token = pv.body.token;
    const D = { authorization: `Bearer ${token}` };
    await expect(pair).toContainText(TV, { timeout: 20000 });
    step(`a stand-in TV's code (masked) and name "${TV}" → "Sign in device"; the TV's poll → approved; "Your devices": "${(await pair.innerText()).split("Your devices")[1]?.replace(/\s+/g, " ").trim().slice(0, 140)}"`);
    await j("GET", "/devices/me/profiles", null, D);
    const rep = await j("PUT", "/devices/me/report", { ok: true, appVersion: "9.9.9" }, D);
    await expect(pair).toContainText(/Seen and synced|Synced/, { timeout: 30000 });
    step(`the TV reports a sync (HTTP ${rep.status}); the row now says "${(await pair.innerText()).match(/(Seen and synced[^\n]*|Synced[^\n]*)/)?.[0]}" (the page asks again by itself)`);
    await shot("pair");
    await page.getByRole("button", { name: "Next" }).click();

    // 2. Sources.
    const src = stepRegion("Sources");
    await expect(src).toContainText("Step 2 of 4");
    await src.getByRole("textbox", { name: "Manifest address" }).fill(`http://127.0.0.1:${server.address().port}/manifest.json`);
    await shot("sources-before");
    await src.getByRole("button", { name: "Add addon", exact: true }).click();
    await expect(src.getByText(ADDON).first()).toBeVisible({ timeout: 15000 });
    const addons = (await must("GET", `/profiles/${pid}/addons`)).body.addons.map((a) => a.name ?? a.manifest?.name);
    const tvAddons = await j("GET", `/profiles/${pid}/addons`, null, D);
    step(`Sources (Step 2 of 4): "Manifest address" = a stand-in addon → "Add addon": listed; API ${JSON.stringify(addons)}; the TV's own GET of the addons → HTTP ${tvAddons.status}, ${JSON.stringify((tvAddons.body.addons ?? []).map((a) => a.name ?? a.manifest?.name))}`);
    if (!addons.includes(ADDON)) throw new Error("the addon didn't reach the API");
    await shot("sources");
    await page.getByRole("button", { name: "Next" }).click();

    // 3. Metadata: a key for the devices.
    const meta = stepRegion("Metadata and accounts");
    await expect(meta).toContainText("Step 3 of 4");
    const keyRow = meta.getByRole("list", { name: "Device API keys" }).getByRole("listitem").filter({ hasText: "TMDB API key" });
    await expect(keyRow).toContainText("Not set");
    await keyRow.getByRole("textbox", { name: "TMDB API key" }).fill(FAKE_KEY);
    await shot("metadata-filled");
    await keyRow.getByRole("button", { name: "Save" }).click();
    await expect(keyRow).toContainText("Set");
    await expect(keyRow.getByRole("button", { name: "Remove the TMDB API key" })).toBeVisible();
    const names = await keyNames();
    const onTv = await j("GET", `/profiles/${pid}/provider-keys`, null, D);
    const tvHas = JSON.stringify(onTv.body).includes(FAKE_KEY);
    step(`Metadata (Step 3 of 4): "TMDB API key" (a made-up key, masked) → "Save": the row says "Set", with "Remove the TMDB API key"; API key names ${JSON.stringify(names)}; the TV's GET /profiles/<Default>/provider-keys with its own token → HTTP ${onTv.status}, holds the key: ${tvHas}`);
    if (!tvHas) throw new Error("the TV can't read the key the website saved");
    await shot("metadata");
    await page.getByRole("button", { name: "Next" }).click();

    // 4. Experience.
    const exp = stepRegion("Experience and look");
    await expect(exp).toContainText("Step 4 of 4");
    // A theme other than the stored one, or Save stays disabled.
    const themeBox = exp.getByRole("combobox", { name: "Theme" });
    const stored = await themeBox.inputValue();
    const opts = await themeBox.locator("option").evaluateAll((els) => els.map((e) => ({ value: e.value, label: e.textContent.trim() })));
    const target = opts.find((o) => o.label === "Ocean" && o.value !== stored) ?? opts.find((o) => o.value && o.value !== stored && o.value !== "CUSTOM");
    if (!target) throw new Error(`no theme other than ${stored} to pick`);
    await themeBox.selectOption({ value: target.value });
    await shot("experience-before");
    // Wait for the save itself, not the button's disabled state (it disables while saving).
    const saved = page.waitForResponse((r) => r.request().method() === "PUT" && new URL(r.url()).pathname.endsWith(`/profiles/${pid}/settings/tv`), { timeout: 15000 });
    await exp.getByRole("button", { name: "Save settings" }).click();
    const putRes = await saved;
    if (!putRes.ok()) throw new Error(`the settings save answered HTTP ${putRes.status()}`);
    const themeNow = theme((await must("GET", tvPath)).body);
    step(`Experience (Step 4 of 4): "Theme" ${stored} → ${target.label} (${target.value}) → "Save settings": PUT HTTP ${putRes.status()}; API selected_theme ${themeNow}; "Home rows, top to bottom": ${JSON.stringify(await exp.getByRole("list", { name: "Home rows, top to bottom" }).getByRole("listitem").allInnerTexts())}`);
    if (themeNow !== target.value) throw new Error("the theme didn't reach the API");
    await shot("experience");
    await page.getByRole("button", { name: "Finish", exact: true }).click();
    await expect(page).toHaveURL(/\/tv$/);
    step(`"Finish" → /tv`);
    await shot("finished");
  } catch (e) {
    // The run's own failure proof is of this page: blank the key and code first.
    await page.evaluate(() => document.querySelectorAll("input").forEach((el) => { if (el.type === "password" || /^[A-Z0-9]{4}-[A-Z0-9]{4}$/.test(el.value) || /^verify/.test(el.value)) el.value = el.value ? "[masked]" : ""; })).catch(() => {});
    throw e;
  } finally {
    server.close();
    await tidy(`sign out ${TV}`, async () => {
      const mine = (await devices()).filter((d) => d.name === TV);
      for (const d of mine) { const r = await j("DELETE", `/devices/${d.id}`, null, ADMIN); if (r.status >= 300 && r.status !== 404) throw new Error(`HTTP ${r.status}`); }
      return `${mine.length} removed`;
    });
    await tidy("Default's addons removed", async () => {
      const list = (await must("GET", `/profiles/${pid}/addons`)).body?.addons;
      if (!Array.isArray(list)) throw new Error("no addons list");
      for (const a of list) await must("DELETE", `/profiles/${pid}/addons/${a.id}`);
      return `${list.length} removed`;
    });
    await tidy("device keys this run added removed", async () => {
      const setNames = (v) => v?.names ?? [];
      const added = setNames(await keyNames()).filter((k) => !setNames(keys0).includes(k));
      if (!added.length) return "none";
      const r = await page.request.patch(`/api/profiles/${pid}/provider-keys`, { headers: WEB, data: { remove: added } });
      if (!r.ok()) throw new Error(`PATCH provider-keys → HTTP ${r.status()}`);
      return JSON.stringify(added);
    });
    await tidy("settings/tv restored", async () => {
      const cur = await j("GET", tvPath, null, ADMIN);
      if (cur.status !== 200) throw new Error(`GET → HTTP ${cur.status}`);
      const put = await j("PUT", tvPath, { settings: tv0.settings }, { ...ADMIN, "if-match": cur.etag ?? `"${cur.body.version}"` });
      if (put.status >= 300) throw new Error(`PUT → HTTP ${put.status}`);
      return `HTTP ${put.status}`;
    });
  }
};
