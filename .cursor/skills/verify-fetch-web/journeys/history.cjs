// History (/history): the watch log, without TMDB. Rows are named from the
// watch itself, which the API keeps only for prefixed ids (kitsu:…, not tt…:
// a tt id is named by TMDB), so the seeds use kitsu: ids and have no artwork. Seeds five watches through the API (two films,
// three episodes of one show on one day), then drives the page: Films/Episodes,
// the title filter, "Jump to a month", a note, a new date, a delete undone, and
// a bulk delete of two episodes from the "Select" mode. Every change is checked
// in /watch/history.
// Needs a seeded run and `web.cjs RUN_ID signin` (the admin; Default's history empty).
const HEAT = { imdbId: "kitsu:990001", name: "Heat" };
const AMELIE = { imdbId: "kitsu:990002", name: "Amélie" };
const SHOW = { imdbId: "kitsu:990003", name: "Breaking Bad" };

module.exports = async ({ page, api, must, tidy, proof, step, expect }) => {
  const history = async () => {
    const h = (await must("GET", "/watch/history?limit=200")).body?.history;
    if (!Array.isArray(h)) throw new Error("GET /watch/history has no history list");
    return h;
  };
  if ((await history()).length) throw new Error("precondition: Default's watch history isn't empty");
  const seeds = [
    { type: "movie", ...HEAT, watchedAt: "2026-10-05T20:00:00.000Z" },
    { type: "movie", ...AMELIE, watchedAt: "2026-11-02T20:00:00.000Z" },
    ...[1, 2, 3].map((e) => ({ type: "episode", ...SHOW, season: 1, episode: e, watchedAt: `2026-12-01T2${e}:00:00.000Z` })),
  ];
  const main = page.getByRole("main");
  const visible = async (name) => (await main.getByText(name, { exact: true }).count()) > 0;

  // Seeding is inside try: a half-done seed is cleaned up too.
  try {
    for (const s of seeds) await must("POST", "/watch", s);
    step(`precondition (API): 5 watches — Heat (5 Oct 2026), Amélie (2 Nov), Breaking Bad S1E1–E3 (1 Dec)`);
    await page.goto("/history");
    await expect(page.getByRole("heading", { name: "History", level: 1 })).toBeVisible();
    await expect(main.getByText("Heat", { exact: true }).first()).toBeVisible();
    for (const t of ["Heat", "Amélie", "Breaking Bad"]) if (!(await visible(t))) throw new Error(`${t} isn't on the page`);
    step(`/history lists Heat, Amélie and Breaking Bad`);
    await proof("history");

    // Films / Episodes.
    const types = page.getByRole("group", { name: "Show films, episodes or both" });
    await types.getByRole("button", { name: "Films" }).click();
    await expect(main.getByText("Breaking Bad", { exact: true })).toHaveCount(0);
    const films = [await visible("Heat"), await visible("Amélie")];
    await proof("films");
    await types.getByRole("button", { name: "Episodes" }).click();
    await expect(main.getByText("Heat", { exact: true })).toHaveCount(0);
    await expect(main.getByText("Breaking Bad", { exact: true }).first()).toBeVisible();
    await proof("episodes");
    step(`"Films": Heat and Amélie ${films.every(Boolean) ? "shown" : "MISSING"}, no Breaking Bad; "Episodes": Breaking Bad only`);
    if (!films.every(Boolean)) throw new Error("Films hid a film");
    await types.getByRole("button", { name: "All" }).click();

    // The title filter (asked of the server).
    await page.getByRole("searchbox", { name: "Filter history by title" }).fill("heat");
    await expect(main.getByText("Amélie", { exact: true })).toHaveCount(0);
    await expect(main.getByText("Breaking Bad", { exact: true })).toHaveCount(0);
    await expect(main.getByText("Heat", { exact: true }).first()).toBeVisible();
    step(`"Filter history by title" "heat" → Heat only`);
    await proof("filtered");
    await page.getByRole("button", { name: "Clear the title filter" }).click();
    await expect(main.getByText("Amélie", { exact: true }).first()).toBeVisible();

    // Jump to a month.
    const jump = page.getByRole("combobox", { name: "Jump to a month" });
    const months = await jump.locator("option").allTextContents();
    const oct = months.find((m) => /oct/i.test(m));
    step(`"Jump to a month" offers ${JSON.stringify(months)}`);
    if (!oct) throw new Error("no October 2026 in Jump to a month");
    await jump.selectOption({ label: oct });
    await expect(main.getByText("Heat", { exact: true }).first()).toBeVisible();
    await expect(main.getByText("Breaking Bad", { exact: true })).toHaveCount(0);
    step(`"${oct}" → starts at October: Heat, no Breaking Bad (December)`);
    await proof("october");
    await jump.selectOption({ value: "" });
    await expect(main.getByText("Breaking Bad", { exact: true }).first()).toBeVisible();

    // A note.
    await page.getByRole("button", { name: "Add note to Heat" }).click();
    await page.getByPlaceholder("What did you think?").fill("Still the best diner scene.");
    await proof("note-typed");
    await page.getByRole("button", { name: "Save note" }).click();
    await expect(page.getByText("Note saved")).toBeVisible();
    await expect(page.getByRole("button", { name: "Edit note on Heat" })).toBeVisible();
    await proof("note-saved");
    const heatNote = (await history()).find((e) => e.imdbId === HEAT.imdbId)?.note;
    step(`"Add note to Heat" → "Still the best diner scene." → "Save note": toast "Note saved", the button becomes "Edit note on Heat"; API note ${JSON.stringify(heatNote)}`);
    if (heatNote !== "Still the best diner scene.") throw new Error("the note didn't reach the API");

    // A new date.
    await page.getByRole("button", { name: "Edit date of Heat" }).click();
    const dateGroup = page.getByRole("group", { name: "Date of Heat" });
    await dateGroup.getByLabel("When you watched Heat").fill("2026-09-15T21:30");
    await proof("edit-date");
    await dateGroup.getByRole("button", { name: "Save date" }).click();
    await expect(page.getByText("Date changed")).toBeVisible();
    const heatAt = (await history()).find((e) => e.imdbId === HEAT.imdbId)?.watchedAt;
    // The box takes local time: the expected instant is the browser's reading of it.
    const [tz, want] = await page.evaluate(() => [Intl.DateTimeFormat().resolvedOptions().timeZone, new Date("2026-09-15T21:30").toISOString()]);
    step(`"Edit date of Heat" → "When you watched Heat" 2026-09-15 21:30 (browser zone ${tz}, so ${want}) → "Save date": toast "Date changed"; API watchedAt ${heatAt}`);
    if (heatAt !== want) throw new Error("the date didn't reach the API");
    await proof("date-saved");

    // A delete, undone.
    await page.getByRole("button", { name: "Delete watch of Amélie" }).click();
    const toast = page.getByText("Removed Amélie from history");
    await expect(toast).toBeVisible();
    await expect(main.getByText("Amélie", { exact: true })).toHaveCount(0);
    const gone = !(await history()).some((e) => e.imdbId === AMELIE.imdbId);
    await proof("deleted-with-undo");
    await page.getByRole("button", { name: "Undo" }).click();
    await expect(main.getByText("Amélie", { exact: true }).first()).toBeVisible();
    await proof("undone");
    const back = (await history()).filter((e) => e.imdbId === AMELIE.imdbId);
    step(`"Delete watch of Amélie" → toast "Removed Amélie from history" with Undo; API ${gone ? "has no Amélie" : "STILL HAS Amélie"}; "Undo" → back on the page and in the API (${back.length}, watchedAt ${back[0]?.watchedAt})`);
    if (!gone || back.length !== 1 || back[0].watchedAt !== "2026-11-02T20:00:00.000Z") throw new Error("delete/undo didn't round-trip");

    // Select mode: two episodes, bulk delete.
    await main.getByRole("button", { name: "Select", exact: true }).click();
    const bar = page.getByRole("toolbar", { name: "Selected watches" });
    await expect(bar).toContainText("Select watches");
    const runToggle = page.getByRole("button", { name: "Show the 3 episodes of Breaking Bad" });
    const hadRun = await runToggle.count();
    if (hadRun) await runToggle.click();
    for (const e of [1, 2]) await page.getByRole("checkbox", { name: `Select Breaking Bad S1E${e}` }).check();
    await expect(bar).toContainText("2 selected");
    await proof("two-selected");
    await bar.getByRole("button", { name: "Delete" }).click();
    await expect(page.getByText("Removed 2 watches")).toBeVisible();
    const eps = (await history()).filter((e) => e.type === "episode").map((e) => `S${e.season}E${e.episode}`);
    step(`"Select"${hadRun ? ` → "Show the 3 episodes of Breaking Bad"` : ""} → tick "Select Breaking Bad S1E1" and "…S1E2" → toolbar "2 selected" → "Delete": toast "Removed 2 watches"; API episodes left ${JSON.stringify(eps)}`);
    if (JSON.stringify(eps) !== '["S1E3"]') throw new Error("bulk delete removed the wrong episodes");
    await proof("bulk-deleted");

    await page.reload();
    await expect(main.getByText("Heat", { exact: true }).first()).toBeVisible();
    const after = (await history()).map((e) => e.name + (e.type === "episode" ? ` S${e.season}E${e.episode}` : "")).sort();
    step(`after a reload, the API's history: ${JSON.stringify(after)}`);
  } finally {
    await tidy("delete the seeded watches", async () => {
      const left = await history();
      for (const e of left) await must("DELETE", `/watch/${e.id}`);
      if ((await history()).length) throw new Error("history still not empty");
      return `${left.length} deleted`;
    });
  }
};
