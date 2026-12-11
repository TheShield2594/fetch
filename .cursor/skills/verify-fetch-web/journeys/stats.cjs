// Stats (/stats): figures built from the watch history. Seeds three watches on
// three days in a row ending now (two films, one episode; kitsu: ids, so they
// keep their names without TMDB), then checks "In review", "Most watched", the
// day-of-week chart, "All time" (counts, last 7 days, streaks), Milestones, and
// that a month bar opens History at that month. Hours watched stay 0: runtimes
// come from TMDB.
// Needs a seeded run and `web.cjs RUN_ID signin` (the admin; Default's history empty).
module.exports = async ({ page, must, tidy, proof, step, expect }) => {
  const history = async () => {
    const h = (await must("GET", "/watch/history?limit=200")).body?.history;
    if (!Array.isArray(h)) throw new Error("GET /watch/history has no history list");
    return h;
  };
  if ((await history()).length) throw new Error("precondition: Default's watch history isn't empty");
  // Three UTC days in a row, the last a minute ago.
  const t0 = new Date(Date.now() - 60_000);
  const day = (n) => new Date(t0.getTime() - n * 86_400_000).toISOString();
  const seeds = [
    { type: "movie", imdbId: "kitsu:990021", name: "Paprika", watchedAt: day(2) },
    { type: "movie", imdbId: "kitsu:990022", name: "Tokyo Godfathers", watchedAt: day(1) },
    { type: "episode", imdbId: "kitsu:990023", name: "Night Shift", season: 1, episode: 1, watchedAt: day(0) },
  ];
  // The year and month checks need all three in one year and month.
  if (day(2).slice(0, 7) !== day(0).slice(0, 7)) throw new Error(`precondition: the three seed days (${day(2).slice(0, 10)} to ${day(0).slice(0, 10)}) cross a month or year; run on the 3rd of a month or later (UTC)`);
  const main = page.getByRole("main");
  const dd = (region, term) => region.locator(`dt:text-is("${term}") + dd`);

  // Seeding is inside try: a half-done seed is cleaned up too.
  try {
    for (const s of seeds) await must("POST", "/watch", s);
    step(`precondition (API): Paprika ${day(2)}, Tokyo Godfathers ${day(1)}, Night Shift S1E1 ${day(0)}`);
    await page.goto("/stats");
    const year = String(t0.getUTCFullYear());
    const review = main.getByRole("region", { name: `${year} in review` });
    await expect(review.getByText("2 films and 1 episode.")).toBeVisible({ timeout: 15000 });
    await expect(main.getByRole("combobox", { name: "Year in review: year" })).toHaveValue(year);
    const most = await review.getByRole("button", { name: /^Open details for / }).evaluateAll((els) => els.map((e) => e.getAttribute("aria-label").replace("Open details for ", "")));
    step(`/stats › "${year} in review": "2 films and 1 episode."; "Most watched" ${JSON.stringify(most)}`);
    if (["Paprika", "Tokyo Godfathers", "Night Shift"].some((n) => !most.includes(n))) throw new Error("Most watched is missing a title");

    const days = await main.getByRole("list", { name: "Plays by day of the week" }).getByRole("img").evaluateAll((els) => els.map((e) => e.getAttribute("aria-label")));
    const total = days.reduce((n, l) => n + Number(l.match(/(\d+) play/)?.[1] ?? 0), 0);
    step(`"When you watch" › "Plays by day of the week": ${JSON.stringify(days)} (total ${total})`);
    if (total !== 3) throw new Error("the day-of-week chart doesn't add up to 3");

    const all = main.getByRole("region", { name: "All time" });
    const fig = {};
    for (const t of ["Films", "Episodes", "Plays", "Last 7 days", "Hours watched", "Current streak", "Longest streak"]) fig[t] = (await dd(all, t).innerText()).replace(/\s+/g, " ").trim();
    const milestones = (await all.innerText()).split("Milestones")[1]?.replace(/\s+/g, " ").trim();
    step(`"All time": ${JSON.stringify(fig)}; Milestones: "${milestones}"`);
    const want = { Films: "2", Episodes: "1", Plays: "3", "Last 7 days": "3 plays", "Current streak": "3 days", "Longest streak": "3 days" };
    for (const [k, v] of Object.entries(want)) if (fig[k] !== v) throw new Error(`"${k}" is ${fig[k]}, expected ${v}`);
    if (!/3-day streak/.test(milestones ?? "")) throw new Error("no 3-day streak milestone");
    const api1 = (await must("GET", "/watch/stats")).body;
    step(`API /watch/stats: ${JSON.stringify(api1)}`);
    for (const [k, v] of Object.entries({ totalMovies: 2, totalEpisodes: 1, totalPlays: 3, playsThisWeek: 3 })) if (api1?.[k] !== v) throw new Error(`API /watch/stats ${k} is ${api1?.[k]}, expected ${v}`);
    await proof("stats");

    // A month bar opens History at that month.
    const month = t0.toLocaleString("en-US", { month: "long", timeZone: "UTC" });
    const ym = t0.toISOString().slice(0, 7);
    const bar = main.getByRole("region", { name: "Last 12 months" }).getByRole("link", { name: new RegExp(`^${month} ${year}: `) });
    const barName = await bar.getAttribute("aria-label") ?? (await bar.innerText());
    await bar.click();
    await expect(page).toHaveURL(new RegExp(`/history\\?month=${ym}$`));
    await expect(page.getByRole("heading", { name: "History", level: 1 })).toBeVisible();
    step(`"Last 12 months" › "${barName.trim()}" → ${new URL(page.url()).pathname}${new URL(page.url()).search}`);
    await proof("history-month");
  } finally {
    await tidy("delete the seeded watches", async () => {
      const left = await history();
      for (const e of left) await must("DELETE", `/watch/${e.id}`);
      if ((await history()).length) throw new Error("history still not empty");
      return `${left.length} deleted`;
    });
  }
};
