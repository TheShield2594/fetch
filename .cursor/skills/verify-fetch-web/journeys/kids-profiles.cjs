// Make a kids profile, set its TV limits and kids rules, switch into it and
// see grown-up pages refused, switch back and delete it.
// Needs a seeded run and `web.cjs RUN_ID signin` first (signed in as Default).
const NAME = `Kid ${Date.now().toString(36).slice(-5)}`;
module.exports = async ({ page, proof, api, step, expect }) => {
  const parental = async () => (await api("GET", "/profiles")).body.profiles.find((p) => p.name === NAME)?.parental;

  step("open /settings?section=profile");
  await page.goto("/settings?section=profile");
  const region = page.getByRole("region", { name: "Profiles" });
  await expect(region.getByRole("button", { name: "Edit Default" })).toBeVisible();

  step(`"Add profile"; Profile name="${NAME}"; turn on switch "Kids profile …"; "Create"`);
  await region.getByRole("button", { name: "Add profile" }).click();
  await region.getByRole("textbox", { name: "Profile name" }).fill(NAME);
  const kidsSwitch = region.getByRole("switch", { name: /^Kids profile/ });
  await kidsSwitch.click();
  await expect(kidsSwitch).toBeChecked();
  await proof("kids-form");
  await region.getByRole("button", { name: "Create", exact: true }).click();

  // A kids profile opens its editor at once, for the limits.
  const edit = page.getByRole("dialog", { name: `Edit ${NAME}` });
  await expect(edit.getByRole("heading", { level: 3, name: "Parental controls" })).toBeVisible({ timeout: 10000 });
  const rating = edit.getByRole("combobox", { name: "Highest rating allowed on the TV" });
  await expect(rating).toHaveValue(/.+/);
  const defaults = await parental();
  step(`editor "Edit ${NAME}" opened by itself; API parental defaults: ${JSON.stringify({ isKidsProfile: defaults?.isKidsProfile, maxRating: defaults?.maxRating, allowUnrated: defaults?.allowUnrated })}`);
  if (!defaults?.isKidsProfile || defaults.maxRating !== "PARENTAL_GUIDANCE" || defaults.allowUnrated !== false) throw new Error("kids defaults not stored");
  await proof("kids-editor");

  step('set "Highest rating allowed on the TV" = "All ages (G, TV-Y, TV-G)", "Autoplay in a row" = "1 episode", "Daily screen time" = "1 h", Bedtime on (From 19:30, Until 07:00); "Save changes"');
  await rating.selectOption({ label: "All ages (G, TV-Y, TV-G)" });
  await edit.getByRole("combobox", { name: "Autoplay in a row" }).selectOption({ label: "1 episode" });
  await edit.getByRole("combobox", { name: "Daily screen time" }).selectOption({ label: "1 h" });
  await edit.getByRole("switch", { name: "Bedtime" }).click();
  await edit.getByRole("textbox", { name: "From" }).fill("19:30");
  await edit.getByRole("textbox", { name: "Until" }).fill("07:00");
  await proof("limits-set");
  await edit.getByRole("button", { name: "Save changes" }).click();
  await expect(edit).toHaveCount(0, { timeout: 10000 });

  const saved = await parental();
  step(`API parental after save: ${JSON.stringify({ maxRating: saved.maxRating, ...(saved.kidsRules && { autoplayEpisodeCap: saved.kidsRules.autoplayEpisodeCap, dailyMinutes: saved.kidsRules.dailyMinutes, bedtimeStartMinute: saved.kidsRules.bedtimeStartMinute, bedtimeEndMinute: saved.kidsRules.bedtimeEndMinute }) })}`);
  const k = saved.kidsRules ?? {};
  if (k.autoplayEpisodeCap !== 1 || k.dailyMinutes !== 60 || k.bedtimeStartMinute !== 19 * 60 + 30 || k.bedtimeEndMinute !== 7 * 60) throw new Error("kids rules not stored as set");
  if (saved.maxRating === "PARENTAL_GUIDANCE" || saved.maxRating == null) throw new Error("rating limit not tightened");

  step(`"Switch profile" → "${NAME}" (no PIN)`);
  await region.getByRole("button", { name: "Switch profile" }).click();
  await page.getByRole("dialog", { name: "Switch profile" }).getByRole("button", { name: new RegExp(`^${NAME}\\b`) }).click();
  await expect(page.getByRole("button", { name: `Profile menu, ${NAME}` })).toBeVisible({ timeout: 10000 });

  const nav = page.getByRole("navigation", { name: "Primary" });
  await expect(nav.getByRole("link", { name: "Shelf" })).toBeVisible();
  await expect(nav.getByRole("link", { name: /^Settings/ })).toHaveCount(0);
  await expect(nav.getByRole("link", { name: "TV", exact: true })).toHaveCount(0);
  step("sidebar as the kids profile: no Settings, no TV link");

  for (const [path, heading, what] of [["/settings", "Settings", "Settings are"], ["/tv", "TV", "Managing the TV is"], ["/pair", "Sign in a TV", "Signing in a TV is"]]) {
    await page.goto(path);
    const main = page.getByRole("main");
    await expect(main.getByRole("heading", { level: 1, name: heading })).toBeVisible();
    await expect(main.getByText("Ask a grown-up")).toBeVisible();
    await expect(main.getByText(`${what} for a grown-up's profile. ${NAME} is a kids profile`)).toBeVisible();
    step(`${path}: "Ask a grown-up" gate, nothing of the page itself`);
    await proof(`gate-${path.slice(1)}`);
  }

  step('from the gate, "Switch profile" → "Default"');
  await page.getByRole("main").getByRole("button", { name: "Switch profile" }).click();
  await page.getByRole("dialog", { name: "Switch profile" }).getByRole("button", { name: /^Default\b/ }).click();
  await expect(page.getByRole("button", { name: "Profile menu, Default" })).toBeVisible({ timeout: 10000 });
  await page.goto("/settings?section=profile");
  await expect(region.getByRole("button", { name: `Edit ${NAME}` })).toBeVisible();
  await proof("back-as-grown-up");

  step(`"Edit ${NAME}" → "Delete ${NAME}…" → "Delete permanently"`);
  await region.getByRole("button", { name: `Edit ${NAME}` }).click();
  await edit.getByRole("button", { name: `Delete ${NAME}…` }).click();
  await edit.getByRole("alertdialog", { name: `Delete ${NAME}?` }).getByRole("button", { name: "Delete permanently" }).click();
  await expect(region.getByRole("button", { name: `Edit ${NAME}` })).toHaveCount(0, { timeout: 10000 });
  if (await parental()) throw new Error("kids profile still stored after delete");
  step("API /profiles: kids profile gone");
};
