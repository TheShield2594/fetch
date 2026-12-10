// The profile's Stremio addon: the manifest URL Settings shows answers through the
// addon service, and ticking a list under "My lists" adds that list's catalogs.
// Needs a seeded run and `web.cjs RUN_ID signin` first.
const NAME = `Addon list ${Date.now().toString(36)}`;
module.exports = async ({ page, env, proof, api, step, expect }) => {
  // The manifest URL carries the profile's signed key (anyone with it reads the addon): mask it before a proof.
  const shot = async (name) => {
    await page.evaluate(() => {
      const hide = (t) => t.replace(/(\/addon\/u\/[^/]+\/)[0-9a-f]{64}\//g, "$1[masked]/");
      document.querySelectorAll("code").forEach((el) => { el.textContent = hide(el.textContent); });
      document.querySelectorAll('a[href*="/addon/u/"]').forEach((a) => { a.href = hide(a.href); });
      document.querySelectorAll("input").forEach((el) => { if (el.value.includes("/addon/u/")) el.value = hide(el.value); });
    });
    await proof(name);
  };
  // Precondition: a custom list to expose (made through the API: the list UI is lists.cjs's job).
  const made = await api("POST", "/lists", { name: NAME, kind: "custom" });
  if (made.status !== 201 && made.status !== 200) throw new Error(`precondition list: ${made.status} ${JSON.stringify(made.body)}`);
  step(`precondition: custom list "${NAME}" via API`);

  step("open /settings?section=addon");
  await page.goto("/settings?section=addon");
  const region = page.getByRole("region", { name: "Stremio addon" });
  await expect(region).toBeVisible();
  const manifestUrl = (await region.locator("code").first().textContent()).trim();
  step(`manifest URL shown: ${manifestUrl.replace(/\/[0-9a-f]{64}\//, "/<key>/")}`);
  if (!/\/addon\/u\/[0-9a-f-]{36}\/[0-9a-f]{64}\/manifest\.json$/.test(manifestUrl)) throw new Error("unexpected manifest URL shape");
  await shot("addon-section");

  // What Stremio does: GET the manifest URL (through the website's /addon proxy to the addon service).
  const get = async () => { const r = await fetch(manifestUrl.replace(/^https?:\/\/[^/]+/, env.BASE_URL)); return { status: r.status, json: await r.json() }; };
  const before = await get();
  step(`GET manifest: HTTP ${before.status}, id ${before.json.id}, ${before.json.catalogs.length} catalogs`);
  if (before.status !== 200 || !Array.isArray(before.json.catalogs)) throw new Error("manifest not served");
  if (before.json.catalogs.some((c) => c.name?.includes(NAME))) throw new Error("list catalog present before ticking it");

  step(`tick "My lists" → "${NAME}" (saves automatically)`);
  const box = region.getByRole("checkbox", { name: NAME });
  await box.check();
  await expect(box).toBeChecked();
  await page.waitForLoadState("networkidle");
  await page.reload();
  await expect(page.getByRole("region", { name: "Stremio addon" }).getByRole("checkbox", { name: NAME })).toBeChecked();
  await shot("list-ticked-after-reload");

  // The manifest is cached ~60s by the addon service (see Gotchas); poll up to 90s.
  let after;
  for (let i = 0; i < 18; i++) {
    after = await get();
    if (after.json.catalogs.some((c) => c.name?.includes(NAME))) break;
    await new Promise((r) => setTimeout(r, 5000));
  }
  const listCatalogs = after.json.catalogs.filter((c) => c.name?.includes(NAME)).map((c) => `${c.type}:${c.id}`);
  step(`GET manifest again: catalogs for the list = ${JSON.stringify(listCatalogs)}`);
  if (listCatalogs.length === 0) throw new Error("ticked list never appeared in the manifest");

  const [type, id] = listCatalogs[0].split(":");
  const catUrl = manifestUrl.replace(/manifest\.json$/, `catalog/${type}/${encodeURIComponent(id)}.json`).replace(/^https?:\/\/[^/]+/, env.BASE_URL);
  const cat = await fetch(catUrl);
  const catJson = await cat.json();
  step(`GET catalog ${type}/${id}: HTTP ${cat.status}, metas=${JSON.stringify(catJson.metas)}`);
  if (cat.status !== 200 || !Array.isArray(catJson.metas)) throw new Error("catalog did not answer with metas");
};
