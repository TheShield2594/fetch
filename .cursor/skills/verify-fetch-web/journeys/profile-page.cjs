// The profile page (/profile, from the profile menu): the profile's own
// summary. Seeds two watches and a list title through the API (prefixed kitsu:
// ids, which keep their names without TMDB), then checks the "Watched" counts
// and the "Lists" counts against the API, renames the profile through "Edit
// profile" (and back), opens "Switch profile", and downloads "Export <name>'s
// data", checking the file holds the watches.
// Needs a seeded run and `web.cjs RUN_ID signin` (the admin; Default's history empty).
const fs = require("fs");
const path = require("path");

const FILM = { imdbId: "kitsu:990011", name: "Paprika" };
const SHOW = { imdbId: "kitsu:990012", name: "Night Shift" };

module.exports = async ({ page, must, tidy, proof, step, expect, outDir }) => {
  const history = async () => {
    const h = (await must("GET", "/watch/history?limit=200")).body?.history;
    if (!Array.isArray(h)) throw new Error("GET /watch/history has no history list");
    return h;
  };
  if ((await history()).length) throw new Error("precondition: Default's watch history isn't empty");
  const me = (await must("GET", "/profiles")).body?.profiles?.[0];
  if (!me) throw new Error("precondition: GET /profiles lists no profile");
  const watchlist = ((await must("GET", "/lists")).body?.lists ?? []).find((l) => l.name === "Watchlist");
  if (!watchlist) throw new Error("precondition: Default has no Watchlist");
  const NEW = `${me.name} Renamed`;
  const main = page.getByRole("main");
  let listed = false;

  // Seeding is inside try: a half-done seed is cleaned up too.
  try {
    await must("POST", "/watch", { type: "movie", ...FILM, watchedAt: "2026-11-20T20:00:00.000Z" });
    await must("POST", "/watch", { type: "episode", ...SHOW, season: 1, episode: 1, watchedAt: "2026-11-21T20:00:00.000Z" });
    await must("POST", `/lists/${watchlist.id}/items`, { imdbId: "kitsu:990013", type: "movie", name: "Perfect Blue" });
    listed = true;
    step(`precondition (API): ${me.name} watched "${FILM.name}" (film) and "${SHOW.name}" S1E1; Watchlist + "Perfect Blue"`);

    await page.goto("/");
    await page.getByRole("button", { name: `Profile menu, ${me.name}` }).click();
    const panel = page.getByRole("dialog");
    const toProfile = panel.getByRole("link", { name: /Your profile/ });
    await expect(toProfile).toBeVisible();
    await proof("profile-menu");
    step(`"Profile menu, ${me.name}" → the panel's first link: "${(await toProfile.innerText()).replace(/\s+/g, " ").trim()}"`);
    await toProfile.click();
    await expect(page).toHaveURL(/\/profile$/);
    await expect(main.getByRole("heading", { name: me.name, level: 1 })).toBeVisible();

    const watched = main.getByRole("region", { name: "Watched" });
    const dd = async (term) => (await watched.locator(`dt:text-is("${term}") + dd`).innerText()).trim();
    await expect(watched.locator('dt:text-is("Films") + dd')).toHaveText("1");
    const counts = { Films: await dd("Films"), Episodes: await dd("Episodes"), Ratings: await dd("Ratings") };
    step(`/profile › "Watched": ${JSON.stringify(counts)}`);
    if (counts.Films !== "1" || counts.Episodes !== "1") throw new Error("Watched counts don't match the two seeded watches");
    const listItems = (await main.getByRole("region", { name: "Lists" }).getByRole("listitem").allInnerTexts()).map((t) => t.replace(/\s+/g, " ").trim());
    step(`/profile › "Lists": ${JSON.stringify(listItems)}`);
    if (!listItems.some((t) => /^Watchlist 1 title/.test(t))) throw new Error("Lists doesn't count the Watchlist title");
    const svc = (await main.getByRole("region", { name: "Connected services" }).getByRole("listitem").allInnerTexts()).map((t) => t.replace(/\s+/g, " ").trim());
    step(`/profile › "Connected services": ${JSON.stringify(svc)}`);
    await proof("profile");

    // Edit profile: rename, then back.
    await main.getByRole("button", { name: "Edit profile" }).click();
    const dlg = page.getByRole("dialog");
    await expect(dlg).toBeVisible();
    const dlgName = await dlg.getAttribute("aria-label") ?? (await dlg.getByRole("heading").first().innerText());
    await dlg.getByRole("textbox", { name: /name/i }).first().fill(NEW);
    await proof("edit-profile");
    await dlg.getByRole("button", { name: "Save changes" }).click();
    await expect(dlg).toBeHidden();
    await expect(main.getByRole("heading", { name: NEW, level: 1 })).toBeVisible();
    const apiName = (await must("GET", "/profiles")).body.profiles.find((p) => p.id === me.id)?.name;
    step(`"Edit profile" (dialog "${dlgName}") → name "${NEW}" → "Save changes": the heading and the API say "${apiName}"`);
    if (apiName !== NEW) throw new Error("the rename didn't reach the API");
    await proof("renamed");

    // Export.
    const [download] = await Promise.all([page.waitForEvent("download"), main.getByRole("button", { name: `Export ${NEW}'s data` }).click()]);
    const file = path.join(outDir, "profile-export.json");
    await download.saveAs(file);
    const data = JSON.parse(fs.readFileSync(file, "utf8"));
    // The watches themselves: seriesProgress also names the show, so read watchEvents.
    const ev = Array.isArray(data.watchEvents) ? data.watchEvents : [];
    const has = [
      ev.some((e) => e.imdbId === FILM.imdbId && e.type === "movie"),
      ev.some((e) => e.imdbId === SHOW.imdbId && e.type === "episode" && e.season === 1 && e.episode === 1),
    ];
    step(`"Export ${NEW}'s data" → downloads "${download.suggestedFilename()}" (${fs.statSync(file).size} bytes; top-level keys ${JSON.stringify(Object.keys(data).slice(0, 10))}); watchEvents ${ev.length}: ${FILM.name} (movie) ${has[0]}, ${SHOW.name} S1E1 (episode) ${has[1]}`);
    if (ev.length !== 2 || !has.every(Boolean)) throw new Error("the export's watchEvents don't hold the two watches");

    // Switch profile.
    await main.getByRole("button", { name: "Switch profile" }).click();
    const switcher = page.getByRole("dialog").or(page.getByRole("heading", { name: /Who.s watching/i }));
    await expect(switcher.first()).toBeVisible();
    step(`"Switch profile" opens: "${(await switcher.first().innerText()).replace(/\s+/g, " ").trim().slice(0, 120)}"`);
    await proof("switch-profile");
    await page.keyboard.press("Escape");
  } finally {
    await tidy(`profile name back to "${me.name}"`, async () => { await must("PATCH", `/profiles/${me.id}`, { name: me.name }); });
    await tidy("delete the seeded watches", async () => {
      const left = await history();
      for (const e of left) await must("DELETE", `/watch/${e.id}`);
      if ((await history()).length) throw new Error("history still not empty");
      return `${left.length} deleted`;
    });
    if (listed) await tidy("Perfect Blue off the Watchlist", async () => { await must("DELETE", `/lists/${watchlist.id}/items/movie/kitsu:990013`); });
  }
};
