// Settings › Data › Duplicate watches: "Find duplicates" lists watches recorded
// more than once (a day apart, or a "date unknown" mark beside the real one),
// every group ticked; untick a genuine rewatch, merge the rest after a review.
// Each merged title keeps the watch marked "kept"; the unticked one keeps both.
// Needs a seeded run and `web.cjs RUN_ID signin`. Removes the three films' plays.
const HEAT = { imdbId: "tt0113277", name: "Heat" };
const AMELIE = { imdbId: "tt0211915", name: "Amélie" };
const UP = { imdbId: "tt1049413", name: "Up" };

module.exports = async ({ page, proof, api, step, expect }) => {
  const plays = async (t) => (await api("GET", `/watch/history?imdbId=${t.imdbId}&limit=200`)).body.history ?? [];
  const watch = async (t, extra) => {
    const r = await api("POST", "/watch", { type: "movie", imdbId: t.imdbId, name: t.name, ...extra });
    if (r.status >= 300) throw new Error(`precondition watch ${t.name} ${JSON.stringify(extra)}: ${r.status} ${JSON.stringify(r.body)}`);
  };

  for (const t of [HEAT, AMELIE, UP]) if ((await plays(t)).length) throw new Error(`precondition: ${t.name} already has plays`);

  try {
    // Precondition: the copies no rule can settle on its own.
    await watch(HEAT, { watchedAt: "2023-06-10T22:30:00.000Z" });
    await watch(HEAT, { watchedAt: "2023-06-11T20:00:00.000Z" }); // the same evening, dated a day later by another source
    await watch(AMELIE, { watchedAt: "2023-07-01T20:00:00.000Z" });
    await watch(AMELIE, { dateUnknown: true }); // a "date unknown" mark beside it
    await watch(UP, { watchedAt: "2023-08-01T19:00:00.000Z" });
    await watch(UP, { watchedAt: "2023-08-02T19:00:00.000Z" }); // really watched twice
    step("precondition via API: Heat twice a day apart, Amélie dated + date unknown, Up on two days (a genuine rewatch)");
    const found = (await api("GET", "/watch/duplicates")).body.groups;
    const keep = Object.fromEntries(found.map((g) => [g.imdbId, g.keepId]));
    // The row's label is the title's stored name, else its IMDb id (duplicateGroupTitle in the web app).
    const label = Object.fromEntries(found.map((g) => [g.imdbId, g.title ?? g.imdbId]));
    const L = (t) => label[t.imdbId];
    step(`API /watch/duplicates: ${JSON.stringify(found.map((g) => ({ title: g.title, events: g.events.length, keepId: g.keepId })))}`);
    for (const t of [HEAT, AMELIE, UP]) if (!keep[t.imdbId]) throw new Error(`precondition: ${t.name} not detected as a duplicate by the API`);

    step('open /settings?section=data; click "Find duplicates"');
    await page.goto("/settings?section=data");
    const region = page.getByRole("region", { name: "Data" });
    await region.getByRole("button", { name: "Find duplicates" }).click();
    const list = region.getByRole("list", { name: "Possible duplicate watches" });
    await expect(list).toBeVisible({ timeout: 15000 });
    for (const t of [HEAT, AMELIE, UP]) {
      await expect(list.getByRole("checkbox", { name: `Merge ${L(t)}` })).toBeChecked();
      await expect(list.getByRole("listitem").filter({ hasText: L(t) }).getByText(/· kept$/)).toHaveCount(1);
    }
    await expect(list.getByRole("listitem").filter({ hasText: L(AMELIE) })).toContainText("Date unknown");
    await expect(region.getByRole("button", { name: "Look again" })).toBeVisible();
    await proof("duplicates-found");

    step(`untick "Merge ${L(UP)}" (a real rewatch); click "Merge 2 selected"; alertdialog "Merge 2 duplicates?" → "Merge"`);
    await list.getByRole("checkbox", { name: `Merge ${L(UP)}` }).uncheck();
    await region.getByRole("button", { name: /^Merge \d+ selected$/ }).click();
    // Exactly the two ticked here, when nothing else on the profile is a duplicate.
    const review = region.getByRole("alertdialog", { name: "Merge 2 duplicates?" });
    await expect(review).toContainText("Each selected title keeps one watch, the one marked “kept”");
    await proof("merge-review");
    await review.getByRole("button", { name: "Merge", exact: true }).click();
    const done = region.getByRole("status").filter({ hasText: "Merged 2 duplicates, removing 2 extra watches." });
    await expect(done).toBeVisible({ timeout: 15000 });
    await expect(list.getByRole("checkbox", { name: `Merge ${L(HEAT)}` })).toHaveCount(0);
    await expect(list.getByRole("checkbox", { name: `Merge ${L(UP)}` })).not.toBeChecked();
    await proof("merged");

    const h = await plays(HEAT), a = await plays(AMELIE), u = await plays(UP);
    step(`API plays: Heat ${JSON.stringify(h.map((e) => e.id))} (kept ${keep[HEAT.imdbId]}), Amélie ${JSON.stringify(a.map((e) => e.id))} (kept ${keep[AMELIE.imdbId]}), Up ${u.length}`);
    if (h.length !== 1 || h[0].id !== keep[HEAT.imdbId]) throw new Error("Heat did not keep exactly the watch marked kept");
    if (a.length !== 1 || a[0].id !== keep[AMELIE.imdbId]) throw new Error("Amélie did not keep exactly the watch marked kept");
    if (u.length !== 2) throw new Error("the unticked rewatch lost a play");

    step(`click "Look again": only Up (${L(UP)}) is still offered`);
    await region.getByRole("button", { name: "Look again" }).click();
    await expect(list.getByRole("checkbox", { name: `Merge ${L(UP)}` })).toBeChecked({ timeout: 15000 });
    await expect(list.getByRole("checkbox", { name: `Merge ${L(HEAT)}` })).toHaveCount(0);
    await expect(list.getByRole("checkbox", { name: `Merge ${L(AMELIE)}` })).toHaveCount(0);
    await proof("look-again");
  } finally {
    for (const t of [HEAT, AMELIE, UP]) await api("DELETE", `/watch/movie/${t.imdbId}`);
    const left = (await Promise.all([HEAT, AMELIE, UP].map(plays))).map((p) => p.length);
    step(`cleanup: DELETE /watch/movie for the three films; plays left ${JSON.stringify(left)}`);
  }
};
