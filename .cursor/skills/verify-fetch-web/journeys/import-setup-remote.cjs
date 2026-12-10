// Import setup from another Fetch website: two real stacks side by side. The
// "other website" (OTHER_RUN) shares an addon, a Home folder row and its TV
// settings through its own Share my setup page; this run (RUN) opens that link on
// Import setup, where its server asks the other server's API, shows "Shared from
// another Fetch website", and adds all three to Default. Bad links first: one
// pointing at a website that doesn't answer, and one at a server that answers
// with something else. Then the other website stops sharing and the link is
// refused here, while what was added stays. Checked against both APIs.
//
//   A=$(fetchctl up a$RANDOM); fetchctl seed $A; node web.cjs $A signin
//   B=$(fetchctl up b$RANDOM); fetchctl seed $B; node web.cjs $B signin
//   OTHER_RUN=$A node web.cjs $B run journeys/import-setup-remote.cjs
//
// The stand-in addon is served by this journey on 127.0.0.1 (see tv-addons.cjs);
// loopback is allowed because both accounts are their server's admin.
const fs = require("fs");
const http = require("http");
const path = require("path");

const LABEL = "Verify friend";
const ADDON = "Verify Addon";
const ROW = "Friend's studios";

const readEnv = (run) => {
  const f = path.join(process.env.FETCH_VERIFY_ROOT || "/tmp/fetch-verify", run, "run.env");
  if (!fs.existsSync(f)) throw new Error(`precondition: OTHER_RUN=${run} has no ${f}`);
  return Object.fromEntries(fs.readFileSync(f, "utf8").split("\n").filter(Boolean).map((l) => [l.slice(0, l.indexOf("=")), l.slice(l.indexOf("=") + 1)]));
};

