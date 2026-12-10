// Settings › Data round trip: import watch history from CSV, download a JSON
// export, wipe the data, restore it from that file, and import it again to
// show nothing is duplicated. Needs a seeded run and `web.cjs RUN_ID signin`.
const fs = require("fs");
const path = require("path");
const SFX = Date.now().toString(36).slice(-5);
const LIST = `Backup ${SFX}`;
const MOVIE = "tt0111161";
// A random day, so re-runs on one stack don't hit the same-day duplicate rule.
const DAY = new Date(Date.UTC(2020 + (Date.now() % 5), Date.now() % 12, 1 + (Date.now() % 27), 20)).toISOString();

module.exports = async ({ page, env, proof, api, step, expect, outDir }) => {
  const files = path.join(outDir, "files");
  fs.mkdirSync(files, { recursive: true });
  const watched = async () => (await api("GET", `/watch/history?imdbId=${MOVIE}&limit=200`)).body.history.filter((h) => h.watchedAt === DAY.replace(/Z$/, ".000Z") || h.watchedAt === DAY);
  const findList = async () => ((await api("GET", "/lists")).body.lists ?? []).find((l) => l.name === LIST);

  // Precondition: a custom list holding one title (list UI is proven by lists.cjs;
  // adding titles in the UI needs TMDB).
  const made = await api("POST", "/lists", { name: LIST, kind: "custom" });
  const listId = made.body.list?.id;
  const item = await api("POST", `/lists/${listId}/items`, { type: "movie", imdbId: MOVIE, title: "The Shawshank Redemption" });
  if (made.status !== 201 || item.status !== 201) throw new Error(`precondition failed: list ${made.status}, item ${item.status}`);
  step(`precondition: list "${LIST}" holding ${MOVIE}, via API`);

  step("open /settings?section=data");
  await page.goto("/settings?section=data");
  const region = page.getByRole("region", { name: "Data" });
  await expect(region.getByRole("button", { name: "Download export" })).toBeVisible();

  // 1. CSV history import.
  const csv = path.join(files, "history.csv");
  fs.writeFileSync(csv, `imdbId,type,season,episode,watchedAt\n${MOVIE},movie,,,${DAY}\n`);
  step(`click "Import CSV history", choose history.csv (1 row: ${MOVIE} watched ${DAY}); "Import" in alertdialog "Import history.csv?"`);
  const [csvChooser] = await Promise.all([page.waitForEvent("filechooser"), region.getByRole("button", { name: "Import CSV history" }).click()]);
  await csvChooser.setFiles(csv);
  const csvDialog = page.getByRole("alertdialog", { name: "Import history.csv?" });
  await expect(csvDialog).toContainText("holds 1 row of watch history");
  await proof("csv-preview");
  await csvDialog.getByRole("button", { name: "Import", exact: true }).click();
  await expect(region.getByText("Imported 1 watch events (0 rows skipped)")).toBeVisible();
  await proof("csv-imported");
  step(`API /watch/history?imdbId=${MOVIE} has the ${DAY} watch: ${(await watched()).length === 1}`);
  if ((await watched()).length !== 1) throw new Error("CSV watch not stored");

  // 2. JSON export.
  step('click "Download export"');
  const [download] = await Promise.all([page.waitForEvent("download"), region.getByRole("button", { name: "Download export" }).click()]);
  const exportFile = path.join(files, download.suggestedFilename());
  await download.saveAs(exportFile);
  const exported = JSON.parse(fs.readFileSync(exportFile, "utf8"));
  const exList = exported.lists.find((l) => l.name === LIST);
  step(`downloaded ${download.suggestedFilename()} (kept in ${path.relative(env.EVIDENCE_DIR, exportFile)}): version ${exported.version}, ${exported.lists.length} lists, ${exported.watchEvents.length} watch events; "${LIST}" items = ${JSON.stringify(exList?.items?.map((i) => i.imdbId))}`);
  if (exported.version !== 2 || !exList || exList.items.length !== 1 || !exported.watchEvents.some((w) => w.imdbId === MOVIE)) throw new Error("export is missing the list, its title or the watch");

  // 3. Wipe: the list (API; its UI delete is lists.cjs) and the history (UI).
  await api("DELETE", `/lists/${listId}`);
  step(`deleted "${LIST}" via API; click "Clear watch history", then "Clear watch history" in alertdialog "Clear Default's watch history?"`);
  await region.getByRole("button", { name: "Clear watch history" }).click();
  await page.getByRole("alertdialog", { name: "Clear Default's watch history?" }).getByRole("button", { name: "Clear watch history" }).click();
  await expect.poll(async () => (await api("GET", "/watch/history?limit=1")).body.history.length).toBe(0);
  if (await findList()) throw new Error("list still there after delete");
  step("API: history empty, list gone");
  await proof("wiped");

  // 4. Restore from the export.
  const name = path.basename(exportFile);
  step(`click "Import JSON export", choose ${name}; "Import" in alertdialog "Import ${name}?"`);
  const [jsonChooser] = await Promise.all([page.waitForEvent("filechooser"), region.getByRole("button", { name: "Import JSON export" }).click()]);
  await jsonChooser.setFiles(exportFile);
  const jsonDialog = page.getByRole("alertdialog", { name: `Import ${name}?` });
  await expect(jsonDialog).toContainText(/holds \d+ lists/);
  await proof("json-preview");
  await jsonDialog.getByRole("button", { name: "Import", exact: true }).click();
  const result = region.getByText(/Imported \d+ watch events, \d+ list items/);
  await expect(result).toBeVisible({ timeout: 15000 });
  const restoredText = (await result.textContent()).trim();
  step(`result: "${restoredText}"`);
  await proof("json-restored");
  const [, events, items] = restoredText.match(/Imported (\d+) watch events, (\d+) list items/).map(Number);
  if (events < 1 || items < 1) throw new Error("restore imported nothing");
  const back = await findList();
  const backItems = back ? (await api("GET", `/lists/${back.id}/items`)).body : null;
  const backIds = (backItems?.items ?? backItems ?? []).map((i) => i.imdbId);
  step(`API: "${LIST}" restored = ${!!back} with ${JSON.stringify(backIds)}; ${DAY} watch restored = ${(await watched()).length === 1}`);
  if (!back || !backIds.includes(MOVIE) || (await watched()).length !== 1) throw new Error("restore did not bring back the list item and the watch");

  // 5. Same file again: nothing new is written. The message's watch-event count
  // is the file's readable events, not rows written (see Gotchas), so the proof
  // is the stored history and the list-item count, which is rows written.
  const before = (await api("GET", "/watch/history?limit=200")).body.history.length;
  step(`import ${name} again (history rows before: ${before})`);
  const [again] = await Promise.all([page.waitForEvent("filechooser"), region.getByRole("button", { name: "Import JSON export" }).click()]);
  await again.setFiles(exportFile);
  await page.getByRole("alertdialog", { name: `Import ${name}?` }).getByRole("button", { name: "Import", exact: true }).click();
  await expect(region.getByText(/Imported \d+ watch events, 0 list items/)).toBeVisible({ timeout: 15000 });
  step(`result: "${(await region.getByText(/Imported \d+ watch events/).textContent()).trim()}"`);
  await proof("json-reimport");
  const after = (await api("GET", "/watch/history?limit=200")).body.history;
  step(`API history rows after: ${after.length}; plays of the ${DAY} watch: ${JSON.stringify((await watched()).map((w) => w.plays))}`);
  if (after.length !== before || (await watched()).length !== 1 || (await watched())[0].plays !== 1) throw new Error("re-import duplicated history");
};
