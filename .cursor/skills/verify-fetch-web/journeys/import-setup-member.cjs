// Import setup as a member (not the admin). What this server fetches for an
// account depends on who it is (lib/integration-owner.ts): the admin's requests
// may reach private and loopback addresses, a member's only public ones. So:
//  - the same link, pointing at a "website" on 127.0.0.1, gets "That website
//    answered, but not with a shared setup." for the admin and "That address
//    isn't one this server may fetch." for the member;
//  - the admin shares a stand-in addon (on 127.0.0.1), a Home folder row and TV
//    settings; the member opens that link ("Shared on this website", read from
//    this server's own database, no fetch) and adds all of it: the folder row and
//    settings arrive, the addon is refused ("couldn't be added: … this server
//    can't reach it"). Checked with the member's own session over /api.
// Preconditions made through the API: the member (invite + register), the
// admin's stand-in addon, Skip forward 50 s and folder row. Needs a seeded run
// and `web.cjs RUN_ID signin` (the admin).
const http = require("http");

const MEMBER = `member_${Date.now().toString(36).slice(-6)}`;
const PASS = "member-pass-123";
const LABEL = "Verify for member";
const ADDON = "Verify Addon";
const ROW = "Shows for the member";

module.exports = async ({ page, ctx, env, proof, api, step, expect }) => {
  const servers = [];
  const serve = async (handler) => {
    const s = http.createServer(handler);
    await new Promise((ok) => s.listen(0, "127.0.0.1", ok));
    servers.push(s);
    return `http://127.0.0.1:${s.address().port}`;
  };
  const addonBase = await serve((req, res) => {
    const ok = req.url === "/manifest.json";
    res.writeHead(ok ? 200 : 404, { "content-type": "application/json", "access-control-allow-origin": "*" });
    res.end(JSON.stringify(ok ? { id: "org.fetchverify.addon", version: "1.0.0", name: ADDON, resources: ["catalog"], types: ["movie"], idPrefixes: ["tt"], catalogs: [{ type: "movie", id: "verify-1", name: "Verify Picks" }] } : {}));
  });
  let junkHits = 0;
  const junkBase = await serve((req, res) => { junkHits++; res.writeHead(200, { "content-type": "application/json" }); res.end(JSON.stringify({ hello: "not a setup" })); });
  const call = async (method, p, body, version) => {
    const r = await fetch(env.API_URL + p, { method, headers: { authorization: `Bearer ${env.API_TOKEN}`, ...(body ? { "content-type": "application/json" } : {}), ...(version !== undefined ? { "if-match": `"${version}"` } : {}) }, body: body ? JSON.stringify(body) : undefined });
    return r.status;
  };

  const profiles = (await api("GET", "/profiles")).body.profiles;
  if (profiles.length !== 1) throw new Error(`precondition: expected only Default, found ${profiles.map((p) => p.name).join(", ")}`);
  const pid = profiles[0].id;
  const P = (rest) => `/profiles/${pid}/${rest}`;
  if ((await api("GET", P("addons"))).body.addons.length) throw new Error("precondition: Default's TV already has addons");
  const tv0 = (await api("GET", P("settings/tv"))).body;
  const col0 = (await api("GET", P("collections"))).body;
  const a = await api("POST", P("addons"), { manifestUrl: `${addonBase}/manifest.json` });
  const s = await call("PUT", P("settings/tv"), { settings: { version: 1, features: { player_settings: { seek_forward_seconds: { type: "int", value: 50 } } } } }, tv0.version);
  const row = { id: "verify-member-row", title: ROW, folders: [{ id: "verify-member-folder", title: "Apple TV+ shows", sources: [{ provider: "tmdb", tmdbSourceType: "NETWORK", tmdbId: 2552, title: "Apple TV+", mediaType: "TV", sortBy: "popularity.desc", filters: {} }] }] };
  const c = await call("PUT", P("collections"), { collections: [row] }, col0.version);
  const inv = await api("POST", "/auth/invites", { expiresInDays: 1 });
  const reg = await fetch(`${env.API_URL}/auth/register`, { method: "POST", headers: { "content-type": "application/json" }, body: JSON.stringify({ inviteCode: inv.body.invite?.code, username: MEMBER, password: PASS }) });
  if (a.status >= 300 || s !== 200 || c !== 200 || inv.status !== 201 || reg.status >= 300) throw new Error(`precondition: addon ${a.status}, settings ${s}, collections ${c}, invite ${inv.status}, register ${reg.status}`);
  step(`precondition (API): admin's Default has "${ADDON}" (stand-in on ${addonBase}), Skip forward 50 s, folder row "${ROW}"; member "${MEMBER}" (invite + register). A stand-in "website" on ${junkBase} answers every path with other JSON`);

  const mctx = await ctx.browser().newContext({ baseURL: env.BASE_URL, viewport: { width: 1280, height: 860 } });
  const m = await mctx.newPage();
  let shared = false;
  const junkLink = `${junkBase}/shared/setup/ABCD-EFGH-JKMN`;
  const openLink = async (p, l) => {
    await p.goto("/import-setup");
    await p.getByRole("textbox", { name: "Link or code" }).fill(l);
    await p.getByRole("button", { name: "Open" }).click();
  };

  try {
    // 1. The admin shares.
    step(`admin /share-setup: share "${ADDON}", "${ROW}, 1 folder" and TV settings as "${LABEL}"`);
    await page.goto("/share-setup");
    await expect(page.getByText("No links are open.")).toBeVisible({ timeout: 15000 });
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

    // 2. The loopback "website": the admin's server asks it, the member's doesn't.
    step(`admin /import-setup: "${junkLink}" (placeholder code) → this server asks it → "That website answered, but not with a shared setup."`);
    await openLink(page, junkLink);
    await expect(page.locator("form").getByRole("alert")).toHaveText(/That website answered, but not with a shared setup\./, { timeout: 20000 });
    const hitsAdmin = junkHits;

    step(`member "${MEMBER}" signs in in a fresh browser and finishes onboarding`);
    await m.goto("/signin");
    await m.getByRole("textbox", { name: "Username" }).fill(MEMBER);
    await m.getByRole("textbox", { name: "Password", exact: true }).fill(PASS);
    await m.getByRole("button", { name: "Sign in", exact: true }).click();
    const shell = m.getByRole("navigation", { name: "Primary" });
    for (let i = 0; i < 6 && !(await shell.isVisible()); i++) {
      const next = m.getByRole("button", { name: /^(Continue|Skip for now|Go on without artwork|Skip, I.ll do it later|Open my shelf|Finish later)$/ });
      const pick = m.getByRole("button", { name: MEMBER, exact: true });
      await expect(shell.or(next.first()).or(pick)).toBeVisible({ timeout: 15000 });
      if (await shell.isVisible()) break;
      await ((await pick.isVisible()) ? pick : next.first()).click();
    }
    await expect(shell).toBeVisible();

    step(`member /import-setup: the same link → "That address isn't one this server may fetch." (the stand-in is not asked)`);
    await openLink(m, junkLink);
    await expect(m.locator("form").getByRole("alert")).toHaveText(/That address isn't one this server may fetch\./, { timeout: 20000 });
    step(`  requests the stand-in "website" got: ${hitsAdmin} for the admin, ${junkHits - hitsAdmin} for the member`);
    if (hitsAdmin < 1 || junkHits !== hitsAdmin) throw new Error("expected the admin's server to ask the stand-in and the member's not to");
    await proof("member-refused-loopback", m);

    // 3. The member imports the admin's link.
    step(`member opens the admin's link → "${LABEL}'s setup", "Shared on this website"; ticks "${ADDON}", "${ROW}" and "Use their TV settings" → "Add"`);
    await openLink(m, link);
    await expect(m.getByText(`${LABEL}'s setup`)).toBeVisible({ timeout: 15000 });
    await expect(m.getByText(/^Shared on this website · the link works until/)).toBeVisible();
    for (const box of [m.getByRole("group", { name: "Addons" }).getByRole("checkbox"), m.getByRole("group", { name: "Home folders" }).getByRole("checkbox")]) {
      await expect(box).toBeEnabled();
      if (!(await box.isChecked())) await box.check();
    }
    await m.getByRole("checkbox", { name: /^Use their TV settings/ }).check();
    const target = (await m.getByLabel("Add to").locator("option:checked").innerText()).trim();
    await m.getByRole("textbox", { name: "Link or code" }).fill("[masked]");
    await proof("member-review", m);
    await m.getByRole("button", { name: "Add", exact: true }).click();
    const done = m.getByText(new RegExp(`couldn't be added`));
    await expect(done).toBeVisible({ timeout: 20000 });
    const msg = (await done.innerText()).trim();
    step(`"Add" → "${msg}"`);
    if (!msg.includes(`${ADDON} couldn't be added: the addon may be down, or this server can't reach it.`) || !msg.includes(`their settings to ${target}`) || !msg.includes(`Added 1 Home folder row to ${target}`)) throw new Error("unexpected done message");
    await proof("member-imported", m);

    const H = { "X-Fetch-Client": "web" };
    const mp = (await (await m.request.get("/api/profiles", { headers: H })).json()).profiles;
    const mid = mp.find((p) => p.name === target)?.id;
    const get = async (p) => (await m.request.get(`/api/profiles/${mid}/${p}`, { headers: { ...H, "x-profile-id": mid } })).json();
    const mAddons = (await get("addons")).addons?.map((x) => x.name);
    const mSeek = (await get("settings/tv")).settings?.features?.player_settings?.seek_forward_seconds?.value;
    const mRows = ((await get("collections")).collections ?? []).map((r) => r.title);
    step(`member's /api (own session), profile "${target}": addons ${JSON.stringify(mAddons)}, seek_forward_seconds ${mSeek}, collections ${JSON.stringify(mRows)}`);
    if (!Array.isArray(mAddons) || mAddons.length !== 0 || mSeek !== 50 || !mRows.includes(ROW)) throw new Error("member's profile isn't as expected (no addon, settings and folder row)");
  } finally {
    await mctx.close().catch(() => {});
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
    const id = (await api("GET", "/auth/accounts")).body.accounts?.find((x) => x.username === MEMBER)?.id;
    step(`cleanup: DELETE /auth/accounts/<${MEMBER}>: HTTP ${id ? (await api("DELETE", `/auth/accounts/${id}`)).status : "no account"}`);
    for (const x of (await api("GET", P("addons"))).body.addons ?? []) await api("DELETE", P(`addons/${x.id}`));
    const ts = await call("PUT", P("settings/tv"), { settings: tv0.settings }, (await api("GET", P("settings/tv"))).body.version);
    const cs = await call("PUT", P("collections"), { collections: col0.collections ?? [] }, (await api("GET", P("collections"))).body.version);
    step(`cleanup: admin's addons removed; settings/tv ${ts}; collections ${cs}`);
    await Promise.all(servers.map((x) => new Promise((ok) => x.close(ok))));
  }
};
