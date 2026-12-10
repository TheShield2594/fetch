// Settings › Data › "Import from another tracker", Letterboxd: a file that isn't
// the export the format names is refused; diary.csv adds watch history and
// ratings; watchlist.csv adds to the Watchlist. Letterboxd rows carry names, not
// ids, so each is matched on TMDB: this journey NEEDS a TMDB key on the stack
// (`TMDB_API_KEY=… fetchctl up`, plus network to api.themoviedb.org). Without one
// the offline steps pass and the run fails at the first import with the reason.
// Needs a seeded run and `web.cjs RUN_ID signin`. Undoes what it imported.
const fs = require("fs");
const path = require("path");
const PARASITE = { imdbId: "tt6751668", name: "Parasite", year: 2019 };
const SPIRITED = { imdbId: "tt0245429", name: "Spirited Away", year: 2001 };
const ARRIVAL = { imdbId: "tt2543164", name: "Arrival", year: 2016 };

module.exports = async ({ page, proof, api, step, expect, outDir }) => {
  const files = path.join(outDir, "files");
  fs.mkdirSync(files, { recursive: true });
  const plays = async (t) => (await api("GET", `/watch/history?imdbId=${t.imdbId}&limit=200`)).body.history ?? [];
  const rating = async (t) => { const r = await api("GET", `/ratings/movie/${t.imdbId}`); return r.status === 200 ? r.body : null; };
  const lists = (await api("GET", "/lists")).body;
  const watchlist = (lists.lists ?? lists).find((l) => l.kind === "watchlist");
  const onWatchlist = async (t) => ((await api("GET", `/lists/${watchlist.id}/items`)).body.items ?? []).some((i) => i.imdbId === t.imdbId);

  // Precondition: none of the three films is on the profile yet, so what the import
  // adds is unambiguous and the cleanup removes only that.
  for (const t of [PARASITE, SPIRITED]) {
    if ((await plays(t)).length || (await rating(t))) throw new Error(`precondition: ${t.name} already has history or a rating`);
  }
  if (await onWatchlist(ARRIVAL)) throw new Error("precondition: Arrival already on the Watchlist");
  const tmdb = (await api("GET", "/tmdb/status")).body;
  step(`TMDB on this stack: ${JSON.stringify(tmdb)} (Letterboxd titles are matched there)`);

  const pick = async (region, format, file) => {
    await region.getByRole("combobox", { name: "Import format" }).selectOption({ label: format });
    const [chooser] = await Promise.all([page.waitForEvent("filechooser"), region.getByRole("button", { name: "Import CSV", exact: true }).click()]);
    await chooser.setFiles(file);
  };

  try {
    step("open /settings?section=data");
    await page.goto("/settings?section=data");
    const region = page.getByRole("region", { name: "Data" });
    await expect(region.getByText("Import from another tracker")).toBeVisible();

    // 1. The wrong file for the format.
    const wrong = path.join(files, "imdb-ratings.csv");
    fs.writeFileSync(wrong, `Const,Your Rating,Date Rated,Title,Title Type,Year\n${PARASITE.imdbId},9,2024-03-01,Parasite,Movie,2019\n`);
    step('format "Letterboxd diary (diary.csv)"; "Import CSV" with an IMDb ratings file; "Import" in alertdialog "Import imdb-ratings.csv?"');
    await pick(region, "Letterboxd diary (diary.csv)", wrong);
    const wrongReview = page.getByRole("alertdialog", { name: "Import imdb-ratings.csv?" });
    await wrongReview.getByRole("button", { name: "Import", exact: true }).click();
    const refused = region.getByRole("alert").filter({ hasText: /.+/ });
    await expect(refused).toBeVisible({ timeout: 15000 });
    step(`refused: "${(await refused.textContent()).trim()}"`);
    await expect(refused).toContainText("Unrecognized Letterboxd export header");
    await proof("wrong-file-refused");
    if ((await plays(PARASITE)).length || (await rating(PARASITE))) throw new Error("the refused file wrote something");

    // 2. diary.csv: two films, one rated, one a rewatch.
    const diary = path.join(files, "diary.csv");
    fs.writeFileSync(diary,
      "Date,Name,Year,Letterboxd URI,Rating,Rewatch,Tags,Watched Date\n" +
      `2024-03-02,${PARASITE.name},${PARASITE.year},https://boxd.it/verify1,4.5,,,2024-03-01\n` +
      `2024-04-06,${SPIRITED.name},${SPIRITED.year},https://boxd.it/verify2,5,Yes,,2024-04-05\n`);
    step('format "Letterboxd diary (diary.csv)"; "Import CSV" with diary.csv (Parasite 2019 ★4.5, Spirited Away 2001 ★5)');
    await pick(region, "Letterboxd diary (diary.csv)", diary);
    const review = page.getByRole("alertdialog", { name: "Import diary.csv?" });
    await expect(review).toContainText("diary.csv holds 2 rows");
    await proof("diary-review");
    await review.getByRole("button", { name: "Import", exact: true }).click();
    const result = region.getByText(/Imported .* skipped\)/);
    await expect(result).toBeVisible({ timeout: 60000 });
    const said = (await result.textContent()).trim();
    step(`result: "${said}"`);
    await proof("diary-imported");
    if (/\(2 rows skipped\)/.test(said) && !tmdb.configured) {
      throw new Error("needs TMDB: both diary rows were skipped as unmatched, and GET /tmdb/status says TMDB is not configured. Start the stack with TMDB_API_KEY set (and network to api.themoviedb.org).");
    }
    await expect(result).toHaveText("Imported 2 watch events, 2 ratings (0 rows skipped)");
    const p = await plays(PARASITE), s = await plays(SPIRITED);
    const rp = await rating(PARASITE), rs = await rating(SPIRITED);
    step(`API: Parasite plays ${JSON.stringify(p.map((h) => h.watchedAt))}, rating ${JSON.stringify(rp)}; Spirited Away plays ${JSON.stringify(s.map((h) => h.watchedAt))}, rating ${JSON.stringify(rs)}`);
    if (p.length !== 1 || !p[0].watchedAt.startsWith("2024-03-01")) throw new Error("Parasite's play not stored on its watched date");
    if (s.length !== 1 || !s[0].watchedAt.startsWith("2024-04-05")) throw new Error("Spirited Away's play not stored on its watched date");
    if (!rp || !rs) throw new Error("ratings not stored");

    step("the same diary.csv again: nothing new (entries already here are skipped)");
    await pick(region, "Letterboxd diary (diary.csv)", diary);
    await page.getByRole("alertdialog", { name: "Import diary.csv?" }).getByRole("button", { name: "Import", exact: true }).click();
    await expect(result).toBeVisible({ timeout: 60000 });
    step(`result: "${(await result.textContent()).trim()}"`);
    if ((await plays(PARASITE)).length !== 1 || (await plays(SPIRITED)).length !== 1) throw new Error("re-import duplicated plays");

    // 3. watchlist.csv: onto the Watchlist.
    const wl = path.join(files, "watchlist.csv");
    fs.writeFileSync(wl, `Date,Name,Year,Letterboxd URI\n2024-05-01,${ARRIVAL.name},${ARRIVAL.year},https://boxd.it/verify3\n`);
    step('format "Letterboxd watchlist (watchlist.csv)"; "Import CSV" with watchlist.csv (Arrival 2016)');
    await pick(region, "Letterboxd watchlist (watchlist.csv)", wl);
    await page.getByRole("alertdialog", { name: "Import watchlist.csv?" }).getByRole("button", { name: "Import", exact: true }).click();
    await expect(result).toContainText("1 list item", { timeout: 60000 });
    step(`result: "${(await result.textContent()).trim()}"`);
    await proof("watchlist-imported");
    if (!(await onWatchlist(ARRIVAL))) throw new Error("Arrival not on the Watchlist");
    step("API: Arrival is on the Watchlist");
  } finally {
    for (const t of [PARASITE, SPIRITED]) {
      await api("DELETE", `/watch/movie/${t.imdbId}`);
      await api("DELETE", `/ratings/movie/${t.imdbId}`);
    }
    await api("DELETE", `/lists/${watchlist.id}/items/movie/${ARRIVAL.imdbId}`);
    step("cleanup: removed the three films' plays, ratings and Watchlist entry via API");
  }
};
