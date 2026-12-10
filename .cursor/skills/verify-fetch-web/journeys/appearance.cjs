// Settings › Appearance. The theme is saved to the profile (it follows the person
// to another browser); text size, higher contrast, reduce motion, the week's
// first day and the language are saved in this browser only. Each choice is
// checked where it takes effect: the <html> attributes the CSS keys on, the
// stored value, and the profile's `webTheme` through the API.
// Needs a seeded run and `web.cjs RUN_ID signin`. Puts Default's theme back.
module.exports = async ({ page, ctx, env, proof, api, step, expect }) => {
  const defaultProfile = async () => (await api("GET", "/profiles")).body.profiles.find((p) => p.name === "Default");
  const before = await defaultProfile();
  step(`precondition: Default's webTheme is ${JSON.stringify(before.webTheme ?? null)}`);
  const html = page.locator("html");
  const stored = (key) => page.evaluate((k) => localStorage.getItem(k), key);
  const rootPx = (p) => p.evaluate(() => parseFloat(getComputedStyle(document.documentElement).fontSize));

  try {
    step("open /settings?section=appearance");
    await page.goto("/settings?section=appearance");
    const region = page.getByRole("region", { name: "Appearance" });
    const themes = region.getByRole("radiogroup", { name: "Theme" });
    await expect(themes).toBeVisible();
    const baseFont = await rootPx(page);
    // The radios are visually hidden; a person clicks the theme's card (its <label>).
    const pickTheme = (name) => themes.locator("label", { has: page.getByRole("radio", { name, exact: true }) }).click();

    // 1. Theme: to the profile.
    step('radiogroup "Theme": pick "Midnight Cinema"');
    await pickTheme("Midnight Cinema");
    await expect(themes.getByRole("radio", { name: "Midnight Cinema" })).toBeChecked();
    await expect(html).toHaveAttribute("data-theme", "midnight");
    await expect.poll(async () => (await defaultProfile()).webTheme, { timeout: 10000 }).toBe("midnight");
    step(`<html data-theme="midnight">; API Default.webTheme = "midnight"; localStorage fetch:theme = ${JSON.stringify(await stored("fetch:theme"))}`);
    await proof("theme-midnight");

    // 2. Text size: this browser.
    step('group "Text size": press "Larger"');
    const sizes = region.getByRole("group", { name: "Text size" });
    await sizes.getByRole("button", { name: "Larger" }).click();
    await expect(sizes.getByRole("button", { name: "Larger" })).toHaveAttribute("aria-pressed", "true");
    await expect(html).toHaveAttribute("data-text-size", "larger");
    const largerFont = await rootPx(page);
    step(`<html data-text-size="larger">; root font ${baseFont}px → ${largerFont}px; localStorage fetch:text-size = ${JSON.stringify(await stored("fetch:text-size"))}`);
    if (!(largerFont > baseFont)) throw new Error("text did not get larger");

    // 3. Higher contrast and reduce motion: this browser.
    step('"Higher contrast" = "On"; "Reduce motion" = "On"');
    await region.getByRole("combobox", { name: "Higher contrast" }).selectOption({ label: "On" });
    await expect(html).toHaveAttribute("data-contrast", "more");
    await region.getByRole("combobox", { name: "Reduce motion" }).selectOption({ label: "On" });
    await expect(html).toHaveAttribute("data-motion", "reduce");
    step(`<html data-contrast="more" data-motion="reduce">; localStorage fetch:contrast = ${JSON.stringify(await stored("fetch:contrast"))}, fetch:motion = ${JSON.stringify(await stored("fetch:motion"))}`);

    // 4. Week start and language: this browser.
    step('"Week starts on" = "Monday"; "Language" = "English"');
    await region.getByRole("combobox", { name: "Week starts on" }).selectOption({ label: "Monday" });
    await region.getByRole("combobox", { name: "Language" }).selectOption({ label: "English" });
    await expect.poll(() => stored("fetch_week_start")).toBe("monday");
    await expect.poll(() => stored("fetch:ui-language")).toBe("en");
    await expect(html).toHaveAttribute("lang", /^en/);
    step(`localStorage fetch_week_start = "monday", fetch:ui-language = "en"; <html lang="${await html.getAttribute("lang")}">`);
    await proof("all-set");

    step("reload: every choice is still applied");
    await page.reload();
    await expect(html).toHaveAttribute("data-theme", "midnight");
    await expect(html).toHaveAttribute("data-text-size", "larger");
    await expect(html).toHaveAttribute("data-contrast", "more");
    await expect(html).toHaveAttribute("data-motion", "reduce");
    await expect(region.getByRole("combobox", { name: "Week starts on" })).toHaveValue("monday");

    // 5. Another browser, same account and profile: the theme follows, the rest don't.
    step(`a second, empty browser: /signin as ${env.ADMIN_USER} (password not recorded), then "Default" in "Who's watching?"`);
    const other = await ctx.browser().newContext({ baseURL: env.BASE_URL, viewport: { width: 1280, height: 860 } });
    const o = await other.newPage();
    await o.goto("/signin");
    await o.getByRole("textbox", { name: "Username" }).fill(env.ADMIN_USER);
    await o.getByRole("textbox", { name: "Password", exact: true }).fill(env.ADMIN_PASS);
    await o.getByRole("button", { name: "Sign in", exact: true }).click();
    await o.getByRole("button", { name: "Default", exact: true }).click({ timeout: 15000 });
    const shelf = o.getByRole("heading", { level: 1, name: "Shelf" });
    await expect(shelf).toBeVisible({ timeout: 15000 });
    const oh = o.locator("html");
    await expect(oh).toHaveAttribute("data-theme", "midnight", { timeout: 10000 });
    await expect(oh).not.toHaveAttribute("data-text-size", /.+/);
    await expect(oh).not.toHaveAttribute("data-contrast", /.+/);
    await expect(oh).not.toHaveAttribute("data-motion", /.+/);
    step(`second browser: data-theme="midnight" (from the profile); no data-text-size/contrast/motion; root font ${await rootPx(o)}px`);
    await proof("second-browser", o);
    await other.close();

    // 6. Back to the defaults through the same controls.
    step('back: theme "Fetch", text "Default", contrast "Off", motion "Match system", week "Locale default", language "Match browser"');
    await pickTheme("Fetch");
    await sizes.getByRole("button", { name: "Default" }).click();
    await region.getByRole("combobox", { name: "Higher contrast" }).selectOption({ label: "Off" });
    await region.getByRole("combobox", { name: "Reduce motion" }).selectOption({ label: "Match system" });
    await region.getByRole("combobox", { name: "Week starts on" }).selectOption({ label: "Locale default" });
    await region.getByRole("combobox", { name: "Language" }).selectOption({ label: "Match browser" });
    await expect(html).toHaveAttribute("data-theme", "fetch");
    await expect(html).not.toHaveAttribute("data-text-size", /.+/);
    await expect(html).not.toHaveAttribute("data-contrast", /.+/);
    await expect(html).not.toHaveAttribute("data-motion", /.+/);
    await expect.poll(async () => (await defaultProfile()).webTheme, { timeout: 10000 }).toBe("fetch");
    step(`defaults back: data-theme="fetch", no other attributes; root font ${await rootPx(page)}px; API webTheme "fetch"`);
    await proof("defaults");
  } finally {
    // Put the profile's theme back exactly as found (null = never picked).
    if ((await defaultProfile()).webTheme !== (before.webTheme ?? null)) {
      const r = await api("PATCH", `/profiles/${before.id}`, { webTheme: before.webTheme ?? null });
      step(`cleanup: Default.webTheme back to ${JSON.stringify(before.webTheme ?? null)}: HTTP ${r.status}`);
    }
  }
};
