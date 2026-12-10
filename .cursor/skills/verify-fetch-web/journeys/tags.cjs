// Tags: made on a title from its details panel, removed there too; managed in
// Settings › Tags (count, rename, a name clash refused, delete with a review);
// a tag's link opens the Shelf narrowed to its titles.
// Needs a seeded run and `web.cjs RUN_ID signin` first. No TMDB: the two titles
// go on the Watchlist through the API with their names, and the panel works
// without metadata (its /api/meta bundle answers 503).
const SFX = Date.now().toString(36).slice(-5);
const NIGHT = `Verify night ${SFX}`;
const CLASSIC = `Verify classic ${SFX}`;
const SCRAP = `Verify scrap ${SFX}`;
const RENAMED = `Verify film night ${SFX}`;
const GODFATHER = { imdbId: "tt0068646", title: "The Godfather" };
const SHAWSHANK = { imdbId: "tt0111161", title: "The Shawshank Redemption" };

module.exports = async ({ page, proof, api, step, expect }) => {
  const tagsOf = async (t) => (await api("GET", `/tags?type=movie&imdbId=${t.imdbId}`)).body.tags.map((x) => x.name);
  const allTags = async () => (await api("GET", "/tags")).body.tags;
  const lists = (await api("GET", "/lists")).body;
  const watchlist = (lists.lists ?? lists).find((l) => l.kind === "watchlist");
  const added = [];

  try {
    // Precondition: two titles on the Watchlist (adding them in the UI needs TMDB).
    for (const t of [GODFATHER, SHAWSHANK]) {
      const r = await api("POST", `/lists/${watchlist.id}/items`, { type: "movie", imdbId: t.imdbId, title: t.title });
      if (r.status === 201) added.push(t);
      else if (r.status !== 409) throw new Error(`precondition add ${t.imdbId}: ${r.status}`);
    }
    step(`precondition: "${GODFATHER.title}" and "${SHAWSHANK.title}" on the Watchlist via API`);

    const panelFor = async (t) => {
      await page.goto("/");
      await page.getByRole("button", { name: `Open details for ${t.title}` }).last().click();
      const panel = page.getByRole("dialog", { name: t.title });
      await expect(panel.getByRole("heading", { level: 3, name: "Tags" })).toBeVisible({ timeout: 15000 });
      return panel;
    };
    const addTag = async (panel, name) => {
      const box = panel.getByRole("combobox", { name: "Add tag" });
      await box.fill(name);
      await box.press("Enter");
      await expect(panel.getByRole("button", { name: `Remove tag ${name}` })).toBeVisible();
      await expect(box).toHaveValue("");
    };

    step(`Shelf: click "Open details for ${GODFATHER.title}"; in dialog "${GODFATHER.title}" type "${NIGHT}" in "Add tag", Enter`);
    let panel = await panelFor(GODFATHER);
    await addTag(panel, NIGHT);
    await proof("godfather-tagged");
    step(`API tags on ${GODFATHER.imdbId}: ${JSON.stringify(await tagsOf(GODFATHER))}`);
    if (!(await tagsOf(GODFATHER)).includes(NIGHT)) throw new Error("tag not stored on the title");

    step(`open "${SHAWSHANK.title}"; add "${CLASSIC}" and "${SCRAP}", then "Remove tag ${SCRAP}"`);
    panel = await panelFor(SHAWSHANK);
    await addTag(panel, CLASSIC);
    await addTag(panel, SCRAP);
    await panel.getByRole("button", { name: `Remove tag ${SCRAP}` }).click();
    await expect(panel.getByRole("button", { name: `Remove tag ${SCRAP}` })).toHaveCount(0);
    await proof("shawshank-tagged");
    const onShawshank = await tagsOf(SHAWSHANK);
    step(`API tags on ${SHAWSHANK.imdbId}: ${JSON.stringify(onShawshank)}`);
    if (!onShawshank.includes(CLASSIC) || onShawshank.includes(SCRAP)) throw new Error("Shawshank's tags not as set");

    step("open /settings?section=tags: each tag with its title count");
    await page.goto("/settings?section=tags");
    const region = page.getByRole("region", { name: "Tags" });
    const row = (name) => region.getByRole("listitem").filter({ has: page.getByRole("link", { name, exact: true }) });
    await expect(row(NIGHT)).toContainText("1 title");
    await expect(row(CLASSIC)).toContainText("1 title");
    // Removed from its only title, the tag itself stays, with no titles.
    await expect(row(SCRAP)).toContainText("0 titles");
    await proof("tags-listed");

    step(`"Rename ${CLASSIC}" to "${NIGHT}": refused, the name is taken; "Cancel"`);
    await region.getByRole("button", { name: `Rename ${CLASSIC}` }).click();
    const field = region.getByRole("textbox", { name: `New name for ${CLASSIC}` });
    await expect(field).toBeFocused();
    await field.fill(NIGHT);
    await region.getByRole("button", { name: "Save" }).click();
    const clash = region.getByRole("alert");
    await expect(clash).toHaveText(`There's already a tag called “${NIGHT}”.`);
    await proof("rename-clash");
    await region.getByRole("button", { name: "Cancel" }).click();
    await expect(row(CLASSIC)).toBeVisible();

    step(`"Rename ${NIGHT}" to "${RENAMED}"; "Save"`);
    await region.getByRole("button", { name: `Rename ${NIGHT}` }).click();
    await region.getByRole("textbox", { name: `New name for ${NIGHT}` }).fill(RENAMED);
    await region.getByRole("button", { name: "Save" }).click();
    await expect(row(RENAMED)).toContainText("1 title");
    await expect(region.getByRole("link", { name: NIGHT, exact: true })).toHaveCount(0);
    step(`API tags on ${GODFATHER.imdbId} after rename: ${JSON.stringify(await tagsOf(GODFATHER))}`);
    if (JSON.stringify(await tagsOf(GODFATHER)) !== JSON.stringify([RENAMED])) throw new Error("rename not stored");

    step(`click the "${RENAMED}" link: the Shelf narrowed to it, with chip "Stop showing only ${RENAMED}"`);
    await region.getByRole("link", { name: RENAMED, exact: true }).click();
    await expect(page).toHaveURL(/\/\?tag=[0-9a-f-]{36}$/);
    const chip = page.getByRole("button", { name: `Stop showing only ${RENAMED}` });
    await expect(chip).toBeVisible({ timeout: 10000 });
    await expect(page.getByRole("button", { name: `Open details for ${GODFATHER.title}` }).first()).toBeVisible();
    await expect(page.getByRole("button", { name: `Open details for ${SHAWSHANK.title}` })).toHaveCount(0);
    await proof("shelf-narrowed");

    step(`click "Stop showing only ${RENAMED}": the whole Shelf again`);
    await chip.click();
    await expect(page).not.toHaveURL(/tag=/);
    await expect(page.getByRole("button", { name: `Open details for ${SHAWSHANK.title}` }).first()).toBeVisible();

    step(`Settings › Tags: "Delete ${RENAMED}" → alert "Delete ${RENAMED}?" ("1 title will lose it") → "Delete"`);
    await page.goto("/settings?section=tags");
    await region.getByRole("button", { name: `Delete ${RENAMED}` }).click();
    const review = region.getByRole("alertdialog", { name: `Delete ${RENAMED}?` });
    await expect(review).toContainText("1 title will lose it. The titles themselves stay where they are.");
    await proof("delete-review");
    await review.getByRole("button", { name: "Delete", exact: true }).click();
    await expect(region.getByRole("link", { name: RENAMED, exact: true })).toHaveCount(0);
    await proof("tag-deleted");
    const left = (await allTags()).map((t) => t.name);
    const onList = ((await api("GET", `/lists/${watchlist.id}/items`)).body.items ?? []).map((i) => i.imdbId);
    step(`API /tags: ${JSON.stringify(left.filter((n) => n.endsWith(SFX)))}; ${GODFATHER.imdbId} on the Watchlist: ${onList.includes(GODFATHER.imdbId)}`);
    if (left.includes(RENAMED)) throw new Error("deleted tag still stored");
    if (!onList.includes(GODFATHER.imdbId)) throw new Error("deleting the tag removed the title");
  } finally {
    const ours = (await allTags()).filter((t) => t.name.endsWith(SFX));
    for (const t of ours) await api("DELETE", `/tags/${t.id}`);
    for (const t of added) await api("DELETE", `/lists/${watchlist.id}/items/movie/${t.imdbId}`);
    step(`cleanup: deleted ${ours.length} tag(s), removed ${added.length} title(s) from the Watchlist via API`);
  }
};
