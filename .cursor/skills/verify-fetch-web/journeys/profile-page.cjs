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

module.exports = async ({ page, api, proof, step, expect, outDir }) => {
  const history = async () => (await api("GET", "/watch/history?limit=200")).body.history ?? [];
  if ((await history()).length) throw new Error("precondition: Default's watch history isn't empty");
  const profiles = (await api("GET", "/profiles")).body.profiles;
  const me = profiles[0];
  const lists = (await api("GET", "/lists")).body.lists ?? [];
  const watchlist = lists.find((l) => l.name === "Watchlist");
  await api("POST", "/watch", { type: "movie", ...FILM, watchedAt: "2026-11-20T20:00:00.000Z" });
  await api("POST", "/watch", { type: "episode", ...SHOW, season: 1, episode: 1, watchedAt: "2026-11-21T20:00:00.000Z" });
  const add = watchlist ? await api("POST", `/lists/${watchlist.id}/items`, { imdbId: "kitsu:990013", type: "movie", name: "Perfect Blue" }) : { status: 0 };
  step(`precondition (API): ${me.name} watched "${FILM.name}" (film) and "${SHOW.name}" S1E1; Watchlist + "Perfect Blue" → HTTP ${add.status}`);
  const NEW = `${me.name} Renamed`;
  const main = page.getByRole("main");

  try {
    await page.goto("/");
    await page.getByRole("button", { name: `Profile menu, ${me.name}` }).click();
    const panel = page.getByRole("dialog");
    const toProfile = panel.getByRole("link", { name: /Your profile/ });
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
    if (watchlist && add.status < 300 && !listItems.some((t) => /^Watchlist 1 title/.test(t))) throw new Error("Lists doesn't count the Watchlist title");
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
    const apiName = (await api("GET", "/profiles")).body.profiles.find((p) => p.id === me.id)?.name;
    step(`"Edit profile" (dialog "${dlgName}") → name "${NEW}" → "Save changes": the heading and the API say "${apiName}"`);
    if (apiName !== NEW) throw new Error("the rename didn't reach the API");

    // Export.
    const [download] = await Promise.all([page.waitForEvent("download"), main.getByRole("button", { name: `Export ${NEW}'s data` }).click()]);
    const file = path.join(outDir, "profile-export.json");
    await download.saveAs(file);
    const data = JSON.parse(fs.readFileSync(file, "utf8"));
    const text = JSON.stringify(data);
    const has = [FILM.imdbId, SHOW.imdbId].map((id) => text.includes(id));
    step(`"Export ${NEW}'s data" → downloads "${download.suggestedFilename()}" (${fs.statSync(file).size} bytes; top-level keys ${JSON.stringify(Object.keys(data).slice(0, 10))}); holds ${FILM.name} ${has[0]}, ${SHOW.name} ${has[1]}`);
    if (!has.every(Boolean)) throw new Error("the export is missing a watch");

    // Switch profile.
    await main.getByRole("button", { name: "Switch profile" }).click();
    const switcher = page.getByRole("dialog").or(page.getByRole("heading", { name: /Who.s watching/i }));
    await expect(switcher.first()).toBeVisible();
    step(`"Switch profile" opens: "${(await switcher.first().innerText()).replace(/\s+/g, " ").trim().slice(0, 120)}"`);
    await proof("switch-profile");
    await page.keyboard.press("Escape");
  } finally {
    await api("PATCH", `/profiles/${me.id}`, { name: me.name });
    for (const e of await history()) await api("DELETE", `/watch/${e.id}`);
    if (watchlist) {
      await api("DELETE", `/lists/${watchlist.id}/items/movie/kitsu:990013`);
    }
  }
};
