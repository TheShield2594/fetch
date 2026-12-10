// TV › Addons: the Stremio addons a profile's TV uses. "Add this server's addon"
// (this stack's own Fetch addon), a third-party addon by its manifest address
// (wrong address, unreachable host and duplicate refused), reorder, turn off,
// replace its address, reload its manifest, remove with confirmation.
// The "third-party" addon is a tiny manifest server this journey starts on
// 127.0.0.1 (admin profiles may add loopback addons): addons are outside
// Fetch, so standing one in is the production boundary, not a mock of Fetch.
// Needs a seeded run and `web.cjs RUN_ID signin`. TMDB is not needed.
const http = require("http");

const ADDON = "Verify Addon";
const manifest = (version, catalogs) => ({
  id: "org.fetchverify.addon",
  version,
  name: ADDON,
  description: "A stand-in third-party addon for the verify-fetch-web journey.",
  resources: ["catalog"],
  types: ["movie"],
  idPrefixes: ["tt"],
  catalogs: Array.from({ length: catalogs }, (_, i) => ({ type: "movie", id: `verify-${i + 1}`, name: `Verify Picks ${i + 1}` })),
});

module.exports = async ({ page, proof, api, step, expect }) => {
  // The stand-in addon: /v1 and /v2 manifests; v2's catalog count can change to test Reload.
  let v2Catalogs = 2;
  const server = http.createServer((req, res) => {
    const body = req.url === "/v1/manifest.json" ? manifest("1.0.0", 1) : req.url === "/v2/manifest.json" ? manifest("2.0.0", v2Catalogs) : null;
    res.writeHead(body ? 200 : 404, { "content-type": "application/json", "access-control-allow-origin": "*" });
    res.end(JSON.stringify(body ?? { error: "not found" }));
  });
  await new Promise((ok) => server.listen(0, "127.0.0.1", ok));
  const base = `http://127.0.0.1:${server.address().port}`;
  step(`stand-in addon "${ADDON}" served at ${base}/v1/manifest.json and /v2/manifest.json`);

  const pid = (await api("GET", "/profiles")).body.profiles.find((p) => p.name === "Default")?.id;
  const addonsPath = `/profiles/${pid}/addons`;
  const installed = async () => (await api("GET", addonsPath)).body.addons;
  if ((await installed()).length) throw new Error(`precondition: Default's TV already has ${(await installed()).length} addon(s); this journey starts from none`);

  const list = page.getByRole("list", { name: "Installed addons" });
  const row = (name) => list.getByRole("listitem").filter({ has: page.getByRole("switch", { name: `${name} enabled`, exact: true }) });
  const urlBox = page.getByRole("textbox", { name: "Manifest address" });
  const addBtn = page.getByRole("button", { name: "Add addon", exact: true });
  const addError = page.getByRole("alert").filter({ hasText: /.+/ });
  // The Fetch addon's "Configure Fetch" link holds the profile's signed addon key: mask it before a proof.
  const shot = async (name) => {
    await page.evaluate(() => document.querySelectorAll('a[href*="/addon/u/"]').forEach((a) => { a.href = a.href.replace(/\/addon\/u\/([^/]+)\/[^/]+\//, "/addon/u/$1/[masked]/"); }));
    await proof(name, page);
  };

  try {
    step("open /tv?section=tv-addons: \"No addons yet. Add one by its manifest address below.\"");
    await page.goto("/tv?section=tv-addons");
    await expect(page.getByText("No addons yet. Add one by its manifest address below.")).toBeVisible({ timeout: 15000 });
    await expect(addBtn).toBeDisabled();

    // 1. This server's own addon.
    step('"Add this server\'s addon" → "Fetch" listed; the button goes');
    await page.getByRole("button", { name: "Add this server's addon" }).click();
    await expect(row("Fetch")).toBeVisible({ timeout: 15000 });
    await expect(row("Fetch")).toContainText(/v0\.\d+\.\d+/);
    await expect(row("Fetch")).toContainText(/catalog, meta · \d+ catalogs/);
    await expect(page.getByRole("button", { name: "Add this server's addon" })).toHaveCount(0);
    step(`Fetch row: "${(await row("Fetch").innerText()).replace(/\s+/g, " ").trim()}"`);

    // 2. Addresses the server refuses.
    for (const [what, url] of [["not a manifest address", `${base}/v1/`], ["no manifest there", `${base}/missing/manifest.json`], ["a host it may not fetch", "https://addon.invalid/manifest.json"]]) {
      await urlBox.fill(url);
      await addBtn.click();
      await expect(addError).toBeVisible({ timeout: 15000 });
      step(`"Manifest address" = ${what} → "Add addon" refused: "${(await addError.innerText()).trim()}"`);
      await urlBox.fill("");
      await expect(addError).toHaveCount(0);
    }

    // 3. A third-party addon, and the same one again.
    step(`"Manifest address" = ${base}/v1/manifest.json → "Add addon" → "${ADDON}" v1.0.0, 1 catalog, second in the list`);
    await urlBox.fill(`${base}/v1/manifest.json`);
    await addBtn.click();
    await expect(row(ADDON)).toContainText("v1.0.0", { timeout: 15000 });
    await expect(row(ADDON)).toContainText(`127.0.0.1:${server.address().port} · catalog · 1 catalog`);
    await expect(urlBox).toHaveValue("");
    step("the same address again → refused");
    await urlBox.fill(`${base}/v1/manifest.json`);
    await addBtn.click();
    await expect(addError).toHaveText(/That addon is already installed on this profile\./, { timeout: 15000 });
    await urlBox.fill("");
    await shot("two-addons");

    // 4. Order and on/off, saved at once.
    step(`"Move ${ADDON} up" → first; switch "${ADDON} enabled" off`);
    await row(ADDON).getByRole("button", { name: `Move ${ADDON} up` }).click();
    await expect(list.getByRole("listitem").first()).toContainText(ADDON);
    // The switch flips when the server answers (and is disabled while the move saves): click, then wait.
    await expect(row(ADDON).getByRole("switch", { name: `${ADDON} enabled` })).toBeEnabled();
    await row(ADDON).getByRole("switch", { name: `${ADDON} enabled` }).click();
    await expect(row(ADDON).getByRole("switch", { name: `${ADDON} enabled` })).not.toBeChecked();
    await expect.poll(async () => (await installed()).map((a) => `${a.name}${a.enabled ? "" : " (off)"}`).join(", ")).toBe(`${ADDON} (off), Fetch`);
    step(`GET ${addonsPath.replace(pid, "<id>")}: ${(await installed()).map((a) => `${a.position}. ${a.name} enabled ${a.enabled}`).join("; ")}`);
    await page.reload();
    await expect(list.getByRole("listitem").first()).toContainText(ADDON, { timeout: 15000 });
    await expect(row(ADDON).getByRole("switch", { name: `${ADDON} enabled` })).not.toBeChecked();
    step("reload: order and the switch kept");

    // 5. Replace the address (what "Reconfigure" does for a configurable addon).
    step(`"Replace ${ADDON}'s address" → "Paste the new install link" = /v2/manifest.json → "Update address"`);
    await row(ADDON).getByRole("button", { name: `Replace ${ADDON}'s address` }).click();
    await row(ADDON).getByRole("textbox", { name: "Paste the new install link" }).fill(`${base}/v2/manifest.json`);
    await row(ADDON).getByRole("button", { name: "Update address" }).click();
    await expect(page.getByText(`${ADDON} was updated`)).toBeVisible({ timeout: 15000 });
    await expect(row(ADDON)).toContainText("v2.0.0");
    await expect(row(ADDON)).toContainText("· 2 catalogs");
    let mine = (await installed()).find((a) => a.name === ADDON);
    step(`API: ${ADDON} manifestUrl …${mine.manifestUrl.slice(-17)}, version ${mine.version}, position ${mine.position}, enabled ${mine.enabled}`);
    if (!mine.manifestUrl.endsWith("/v2/manifest.json") || mine.position !== 0 || mine.enabled) throw new Error("replacing the address lost its place or state");

    // 6. Reload the manifest after the addon changed.
    v2Catalogs = 3;
    step(`the addon now offers 3 catalogs → "Reload ${ADDON}'s manifest" → "3 catalogs"`);
    await row(ADDON).getByRole("button", { name: `Reload ${ADDON}'s manifest` }).click();
    await expect(row(ADDON)).toContainText("· 3 catalogs", { timeout: 15000 });
    mine = (await installed()).find((a) => a.name === ADDON);
    if (mine.catalogs.length !== 3) throw new Error(`API still has ${mine.catalogs.length} catalogs`);
    await shot("replaced-and-reloaded");

    // 7. Remove, with the confirmation.
    step(`"Remove ${ADDON}" → alertdialog "Remove ${ADDON}?" → Cancel keeps it; again → "Remove addon"`);
    await row(ADDON).getByRole("button", { name: `Remove ${ADDON}` }).click();
    const confirm = page.getByRole("alertdialog", { name: `Remove ${ADDON}?` });
    await expect(confirm).toContainText("To get it back, you'd install it again from that page.");
    await confirm.getByRole("button", { name: "Cancel" }).click();
    await expect(row(ADDON)).toBeVisible();
    await row(ADDON).getByRole("button", { name: `Remove ${ADDON}` }).click();
    await page.getByRole("alertdialog", { name: `Remove ${ADDON}?` }).getByRole("button", { name: "Remove addon" }).click();
    await expect(row(ADDON)).toHaveCount(0);
    step('"Remove Fetch" → "Remove addon" → "No addons yet…", "Add this server\'s addon" back');
    await row("Fetch").getByRole("button", { name: "Remove Fetch" }).click();
    await page.getByRole("alertdialog", { name: "Remove Fetch?" }).getByRole("button", { name: "Remove addon" }).click();
    await expect(page.getByText("No addons yet. Add one by its manifest address below.")).toBeVisible();
    await expect(page.getByRole("button", { name: "Add this server's addon" })).toBeVisible();
    const left = await installed();
    step(`GET addons: ${left.length} left`);
    if (left.length) throw new Error("addons left after removing both");
    await shot("all-removed");
  } finally {
    for (const a of await installed().catch(() => [])) step(`cleanup: DELETE addon ${a.name}: HTTP ${(await api("DELETE", `${addonsPath}/${a.id}`)).status}`);
    await new Promise((ok) => server.close(ok));
  }
};
