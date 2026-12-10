// Settings › Data › "Import from another tracker", IMDb and Simkl. Both carry
// IMDb ids, so no TMDB is involved. IMDb ratings → ratings; IMDb watchlist →
// the Watchlist; an IMDb list → a new custom list named in the form; Simkl →
// watch history and ratings. Rows that can't be used are skipped and counted, and
// a file that isn't the chosen export is refused.
// Needs a seeded run and `web.cjs RUN_ID signin`. Undoes what it imported.
const fs = require("fs");
const path = require("path");
const SFX = Date.now().toString(36).slice(-5);
const LIST = `IMDb picks ${SFX}`;
const OLDBOY = { type: "movie", imdbId: "tt0364569", name: "Oldboy" };
const WIRE = { type: "series", imdbId: "tt0306414", name: "The Wire" };
const MOON = { type: "movie", imdbId: "tt1182345", name: "Moon" };
const DARK = { type: "series", imdbId: "tt5753856", name: "Dark" };
const PADDINGTON = { type: "movie", imdbId: "tt4468740", name: "Paddington 2" };
const SUNRISE = { type: "movie", imdbId: "tt0112471", name: "Before Sunrise" };
const FARGO = { type: "series", imdbId: "tt2802850", name: "Fargo" };

module.exports = async ({ page, proof, api, step, expect, outDir }) => {
  const files = path.join(outDir, "files");
  fs.mkdirSync(files, { recursive: true });
  const write = (name, text) => { const p = path.join(files, name); fs.writeFileSync(p, text); return p; };
  const rating = async (t) => { const r = await api("GET", `/ratings/${t.type}/${t.imdbId}`); return r.status === 200 ? r.body.rating : null; };
  const plays = async (t) => (await api("GET", `/watch/history?imdbId=${t.imdbId}&limit=200`)).body.history ?? [];
  const allLists = async () => { const b = (await api("GET", "/lists")).body; return b.lists ?? b; };
  const watchlist = (await allLists()).find((l) => l.kind === "watchlist");
  const itemsOf = async (listId) => ((await api("GET", `/lists/${listId}/items`)).body.items ?? []).map((i) => i.imdbId);

  // Precondition: nothing of these titles on the profile, so what the imports add is unambiguous.
  for (const t of [OLDBOY, WIRE, SUNRISE]) if (await rating(t)) throw new Error(`precondition: ${t.name} already rated`);
  for (const t of [SUNRISE, FARGO]) if ((await plays(t)).length) throw new Error(`precondition: ${t.name} already has plays`);
  const onWl = await itemsOf(watchlist.id);
  for (const t of [MOON, DARK]) if (onWl.includes(t.imdbId)) throw new Error(`precondition: ${t.name} already on the Watchlist`);

  const region = page.getByRole("region", { name: "Data" });
  const format = region.getByRole("combobox", { name: "Import format" });
  const importCsv = region.getByRole("button", { name: "Import CSV", exact: true });
  const result = region.getByText(/Imported .* skipped\)/);
  const run = async (label, file) => {
    await format.selectOption({ label });
    const [chooser] = await Promise.all([page.waitForEvent("filechooser"), importCsv.click()]);
    await chooser.setFiles(file);
    const review = page.getByRole("alertdialog", { name: `Import ${path.basename(file)}?` });
    await expect(review).toBeVisible();
    return review;
  };

  try {
    step("open /settings?section=data");
    await page.goto("/settings?section=data");
    await expect(region.getByText("Import from another tracker")).toBeVisible();

    // 1. IMDb ratings: a film, a series, and a person's id that can't be rated.
    const ratingsCsv = write("imdb-ratings.csv",
      "Const,Your Rating,Date Rated,Title,Title Type,Year\n" +
      `${OLDBOY.imdbId},8,2023-01-05,Oldboy,Movie,2003\n` +
      `${WIRE.imdbId},10,2023-01-06,The Wire,TV Series,2002\n` +
      "nm0000001,7,2023-01-07,Fred Astaire,,\n");
    step('format "IMDb ratings export"; imdb-ratings.csv (Oldboy 8, The Wire 10, a person id); review → "Import"');
    let review = await run("IMDb ratings export", ratingsCsv);
    await expect(review).toContainText("imdb-ratings.csv holds 3 rows");
    await proof("imdb-ratings-review");
    await review.getByRole("button", { name: "Import", exact: true }).click();
    await expect(result).toHaveText("Imported 0 watch events, 2 ratings (1 row skipped)", { timeout: 30000 });
    await proof("imdb-ratings-imported");
    const ro = await rating(OLDBOY), rw = await rating(WIRE);
    step(`API ratings: Oldboy ${JSON.stringify(ro)}, The Wire ${JSON.stringify(rw)}`);
    if (ro?.rating !== 8 || rw?.rating !== 10) throw new Error("IMDb ratings not stored as given");

    // 2. The ratings file as a watchlist: refused, it has no Position column.
    step('format "IMDb watchlist export" with the ratings file: refused');
    review = await run("IMDb watchlist export", ratingsCsv);
    await review.getByRole("button", { name: "Import", exact: true }).click();
    const refused = region.getByRole("alert").filter({ hasText: /.+/ });
    await expect(refused).toContainText("Unrecognized IMDb list export header: needs Position, Const and Title Type columns", { timeout: 15000 });
    await proof("imdb-wrong-file");

    // 3. IMDb watchlist: a film, a series, an episode (can't be a list item).
    const wlCsv = write("imdb-watchlist.csv",
      "Position,Const,Created,Modified,Description,Title,URL,Title Type\n" +
      `1,${MOON.imdbId},2023-02-01,2023-02-01,,Moon,https://www.imdb.com/title/${MOON.imdbId}/,Movie\n` +
      `2,${DARK.imdbId},2023-02-02,2023-02-02,,Dark,https://www.imdb.com/title/${DARK.imdbId}/,TV Series\n` +
      "3,tt0959621,2023-02-03,2023-02-03,,Pilot,https://www.imdb.com/title/tt0959621/,TV Episode\n");
    step('format "IMDb watchlist export"; imdb-watchlist.csv (Moon, Dark, an episode) → "Import"');
    review = await run("IMDb watchlist export", wlCsv);
    await review.getByRole("button", { name: "Import", exact: true }).click();
    await expect(result).toHaveText("Imported 0 watch events, 0 ratings, 2 list items (1 row skipped)", { timeout: 30000 });
    await proof("imdb-watchlist-imported");
    const nowWl = await itemsOf(watchlist.id);
    step(`API Watchlist has Moon ${nowWl.includes(MOON.imdbId)}, Dark ${nowWl.includes(DARK.imdbId)}, the episode ${nowWl.includes("tt0959621")}`);
    if (!nowWl.includes(MOON.imdbId) || !nowWl.includes(DARK.imdbId) || nowWl.includes("tt0959621")) throw new Error("Watchlist not as imported");

    // 4. IMDb list into a named custom list: "Import CSV" waits for the name.
    step(`format "IMDb list export, into a list": "Import CSV" disabled until "List name" = "${LIST}"`);
    await format.selectOption({ label: "IMDb list export, into a list" });
    await expect(importCsv).toBeDisabled();
    await region.getByRole("textbox", { name: "List name" }).fill(LIST);
    await expect(importCsv).toBeEnabled();
    const listCsv = write("imdb-list.csv",
      "Position,Const,Created,Modified,Description,Title,URL,Title Type\n" +
      `1,${PADDINGTON.imdbId},2023-03-01,2023-03-01,,Paddington 2,https://www.imdb.com/title/${PADDINGTON.imdbId}/,Movie\n`);
    review = await run("IMDb list export, into a list", listCsv);
    await expect(review).toContainText(`for the list “${LIST}”`);
    await proof("imdb-list-review");
    await review.getByRole("button", { name: "Import", exact: true }).click();
    await expect(result).toHaveText("Imported 0 watch events, 0 ratings, 1 list item (0 rows skipped)", { timeout: 30000 });
    const made = (await allLists()).find((l) => l.name === LIST);
    const inList = made ? await itemsOf(made.id) : [];
    step(`API list "${LIST}": kind ${made?.kind}, items ${JSON.stringify(inList)}`);
    if (made?.kind !== "custom" || JSON.stringify(inList) !== JSON.stringify([PADDINGTON.imdbId])) throw new Error("custom list not made with the title");

    // 5. Simkl: a rated film, an episode, a row without an IMDb id.
    const simklCsv = write("simkl.csv",
      "Title,Year,Type,WatchedDate,Rating,ImdbId,Season,Episode\n" +
      `Before Sunrise,1995,movie,2024-02-02,9,${SUNRISE.imdbId},,\n` +
      `Fargo,2014,episode,2024-02-03,,${FARGO.imdbId},1,1\n` +
      "Unknown,2020,movie,2024-02-04,6,,,\n");
    step('format "Simkl export"; simkl.csv (Before Sunrise watched 2024-02-02 ★9, Fargo S1E1 2024-02-03, a row without an id) → "Import"');
    review = await run("Simkl export", simklCsv);
    await review.getByRole("button", { name: "Import", exact: true }).click();
    await expect(result).toHaveText("Imported 2 watch events, 1 rating (1 row skipped)", { timeout: 30000 });
    await proof("simkl-imported");
    const ps = await plays(SUNRISE), pf = await plays(FARGO), rs = await rating(SUNRISE);
    step(`API: Before Sunrise plays ${JSON.stringify(ps.map((h) => h.watchedAt))}, rating ${JSON.stringify(rs?.rating)}; Fargo plays ${JSON.stringify(pf.map((h) => ({ at: h.watchedAt, s: h.season, e: h.episode })))}`);
    if (ps.length !== 1 || !ps[0].watchedAt.startsWith("2024-02-02") || rs?.rating !== 9) throw new Error("Simkl film not stored as given");
    if (pf.length !== 1 || pf[0].season !== 1 || pf[0].episode !== 1) throw new Error("Simkl episode not stored as S1E1");

    // 6. A Simkl file without an IMDb id column.
    const badSimkl = write("simkl-no-ids.csv", "Title,Year,Type,WatchedDate\nBefore Sunrise,1995,movie,2024-02-02\n");
    step('format "Simkl export" with a file that has no IMDb id column: refused');
    review = await run("Simkl export", badSimkl);
    await review.getByRole("button", { name: "Import", exact: true }).click();
    await expect(refused).toContainText("Simkl export must include an imdb id column", { timeout: 15000 });
    await proof("simkl-wrong-file");
  } finally {
    for (const t of [OLDBOY, WIRE, SUNRISE]) await api("DELETE", `/ratings/${t.type}/${t.imdbId}`);
    await api("DELETE", `/watch/movie/${SUNRISE.imdbId}`);
    for (const h of await plays(FARGO)) await api("DELETE", `/watch/${h.id}`);
    for (const t of [MOON, DARK]) await api("DELETE", `/lists/${watchlist.id}/items/${t.type}/${t.imdbId}`);
    const made = (await allLists()).find((l) => l.name === LIST);
    if (made) await api("DELETE", `/lists/${made.id}`);
    step("cleanup: removed the imported ratings, plays, Watchlist entries and the list via API");
  }
};
