// TV › Home folders: build a folder row in the editor (row settings, two folders,
// a source from your own list and one from a TMDB network), save, reload, move a
// folder, remove one and Undo, Discard; then Share the row as a link, delete it,
// and bring it back with Import › Link (without the own-list folder, which a
// share leaves out). Checked against GET /collections.
// Needs a seeded run and `web.cjs RUN_ID signin`. TMDB is not needed: no source
// here is previewed against TMDB to pass (the folder editor's preview may 503).
const ROW = "Weekend picks";
const MINE = "From my watchlist";
const NET = "Netflix shows";

module.exports = async ({ page, env, proof, api, step, expect }) => {
  const hf = page.getByRole("region", { name: "Home folders" });
  const bar = hf.getByRole("status").filter({ hasText: /^(Saved|Unsaved changes)$/ });
  const save = async () => {
    await hf.getByRole("button", { name: "Save", exact: true }).click();
    await expect(bar).toHaveText("Saved", { timeout: 10000 });
  };
  const saved = async () => (await api("GET", "/collections")).body;
  const folderTile = (title) => hf.getByRole("button", { name: new RegExp(`^${title}, in `) });
  const addSource = async (folder, pick) => {
    const ed = hf.getByRole("group", { name: `Editing folder ${folder}` });
    await ed.getByRole("button", { name: "Add source" }).click();
    await pick(ed);
    await ed.getByRole("button", { name: "Add source" }).click();
    await expect(ed.getByRole("list", { name: `Sources in ${folder}` }).getByRole("listitem")).not.toHaveCount(0);
  };
  const before = await saved();
  if ((before.collections ?? []).length) throw new Error(`precondition: Default already has ${before.collections.length} folder row(s); this journey starts from none`);
  let shared = false;
  // /setup-shares wants the browser's session, not the API token: stop links in the UI.
  const stopShares = async () => {
    await page.goto("/share-setup");
    const open = page.getByRole("list", { name: "Open links" });
    await expect(open.or(page.getByText("No links are open."))).toBeVisible({ timeout: 15000 });
    let n = 0;
    while (await open.isVisible() && await open.getByRole("listitem").count()) {
      const item = open.getByRole("listitem").first();
      await item.getByRole("button", { name: "Stop sharing" }).click();
      await item.getByRole("alertdialog").getByRole("button", { name: "Stop sharing" }).click();
      await expect(page.getByRole("listitem").filter({ has: page.getByRole("alertdialog") })).toHaveCount(0, { timeout: 10000 });
      n++;
    }
    await expect(page.getByText("No links are open.")).toBeVisible();
    return n;
  };

  try {
    step("open /tv?section=home-folders: region \"Home folders\", \"No folder rows yet\"");
    await page.goto("/tv?section=home-folders");
    await expect(hf.getByText("No folder rows yet")).toBeVisible({ timeout: 15000 });
    await expect(bar).toHaveText("Saved");

    // 1. A row and its settings.
    step(`"New folder row" → row settings: "Folder row title" = "${ROW}", "Layout on the TV" Rows, "Pin to the top of Home" on`);
    await hf.getByRole("toolbar", { name: "Home folders" }).getByRole("button", { name: "New folder row" }).click();
    const rs = hf.getByRole("group", { name: "Settings for New folder row" });
    await rs.getByRole("textbox", { name: "Folder row title" }).fill(ROW);
    const rsNamed = hf.getByRole("group", { name: `Settings for ${ROW}` });
    await rsNamed.getByRole("group", { name: "Layout on the TV" }).getByRole("button", { name: "Rows", exact: true }).click();
    await rsNamed.getByRole("switch", { name: "Pin to the top of Home" }).check();
    await expect(bar).toHaveText("Unsaved changes");
    await rsNamed.getByRole("button", { name: "Close row settings" }).click();

    // 2. Two folders, each with a source.
    const rowItem = hf.getByRole("list", { name: "Folder rows, as they appear on Home" }).getByRole("listitem").filter({ has: page.getByRole("list", { name: `Folders in ${ROW}` }) });
    step(`the row starts with one folder, "New folder": open it → "Folder title" = "${MINE}", tiles "Wide"; "Add source" › "Your list" › List Watchlist › "Add source"`);
    await expect(rowItem.getByRole("list", { name: `Folders in ${ROW}` }).getByRole("listitem")).toHaveCount(2);
    await folderTile("New folder").click();
    await hf.getByRole("group", { name: "Editing folder New folder" }).getByRole("textbox", { name: "Folder title" }).fill(MINE);
    const ed1 = hf.getByRole("group", { name: `Editing folder ${MINE}` });
    await ed1.getByRole("group", { name: `Tiles in ${MINE}` }).getByRole("button", { name: "Wide" }).click();
    await addSource(MINE, async (ed) => {
      await ed.getByRole("group", { name: "Source" }).getByRole("button", { name: "Your list" }).click();
      await expect(ed.getByRole("combobox", { name: "List", exact: true })).toContainText("Watchlist");
    });
    await expect(ed1.getByRole("list", { name: `Sources in ${MINE}` })).toContainText("Watchlist");
    await ed1.getByRole("button", { name: "Close folder" }).click();

    step(`"Folder" → "${NET}"; "Add source" › "TMDB" › From "TV network" › Network Netflix › "Add source"`);
    await rowItem.getByRole("button", { name: "Folder", exact: true }).click();
    await hf.getByRole("group", { name: "Editing folder New folder" }).getByRole("textbox", { name: "Folder title" }).fill(NET);
    await addSource(NET, async (ed) => {
      await ed.getByRole("group", { name: "Source" }).getByRole("button", { name: "TMDB" }).click();
      await ed.getByRole("combobox", { name: "From", exact: true }).selectOption({ label: "TV network" });
      await ed.getByRole("combobox", { name: "Network", exact: true }).selectOption({ label: "Netflix" });
    });
    await hf.getByRole("group", { name: `Editing folder ${NET}` }).getByRole("button", { name: "Close folder" }).click();
    await expect(folderTile(MINE)).toHaveAccessibleName(`${MINE}, in ${ROW}. 1 source. Alt and the arrow keys move it.`);
    await expect(rowItem).toContainText("2 folders · opens as rows · pinned to the top");
    await proof("row-built", page);

    step('"Save" → status "Saved", toast "Home folders saved"');
    await save();
    await expect(page.getByText("Home folders saved")).toBeVisible();
    let doc = await saved();
    const row = doc.collections?.[0];
    const summary = row && `${row.title}: viewMode ${row.viewMode}, pinToTop ${row.pinToTop}; folders ${row.folders.map((f) => `${f.title} [${f.tileShape ?? "POSTER"}] ← ${f.sources.map((s) => `${s.provider}${s.tmdbSourceType ? `/${s.tmdbSourceType} ${s.tmdbId}` : ""} "${s.title}"`).join(", ")}`).join("; ")}`;
    step(`GET /collections (version ${doc.version}): ${summary}`);
    if (!row || row.title !== ROW || row.viewMode !== "ROWS" || !row.pinToTop || row.folders.map((f) => f.title).join() !== `${MINE},${NET}`
      || row.folders[0].tileShape !== "LANDSCAPE" || row.folders[0].sources[0]?.provider !== "fetch"
      || row.folders[1].sources[0]?.tmdbSourceType !== "NETWORK" || row.folders[1].sources[0]?.tmdbId !== 213) throw new Error("saved document is not what was built");

    step("reload: the row and both folders are still there");
    await page.reload();
    await expect(folderTile(NET)).toBeVisible({ timeout: 15000 });
    await expect(bar).toHaveText("Saved");

    // 3. Move, remove + Undo, Discard.
    step(`open "${MINE}" → "Move ${MINE} right" → "2 of 2"; Save`);
    await folderTile(MINE).click();
    const ed1b = hf.getByRole("group", { name: `Editing folder ${MINE}` });
    await ed1b.getByRole("button", { name: `Move ${MINE} right` }).click();
    await expect(ed1b).toContainText("2 of 2");
    await save();
    doc = await saved();
    step(`GET /collections folder order: ${doc.collections[0].folders.map((f) => f.title).join(", ")}`);
    if (doc.collections[0].folders[0].title !== NET) throw new Error("move not saved");

    step(`"Remove folder ${MINE}" → toast "Removed ${MINE}" → "Undo" brings it back; remove again → "Discard"`);
    await ed1b.getByRole("button", { name: `Remove folder ${MINE}` }).click();
    await expect(folderTile(MINE)).toHaveCount(0);
    await page.getByRole("button", { name: "Undo" }).click();
    await expect(folderTile(MINE)).toBeVisible();
    await folderTile(MINE).click();
    await hf.getByRole("group", { name: `Editing folder ${MINE}` }).getByRole("button", { name: `Remove folder ${MINE}` }).click();
    await expect(bar).toHaveText("Unsaved changes");
    await hf.getByRole("button", { name: "Discard" }).click();
    await expect(bar).toHaveText("Saved");
    await expect(folderTile(MINE)).toBeVisible();
    if ((await saved()).collections[0].folders.length !== 2) throw new Error("Discard changed the saved document");

    // 4. Share as a link, delete, import it back.
    step('"Share" → "Folder rows to share"; note: 1 source from your own lists is left out → "Create link": "Share link" and a code (masked in proof)');
    await hf.getByRole("toolbar", { name: "Home folders" }).getByRole("button", { name: "Share" }).click();
    const share = hf.getByRole("region", { name: "Share Home folders" });
    await expect(share.getByRole("list", { name: "Folder rows to share" }).getByRole("checkbox")).toBeChecked();
    // Own-list sources are private: the share drops them, and the folder they leave empty.
    await expect(share).toContainText("1 source reads from your own lists, which only you can see. It's left out, with any folder left empty.");
    await share.getByRole("button", { name: "Create link" }).click();
    const linkBox = share.getByRole("textbox", { name: "Share link" });
    await expect(linkBox).toHaveValue(/^https?:\/\//, { timeout: 10000 });
    const link = await linkBox.inputValue();
    shared = true;
    await page.evaluate(() => {
      document.querySelectorAll('section[aria-label="Share Home folders"] input').forEach((el) => { el.value = "[masked]"; });
      document.querySelectorAll('section[aria-label="Share Home folders"] .font-mono').forEach((el) => { el.textContent = "[masked]"; });
    });
    await proof("share-link", page);
    await share.getByRole("button", { name: /^Close/ }).click();

    step(`row settings › "Delete row" → toast "Deleted ${ROW}"; Save → "No folder rows yet"`);
    await rowItem.getByRole("button", { name: `Settings for ${ROW}` }).click();
    await hf.getByRole("group", { name: `Settings for ${ROW}` }).getByRole("button", { name: "Delete row" }).click();
    await expect(page.getByText(`Deleted ${ROW}`)).toBeVisible();
    await save();
    await expect(hf.getByText("No folder rows yet")).toBeVisible();
    if ((await saved()).collections.length !== 0) throw new Error("row not deleted on the server");

    step('"Import" › "Import from" Link › "Link or code" = the share link (not recorded) → "Open" → "Import 1 row" → Save');
    await hf.getByRole("toolbar", { name: "Home folders" }).getByRole("button", { name: "Import" }).click();
    const imp = hf.getByRole("region", { name: "Import Home folders" });
    await imp.getByRole("group", { name: "Import from" }).getByRole("button", { name: "Link" }).click();
    await imp.getByRole("textbox", { name: "Link or code" }).fill(link);
    await imp.getByRole("button", { name: "Open" }).click();
    const choices = imp.getByRole("list", { name: "Folder rows to import" });
    await expect(choices).toContainText(ROW, { timeout: 10000 });
    await imp.getByRole("textbox", { name: "Link or code" }).fill("[masked]");
    await proof("import-preview", page);
    await imp.getByRole("button", { name: "Import 1 row" }).click();
    await expect(folderTile(NET)).toBeVisible();
    await expect(folderTile(MINE)).toHaveCount(0);
    await save();
    doc = await saved();
    const back = doc.collections[0];
    step(`GET /collections after import: ${back?.title}: ${back?.folders.map((f) => `${f.title} ← ${f.sources.map((s) => s.provider).join(",")}`).join("; ")}`);
    if (!back || back.title !== ROW || back.folders.map((f) => f.title).join() !== NET || back.viewMode !== "ROWS" || !back.pinToTop) throw new Error(`import should bring back the row with only "${NET}" (the own-list folder is not shared)`);
    await proof("imported", page);

    // 5. Stop the link.
    step('"Share my setup" (/share-setup, linked from the share panel): "Open links" › "Stop sharing" → "Stop sharing …?" → "Stop sharing" → "No links are open."');
    const stopped = await stopShares();
    shared = false;
    await proof("link-stopped", page);
    step(`stopped ${stopped} link(s); Import › Link with the same link now:`);
    await page.goto("/tv?section=home-folders");
    await hf.getByRole("toolbar", { name: "Home folders" }).getByRole("button", { name: "Import" }).click();
    await imp.getByRole("group", { name: "Import from" }).getByRole("button", { name: "Link" }).click();
    await imp.getByRole("textbox", { name: "Link or code" }).fill(link);
    await imp.getByRole("button", { name: "Open" }).click();
    const dead = imp.getByRole("alert");
    await expect(dead).toBeVisible({ timeout: 10000 });
    step(`refused: "${(await dead.innerText()).trim()}"`);
    await expect(imp.getByRole("list", { name: "Folder rows to import" })).toHaveCount(0);
  } finally {
    if (shared) step(`cleanup: stopped ${await stopShares().catch((e) => `? (${e.message.split("\n")[0]})`)} share link(s) on /share-setup`);
    const doc = await saved();
    if (doc.collections?.length) {
      // Saved with If-Match, as the editor does; api() sends no extra headers.
      const put = await fetch(`${env.API_URL}/collections`, { method: "PUT", headers: { authorization: `Bearer ${env.API_TOKEN}`, "content-type": "application/json", "if-match": `"${doc.version}"` }, body: JSON.stringify({ collections: [] }) });
      step(`cleanup: PUT /collections [] : HTTP ${put.status}`);
    }
  }
};
