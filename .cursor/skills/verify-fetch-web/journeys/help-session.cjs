// Ask a helper (/help, /help/<session>): a member helps the admin's TV. The TV
// is a stand-in: this journey speaks the TV's side of the API itself (paired
// with POST /devices/pair/start → confirm → poll, as tv-pairing.cjs drives
// through the website; then POST /devices/me/help with a Check everything
// report, PUT …/report to update it, DELETE for Stop). The helper is driven in the
// browser: a wrong code, the right one, the report, turning off a failing
// addon, a setting saved, "Copy my setup", "Leave"; then a second session the
// TV ends. The helper's reach is checked over /api with the helper's own
// session: refused before, allowed during, refused after.
// Needs a seeded run and `web.cjs RUN_ID signin` (the admin, for the API token).
const http = require("http");

const SUFFIX = Date.now().toString(36).slice(-5);
const MEMBER = `helper_${SUFFIX}`;
const PASS = "helper-pass-123";
const TV = "Living room TV";
const ADDON = "Verify Addon";

module.exports = async ({ page, ctx, env, proof, api, must, tidy, step, expect }) => {
  const server = http.createServer((req, res) => {
    const ok = req.url === "/manifest.json";
    res.writeHead(ok ? 200 : 404, { "content-type": "application/json", "access-control-allow-origin": "*" });
    res.end(JSON.stringify(ok ? { id: "org.fetchverify.addon", version: "1.0.0", name: ADDON, resources: ["catalog"], types: ["movie"], idPrefixes: ["tt"], catalogs: [{ type: "movie", id: "verify-1", name: "Verify Picks" }] } : {}));
  });
  await new Promise((ok) => server.listen(0, "127.0.0.1", ok));
  const j = async (m, p, b, h = {}) => {
    // No content-type without a body: Fastify answers 400 to an empty JSON body.
    const r = await fetch(env.API_URL + p, { method: m, headers: { ...(b ? { "content-type": "application/json" } : {}), ...h }, body: b ? JSON.stringify(b) : undefined });
    const t = await r.text();
    let v; try { v = JSON.parse(t); } catch { v = t; }
    return { status: r.status, body: v };
  };
  const ADMIN = { authorization: `Bearer ${env.API_TOKEN}` };

  const profiles = (await must("GET", "/profiles")).body.profiles;
  if (profiles.length !== 1) throw new Error(`precondition: expected only Default, found ${profiles.map((p) => p.name).join(", ")}`);
  const pid = profiles[0].id;
  if ((await must("GET", `/profiles/${pid}/addons`)).body.addons.length) throw new Error("precondition: Default's TV already has addons");
  const tv0 = (await must("GET", `/profiles/${pid}/settings/tv`)).body;
  let deviceId = null;
  let memberMade = false;

  let D = null;

  const report = (rows) => ({ rows, addons: [{ name: ADDON, enabled: true, status: "failing" }], appVersion: "9.9.9" });
  const rows1 = [{ key: "network", tone: "good", title: "Network", detail: "Connected" }, { key: "addons", tone: "attention", title: "Addons", detail: `${ADDON} isn't answering` }];
  const mctx = await ctx.browser().newContext({ baseURL: env.BASE_URL, viewport: { width: 1280, height: 860 } });
  const m = await mctx.newPage();
  const H = { "X-Fetch-Client": "web", "x-profile-id": pid };
  const reach = async () => (await m.request.get(`/api/profiles/${pid}/settings/tv`, { headers: H })).status();
  const maskCode = () => m.evaluate(() => document.querySelectorAll("input").forEach((el) => { if (/^[A-Za-z0-9]{3}[-\s]?[A-Za-z0-9]{3}$/.test(el.value.trim())) el.value = "[masked]"; }));

  try {
    // Preconditions (inside try, so a half-made setup is cleaned up): the admin's addon, the paired stand-in TV, the member.
    const ad = await api("POST", `/profiles/${pid}/addons`, { manifestUrl: `http://127.0.0.1:${server.address().port}/manifest.json` });
    const st = await j("POST", "/devices/pair/start", { name: TV });
    const cf = await j("POST", "/devices/pair/confirm", { code: st.body.code }, ADMIN);
    const pv = await j("GET", "/devices/pair/poll", null, { "x-pairing-secret": st.body.pollSecret });
    deviceId = pv.body.device?.id ?? null;
    D = { authorization: `Bearer ${pv.body.token}` };
    const slots = await j("GET", "/devices/me/profiles", null, D);
    const inv = await api("POST", "/auth/invites", { expiresInDays: 1 });
    const reg = await fetch(`${env.API_URL}/auth/register`, { method: "POST", headers: { "content-type": "application/json" }, body: JSON.stringify({ inviteCode: inv.body.invite?.code, username: MEMBER, password: PASS }) });
    memberMade = reg.status < 300;
    if (ad.status >= 300 || cf.status !== 200 || pv.body.status !== "approved" || slots.body.profiles?.[0]?.id !== pid || !memberMade) throw new Error(`precondition: addon ${ad.status}, confirm ${cf.status}, poll ${pv.body.status}, slot 1 ${slots.body.profiles?.[0]?.name}, member ${reg.status}`);
    step(`precondition (API): Default has "${ADDON}" (stand-in); a stand-in TV "${TV}" paired to the admin (slot 1 = Default); member "${MEMBER}"`);

    step(`member signs in in a fresh browser`);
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
    const before = await reach();
    step(`member's /api GET of the admin's Default settings, before any help: HTTP ${before}`);
    if (before < 400) throw new Error("the member can reach the admin's profile without a help session");

    // 1. The TV asks for help; a wrong code, then the right one.
    const h1 = await j("POST", "/devices/me/help", { profileSlot: 1, report: report(rows1) }, D);
    if (h1.status !== 201) throw new Error(`TV help start: HTTP ${h1.status} ${JSON.stringify(h1.body)}`);
    step(`TV: POST /devices/me/help (slot 1, a report with 2 rows and "${ADDON}" failing) → a six-character code (masked)`);
    step('member /help: TV page › "Help someone else\'s TV" › "Type a code"; "Code on the TV" a wrong code → refused');
    await m.goto("/tv");
    await m.getByRole("region", { name: "Help someone else's TV" }).getByRole("link", { name: "Type a code" }).click();
    await expect(m.getByRole("heading", { level: 1, name: "Help someone's TV" })).toBeVisible();
    const codeBox = m.getByRole("textbox", { name: "Code on the TV" });
    await proof("join-form", m);
    const wrong = h1.body.code.replace(/-/g, "") === "ZZZ999" ? "ZZZ998" : "ZZZ999";
    await codeBox.fill(wrong);
    await m.getByRole("button", { name: "Start helping" }).click();
    const err = m.getByRole("alert").filter({ hasText: /.+/ });
    await expect(err).toBeVisible({ timeout: 10000 });
    step(`  "${(await err.innerText()).trim()}"`);
    step(`the right code → "Start helping" → "Helping ${TV} · Default"`);
    await codeBox.fill(h1.body.code.toLowerCase().replace("-", " "));
    await m.getByRole("button", { name: "Start helping" }).click();
    await expect(m.getByRole("heading", { level: 1, name: `Helping ${TV} · Default` })).toBeVisible({ timeout: 15000 });
    await expect(m.getByText(/^\d+ minutes left\. Changes reach the TV within a few seconds\./)).toBeVisible();
    const checked = m.getByRole("list", { name: "What the TV checked" }).getByRole("listitem");
    // Title and detail are separate elements with no space between in textContent.
    const squash = (a) => a.map((t) => t.replace(/\s+/g, ""));
    const rowsNow = async () => squash(await checked.allTextContents());
    await expect.poll(rowsNow).toEqual(squash(["Good: Network Connected", `Needs a look: Addons ${ADDON} isn't answering`]));
    await expect(m.getByText("Fetch 9.9.9 on the TV")).toBeVisible();
    const tvSees = await j("GET", "/devices/me/help", null, D);
    step(`TV: GET /devices/me/help → helper ${JSON.stringify(tvSees.body.session?.helper)}`);
    if (tvSees.body.session?.helper?.name !== MEMBER) throw new Error("the TV doesn't see the helper");
    const during = await reach();
    step(`member's /api GET of the admin's Default settings, during help: HTTP ${during}`);
    if (during !== 200) throw new Error("the helper can't reach the helped profile");
    await proof("helping", m);

    // 2. Fix things: the failing addon, a setting.
    step(`Addons: "${ADDON}" "Not answering — turn it off" → "Turn ${ADDON} off"`);
    const addons = m.getByRole("region", { name: "Addons" });
    await expect(addons).toContainText("Not answering — turn it off");
    await addons.getByRole("button", { name: `Turn ${ADDON} off` }).click();
    await expect(addons.getByRole("switch", { name: `${ADDON} on` })).not.toBeChecked({ timeout: 10000 });
    const enabled = (await api("GET", `/profiles/${pid}/addons`)).body.addons.find((a) => a.name === ADDON)?.enabled;
    step(`API: the admin's "${ADDON}" enabled = ${enabled}`);
    if (enabled !== false) throw new Error("addon not turned off");

    step('Settings (Playback): "Try the next stream when one fails" off → "Save settings"');
    const settings = m.getByRole("region", { name: "Settings" });
    await settings.getByRole("switch", { name: /^Try the next stream when one fails/ }).uncheck();
    await settings.getByRole("button", { name: "Save settings" }).click();
    await expect.poll(async () => (await api("GET", `/profiles/${pid}/settings/tv`)).body.settings?.features?.player_settings?.stream_auto_play_next_source_on_failure?.value, { timeout: 10000 }).toBe(false);
    step("API: the admin's stream_auto_play_next_source_on_failure = false");

    // 3. The TV sends a new report.
    step('TV: PUT /devices/me/help/report with a new report → the page shows it within a poll (10 s)');
    const upd = await j("PUT", "/devices/me/help/report", { report: report([{ key: "network", tone: "good", title: "Network", detail: "Connected" }, { key: "addons", tone: "good", title: "Addons", detail: "All answering" }]) }, D);
    step(`  TV: PUT /devices/me/help/report: HTTP ${upd.status} ${upd.status >= 300 ? JSON.stringify(upd.body) : ""}`);
    if (upd.status !== 204) throw new Error("the TV's report update was refused");
    await expect.poll(rowsNow, { timeout: 20000 }).toEqual(squash(["Good: Network Connected", "Good: Addons All answering"]));

    // 4. Copy my setup.
    const mpid = (await (await m.request.get("/api/profiles", { headers: { "X-Fetch-Client": "web" } })).json()).profiles[0].id;
    const MH = { "X-Fetch-Client": "web", "x-profile-id": mpid };
    const mtv = await (await m.request.get(`/api/profiles/${mpid}/settings/tv`, { headers: MH })).json();
    const mput = await m.request.put(`/api/profiles/${mpid}/settings/tv`, { headers: { ...MH, "content-type": "application/json", "if-match": `"${mtv.version}"` }, data: { settings: { version: 1, features: { player_settings: { seek_forward_seconds: { type: "int", value: 90 } } } } } });
    if (mput.status() !== 200) throw new Error(`precondition: member's own settings PUT HTTP ${mput.status()}`);
    step(`"Copy from" = the member's own profile (Skip forward 90 s, set through its own session; no addons) → "Copy my setup" → "Replace Default's setup?" → "Replace their setup"`);
    await m.reload();
    await expect(m.getByRole("heading", { level: 1, name: `Helping ${TV} · Default` })).toBeVisible({ timeout: 15000 });
    // With one profile of the helper's own it is already chosen; pick it by name either way.
    await m.getByLabel("Copy from").selectOption({ label: MEMBER });
    await m.getByRole("button", { name: "Copy my setup" }).click();
    const replace = m.getByRole("alertdialog", { name: "Replace Default's setup?" }).or(m.getByRole("group", { name: "Replace Default's setup?" }));
    await expect(replace).toContainText(`This replaces every addon and TV setting Default has on ${TV} with yours from`);
    await replace.getByRole("button", { name: "Replace their setup" }).click();
    await expect.poll(async () => (await api("GET", `/profiles/${pid}/settings/tv`)).body.settings?.features?.player_settings?.seek_forward_seconds?.value, { timeout: 15000 }).toBe(90);
    const left = (await api("GET", `/profiles/${pid}/addons`)).body.addons.map((a) => a.name);
    step(`API: the admin's Default now has seek_forward_seconds 90 and addons ${JSON.stringify(left)}`);
    if (left.length !== 0) throw new Error("copying the helper's setup (no addons) should leave none");
    await maskCode();
    await proof("copied", m);

    // 5. Leave.
    step(`"Leave" → "Stop helping?" → "Stop helping" → "You stopped helping ${TV}."; the TV sees no helper`);
    await m.getByRole("button", { name: "Leave" }).click();
    const stop = m.getByRole("alertdialog", { name: "Stop helping?" }).or(m.getByRole("group", { name: "Stop helping?" }));
    await expect(stop).toBeVisible();
    await maskCode();
    await proof("leave-confirm", m);
    await stop.getByRole("button", { name: "Stop helping" }).click();
    await expect(m.getByText(`You stopped helping ${TV}.`)).toBeVisible({ timeout: 10000 });
    await proof("left", m);
    const afterLeave = await j("GET", "/devices/me/help", null, D);
    step(`TV: GET /devices/me/help → ${JSON.stringify(afterLeave.body)}; member's /api reach: HTTP ${await reach()}`);
    if (afterLeave.body.session) throw new Error("the session is still open on the TV's side");

    // 6. A second session, ended by the TV.
    step(`TV asks again; member joins; TV: DELETE /devices/me/help (Stop) → "${TV} ended help. Ask them to press Get help again if there's more to fix."`);
    const h2 = await j("POST", "/devices/me/help", { profileSlot: 1, report: report(rows1) }, D);
    await m.goto("/help");
    await codeBox.fill(h2.body.code);
    await m.getByRole("button", { name: "Start helping" }).click();
    await expect(m.getByRole("heading", { level: 1, name: `Helping ${TV} · Default` })).toBeVisible({ timeout: 15000 });
    const stopped = await j("DELETE", "/devices/me/help", null, D);
    const seen = await j("GET", "/devices/me/help", null, D);
    step(`  TV: DELETE /devices/me/help: HTTP ${stopped.status}; then GET → ${JSON.stringify(seen.body)}`);
    await expect(m.getByText(`${TV} ended help. Ask them to press Get help again if there's more to fix.`)).toBeVisible({ timeout: 25000 });
    const after = await reach();
    step(`member's /api GET of the admin's Default settings, after: HTTP ${after}`);
    if (after < 400) throw new Error("the helper still reaches the profile after help ended");
    await proof("ended-by-tv", m);
  } catch (e) {
    // The run's own failure proof is of the admin's page: take the helper's.
    await maskCode().catch(() => {});
    await proof("helper-at-failure", m).catch(() => {});
    throw e;
  } finally {
    await mctx.close().catch(() => {});
    if (deviceId) await tidy(`sign out ${TV}`, async () => { await must("DELETE", `/devices/${deviceId}`); });
    if (memberMade) await tidy(`delete member ${MEMBER}`, async () => {
      const accs = (await must("GET", "/auth/accounts")).body?.accounts;
      if (!Array.isArray(accs)) throw new Error("GET /auth/accounts has no accounts list");
      const id = accs.find((x) => x.username === MEMBER)?.id;
      if (id) await must("DELETE", `/auth/accounts/${id}`);
      return id ? "deleted" : "already gone";
    });
    await tidy("Default's addons removed", async () => {
      const list = (await must("GET", `/profiles/${pid}/addons`)).body?.addons;
      if (!Array.isArray(list)) throw new Error("no addons list");
      for (const a of list) await must("DELETE", `/profiles/${pid}/addons/${a.id}`);
      return `${list.length} removed`;
    });
    await tidy("Default's settings/tv restored", async () => {
      const cur = (await must("GET", `/profiles/${pid}/settings/tv`)).body;
      const r = await j("PUT", `/profiles/${pid}/settings/tv`, { settings: tv0.settings }, { ...ADMIN, "if-match": `"${cur.version}"` });
      if (r.status >= 300) throw new Error(`PUT settings/tv → HTTP ${r.status}`);
      return `HTTP ${r.status}`;
    });
    await new Promise((ok) => server.close(ok));
  }
};