module.exports = async ({ page, ctx, env, proof, api, step, expect }) => {
  const otherRun = process.env.OTHER_RUN;
  if (!otherRun || otherRun === env.RUN_ID) throw new Error("precondition: set OTHER_RUN to a second seeded, signed-in run (the other website)");
  const A = readEnv(otherRun);
  const statePath = path.join(A.RUN_DIR, "browser-state.json");
  if (!fs.existsSync(statePath)) throw new Error(`precondition: run web.cjs ${otherRun} signin first`);

  // Two stand-in servers: the addon, and a "website" that answers with the wrong thing.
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
  const junkBase = await serve((req, res) => { res.writeHead(200, { "content-type": "application/json" }); res.end(JSON.stringify({ hello: "not a setup" })); });
  const deadBase = await serve(() => {});
  const deadPort = new URL(deadBase).port;
  await new Promise((ok) => servers.pop().close(ok)); // closed: nothing answers there now

  const call = (E) => async (method, p, body, version) => {
    const r = await fetch(E.API_URL + p, { method, headers: { authorization: `Bearer ${E.API_TOKEN}`, ...(body ? { "content-type": "application/json" } : {}), ...(version !== undefined ? { "if-match": `"${version}"` } : {}) }, body: body ? JSON.stringify(body) : undefined });
    const t = await r.text();
    let j; try { j = JSON.parse(t); } catch { j = t; }
    return { status: r.status, body: j };
  };
  const apiA = call(A);
  const apiB = call(env);
  const only = async (fn, name) => {
    const ps = (await fn("GET", "/profiles")).body.profiles;
    if (ps.length !== 1) throw new Error(`precondition: ${name} should have only Default, found ${ps.map((p) => p.name).join(", ")}`);
    return ps[0].id;
  };
  const pa = await only(apiA, "the other website");
  const pb = await only(apiB, "this website");
  const PA = (r) => `/profiles/${pa}/${r}`;
  const PB = (r) => `/profiles/${pb}/${r}`;
  for (const [fn, P, n] of [[apiA, PA, "the other website"], [apiB, PB, "this website"]]) {
    if ((await fn("GET", P("addons"))).body.addons.length) throw new Error(`precondition: Default on ${n} already has addons`);
  }
  const keep = {};
  for (const [k, fn, P] of [["A", apiA, PA], ["B", apiB, PB]]) {
    keep[k] = { tv: (await fn("GET", P("settings/tv"))).body, col: (await fn("GET", P("collections"))).body };
  }

  // The other website's setup.
  const r1 = await apiA("POST", PA("addons"), { manifestUrl: `${addonBase}/manifest.json` });
  const r2 = await apiA("PUT", PA("settings/tv"), { settings: { version: 1, features: { player_settings: { seek_forward_seconds: { type: "int", value: 45 } } } } }, keep.A.tv.version);
  const row = { id: "verify-remote-row", title: ROW, folders: [{ id: "verify-remote-folder", title: "HBO shows", sources: [{ provider: "tmdb", tmdbSourceType: "NETWORK", tmdbId: 49, title: "HBO", mediaType: "TV", sortBy: "popularity.desc", filters: {} }] }] };
  const r3 = await apiA("PUT", PA("collections"), { collections: [row] }, keep.A.col.version);
  if (r1.status >= 300 || r2.status !== 200 || r3.status !== 200) throw new Error(`precondition on the other website: addon ${r1.status}, settings ${r2.status}, collections ${r3.status}`);
  step(`precondition (API, other website ${A.BASE_URL}): Default has "${ADDON}" (stand-in on ${addonBase}), Skip forward 45 s, folder row "${ROW}". This website ${env.BASE_URL}: Default with no addons`);

  const other = await ctx.browser().newContext({ storageState: statePath, viewport: { width: 1280, height: 860 } });
  const aPage = await other.newPage();
  aPage.on("console", (m) => { if (m.type() === "error") step(`console (other website): ${m.text().slice(0, 160)}`); });
  let shared = false;
  const maskLink = async (pg) => pg.evaluate(() => {
    document.querySelectorAll("input").forEach((el) => { if (/shared\/setup|[A-Z0-9]{4}-[A-Z0-9]{4}/.test(el.value)) el.value = "[masked]"; });
    document.querySelectorAll(".font-mono").forEach((el) => { el.textContent = "[masked]"; });
  });

  try {
    // 1. Share on the other website.
    step(`other website /share-setup: tick "${ADDON}", "${ROW}, 1 folder", "Include my TV settings"; Shared as "${LABEL}" → "Make link"`);
    await aPage.goto(`${A.BASE_URL}/share-setup`);
    await expect(aPage.getByText("No links are open.")).toBeVisible({ timeout: 20000 });
    const form = aPage.locator("form").filter({ has: aPage.getByRole("button", { name: "Make link" }) });
    for (const box of await form.getByRole("checkbox").all()) if (await box.isChecked()) await box.uncheck();
    await form.getByRole("checkbox", { name: new RegExp(`^${ADDON}`) }).check();
    await form.getByRole("checkbox", { name: `${ROW}, 1 folder` }).check();
    await form.getByRole("checkbox", { name: /^Include my TV settings/ }).check();
    await form.getByRole("textbox", { name: /^Shared as/ }).fill(LABEL);
    await form.getByRole("button", { name: "Make link" }).click();
    const ready = aPage.getByRole("status").filter({ hasText: "Your link is ready" });
    await expect(ready).toBeVisible({ timeout: 15000 });
    shared = true;
    const link = await ready.getByRole("textbox", { name: "Link to your setup" }).inputValue();
    const u = new URL(link);
    const code = u.pathname.split("/").pop();
    const apiParam = u.searchParams.get("api");
    step(`link ready: ${u.origin}/shared/setup/<code>?api=${apiParam} (the code is masked here and in proof)`);
    if (u.origin !== A.BASE_URL) throw new Error(`the link should point at the other website, got ${u.origin}`);
    await maskLink(aPage);
    await proof("other-website-link", aPage);

    // 2. Bad links on this website.
    const openLink = async (l) => {
      await page.getByRole("textbox", { name: "Link or code" }).fill(l);
      await page.getByRole("button", { name: "Open" }).click();
    };
    await page.goto("/import-setup");
    const alert = page.locator("form").getByRole("alert");
    step(`this website /import-setup: the link moved to a website that doesn't answer (127.0.0.1:${deadPort}) → refused`);
    await openLink(`http://127.0.0.1:${deadPort}/shared/setup/${code}`);
    await expect(alert).toHaveText(/That website didn't answer\. Check the link, or try again later\./, { timeout: 20000 });
    step(`the link with ?api= a server that answers something else (${junkBase}) → refused`);
    await openLink(`${A.BASE_URL}/shared/setup/${code}?api=${encodeURIComponent(junkBase + "/api")}`);
    await expect(alert).toHaveText(/That website answered, but not with a shared setup\./, { timeout: 20000 });

    // 3. The real link.
    step(`the real link → "Open" → "${LABEL}'s setup", "Shared from another Fetch website"`);
    await openLink(link);
    await expect(page.getByText(`${LABEL}'s setup`)).toBeVisible({ timeout: 20000 });
    await expect(page.getByText(/^Shared from another Fetch website · the link works until/)).toBeVisible();
    await expect(page.getByLabel("Add to")).toHaveValue(pb);
    await expect(page.getByText("Added beside your own folder rows. A row you already had from them is brought up to date.")).toBeVisible();
    const rowBox = page.getByRole("group", { name: "Home folders" }).getByRole("checkbox");
    await expect(rowBox).toBeEnabled();
    if (!(await rowBox.isChecked())) await rowBox.check();
    const addonCb = page.getByRole("group", { name: "Addons" }).getByRole("checkbox");
    if (!(await addonCb.isChecked())) await addonCb.check();
    await page.getByRole("checkbox", { name: /^Use their TV settings/ }).check();
    step(`"Add to" Default (the open profile, so the folder row can go too): "${ADDON}", "${ROW}" and "Use their TV settings" ticked`);
    await page.getByRole("textbox", { name: "Link or code" }).fill("[masked]");
    await proof("remote-review", page);
    await page.getByRole("button", { name: "Add", exact: true }).click();
    const done = page.getByText(/^Added .* to Default\./);
    await expect(done).toBeVisible({ timeout: 20000 });
    step(`"Add" → "${(await done.innerText()).trim()}"`);
    const bAddons = (await apiB("GET", PB("addons"))).body.addons.map((a) => a.name);
    const bSeek = (await apiB("GET", PB("settings/tv"))).body.settings?.features?.player_settings?.seek_forward_seconds?.value;
    const bRows = ((await apiB("GET", PB("collections"))).body.collections ?? []).map((c) => `${c.title} (${c.folders?.map((f) => f.title).join(", ")})`);
    step(`GET this website's Default: addons ${JSON.stringify(bAddons)}, seek_forward_seconds ${bSeek}, collections ${JSON.stringify(bRows)}`);
    if (bAddons.join() !== ADDON || bSeek !== 45 || !bRows.some((r) => r.startsWith(ROW) && r.includes("HBO shows"))) throw new Error("this website didn't get the addon, settings and folder row");
    await proof("remote-imported", page);

    // 4. The other website stops sharing.
    step('other website: "Stop sharing" → confirm → "No links are open."; this website: the link now refused');
    await aPage.goto(`${A.BASE_URL}/share-setup`);
    await aPage.getByRole("list", { name: "Open links" }).getByRole("listitem").filter({ hasText: LABEL }).getByRole("button", { name: "Stop sharing" }).click();
    await aPage.getByRole("alertdialog", { name: `Stop sharing ${LABEL}?` }).getByRole("button", { name: "Stop sharing" }).click();
    await expect(aPage.getByText("No links are open.")).toBeVisible({ timeout: 10000 });
    shared = false;
    await page.goto("/import-setup");
    await openLink(link);
    await expect(alert).toHaveText(/That link isn't one, or it was turned off or has run out\./, { timeout: 20000 });
    step(`refused: "${(await alert.innerText()).trim()}"; this website's Default keeps ${(await apiB("GET", PB("addons"))).body.addons.length} addon`);
  } finally {
    if (shared) {
      await aPage.goto(`${A.BASE_URL}/share-setup`).catch(() => {});
      const stops = aPage.getByRole("list", { name: "Open links" }).getByRole("button", { name: "Stop sharing" });
      await stops.first().waitFor({ timeout: 15000 }).catch(() => {});
      for (let n = await stops.count(); n > 0; n--) {
        await stops.first().click();
        await aPage.getByRole("alertdialog").getByRole("button", { name: "Stop sharing" }).click();
        await expect(stops).toHaveCount(n - 1, { timeout: 10000 });
      }
      step("cleanup: stopped the open link on the other website");
    }
    await other.close();
    for (const [k, fn, P] of [["A", apiA, PA], ["B", apiB, PB]]) {
      for (const a of (await fn("GET", P("addons"))).body.addons ?? []) await fn("DELETE", P(`addons/${a.id}`));
      const s = await fn("PUT", P("settings/tv"), { settings: keep[k].tv.settings }, (await fn("GET", P("settings/tv"))).body.version);
      const c = await fn("PUT", P("collections"), { collections: keep[k].col.collections ?? [] }, (await fn("GET", P("collections"))).body.version);
      step(`cleanup ${k === "A" ? "other website" : "this website"}: addons removed, settings/tv ${s.status}, collections ${c.status}`);
    }
    await Promise.all(servers.map((s) => new Promise((ok) => s.close(ok))));
  }
};
